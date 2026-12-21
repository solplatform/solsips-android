/*
 * Shared 1:1 chat room setup: FlexisipChat E2E + catalog routes on send.
 */
package org.linphone.utils

import android.content.Context
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.core.Account
import org.linphone.core.Address
import org.linphone.core.ChatMessage
import org.linphone.core.ChatRoom
import org.linphone.core.Conference
import org.linphone.core.ConferenceFactoryDefaults
import org.linphone.core.ConferenceParams
import org.linphone.core.Core
import org.linphone.core.FileTransferServerDefaults
import org.linphone.core.LimeServerDefaults
import org.linphone.core.RegistrationState
import org.linphone.core.dns.DomainCatalogClient
import org.linphone.core.dns.DomainCatalogController
import org.linphone.core.tools.Log

object OneToOneChatRoomHelper {
    private const val TAG = "[1:1 Chat]"
    private const val GRUU_PREFS = "one_to_one_chat_contact_gruu"

    /** Cross-domain FlexisipChat join can exceed 45s (reg SUBSCRIBE + focus INVITE). */
    const val FLEXISIP_CHAT_CREATION_TIMEOUT_MS = 120_000L

    private const val REGISTRATION_WAIT_MAX_ATTEMPTS = 30
    private const val REGISTRATION_WAIT_INTERVAL_MS = 500L

    fun isSameIdentityDomain(account: Account, remote: Address): Boolean {
        val identityDomain = account.params.identityAddress?.domain.orEmpty()
        return identityDomain.isNotEmpty() &&
            identityDomain.equals(remote.domain, ignoreCase = true)
    }

    /**
     * SIP route target before send. FlexisipChat (1:1 E2E and group) always uses
     * [ChatRoom.getPeerAddress] (`conference-focus@<creator-domain>`); catalog route
     * points at the creator's exchange — same as [INTER_DOMAIN_CALLS.md].
     */
    @JvmStatic
    fun routingAddressForSend(chatRoom: ChatRoom): Address? = chatRoom.peerAddress

    @JvmStatic
    fun applyOutboundRouteBeforeSend(account: Account, remote: Address) {
        if (isSameIdentityDomain(account, remote)) {
            DomainCatalogController.applyHomeRegistrarRoute(account)
        } else {
            DomainCatalogController.applyRegistrarRouteIfNeeded(account, remote.domain)
            Log.i("$TAG cross-domain route → exchange for [${remote.domain}]")
        }
    }

    @JvmStatic
    fun applyOutboundRouteBeforeSend(chatRoom: ChatRoom) {
        val account = chatRoom.account ?: return
        LimeServerDefaults.ensureRuntimeForAccount(account.core, account)
        // Core.fileTransferServer is global in the SDK: align it with the account
        // that owns this room so media upload/download go to that account's home
        // catalog host (multi-domain devices), same rule as LIME.
        FileTransferServerDefaults.ensureRuntimeForAccount(account.core, account)
        publishChatInterestsForRoom(account, chatRoom)
        val routeTarget = routingAddressForSend(chatRoom) ?: return
        val isFlexisipChat =
            chatRoom.hasCapability(ChatRoom.Capabilities.Conference.toInt())
        // Factory INVITE still has the participant as peer. Do not point the
        // account hop at a foreign callee — that would steal home factory/focus.
        if (isFlexisipChat && !LinphoneUtils.isConferenceFocusAddress(routeTarget)) {
            DomainCatalogController.applyHomeRegistrarRoute(account)
            Log.i("$TAG FlexisipChat factory route → home registrar")
            return
        }
        Log.i("$TAG route before chat send → [${routeTarget.asStringUriOnly()}]")
        applyOutboundRouteBeforeSend(account, routeTarget)
    }

    /** Drop a leftover cross-domain hop after leaving a chat (not during an active call). */
    @JvmStatic
    fun clearAccountHopUnlessInCall(account: Account) {
        if (account.core.callsNb > 0) return
        DomainCatalogController.clearPersistedOutboundRoutes(account)
    }

    /** Put the catalog hop on the account before leave/delete (same as send/open). */
    @JvmStatic
    fun applyOutboundRouteBeforeLeave(chatRoom: ChatRoom) {
        applyOutboundRouteBeforeSend(chatRoom)
    }

    /**
     * Drop a FlexisipChat room locally (GRUU recycle, stale conference). Does not mark dismissed.
     */
    @JvmStatic
    fun deleteChatRoomLocally(chatRoom: ChatRoom) {
        val core = chatRoom.core
        val roomId = LinphoneUtils.getConversationId(chatRoom)
        applyOutboundRouteBeforeLeave(chatRoom)
        val flexisipChat = chatRoom.hasCapability(ChatRoom.Capabilities.Conference.toInt())
        // Leave only while the conference is live — async leave on Terminated room
        // races createChatRoom() and scripted E2E hangs waiting for Created.
        if (flexisipChat && !chatRoom.isReadOnly && chatRoom.state == ChatRoom.State.Created) {
            Log.i("$TAG leave (async) before local delete FlexisipChat room [$roomId]")
            chatRoom.leave()
        }
        Log.i("$TAG deleting local chat room [$roomId]")
        core.deleteChatRoom(chatRoom)
    }

    /**
     * User removed a conversation from the list — remember so NOTIFY orphans stay hidden.
     */
    @JvmStatic
    fun deleteChatRoomByUser(chatRoom: ChatRoom) {
        DismissedChatRoomStore.remember(chatRoom)
        deleteChatRoomLocally(chatRoom)
    }

    /** @deprecated use [deleteChatRoomByUser] or [deleteChatRoomLocally] */
    @JvmStatic
    fun deleteChatRoomPermanently(chatRoom: ChatRoom) = deleteChatRoomByUser(chatRoom)

    /**
     * After re-login the pub-GRUU changes; an existing FlexisipChat room still lists the old
     * peer device id and LIME getPeerBundle returns "has no key bundle".
     */
    @JvmStatic
    fun syncContactGruuAndRecycleRooms(account: Account) {
        val gr = account.contactAddress?.getUriParam("gr")?.trim().orEmpty()
        if (gr.isEmpty()) return
        val identity = account.params.identityAddress?.asStringUriOnly()?.trim().orEmpty()
        if (identity.isEmpty()) return
        val prefs = coreContext.context.getSharedPreferences(GRUU_PREFS, Context.MODE_PRIVATE)
        val previous = prefs.getString(identity, null)
        if (previous != null && !previous.equals(gr, ignoreCase = true)) {
            Log.w(
                "$TAG contact GRUU changed for [$identity] — recycling FlexisipChat rooms " +
                    "(was [$previous], now [$gr])"
            )
            deleteFlexisipChatRooms(account)
        }
        prefs.edit().putString(identity, gr).apply()
    }

    @JvmStatic
    fun deleteFlexisipChatRooms(account: Account) {
        val core = account.core
        val rooms = core.chatRooms.filter { room ->
            room.account == account &&
                room.hasCapability(ChatRoom.Capabilities.Conference.toInt())
        }
        for (room in rooms) {
            Log.i(
                "$TAG deleting FlexisipChat room [${LinphoneUtils.getConversationId(room)}] " +
                    "after GRUU / LIME recycle"
            )
            deleteChatRoomLocally(room)
        }
    }

    /** Drop a stale E2E 1:1 room so the next send creates a fresh conference (current peer GRUU). */
    @JvmStatic
    fun recycleRoomOnE2EDeliveryFailure(chatRoom: ChatRoom) {
        if (chatRoom.state != ChatRoom.State.Created) return
        if (!chatRoom.hasCapability(ChatRoom.Capabilities.Encrypted.toInt())) return
        if (LinphoneUtils.isChatRoomAGroup(chatRoom)) {
            prepareGroupFlexisipChatForSend(chatRoom)
            return
        }
        Log.w(
            "$TAG E2E NotDelivered — recycling room [${LinphoneUtils.getConversationId(chatRoom)}] " +
                "(stale peer GRUU in conference is a common cause)"
        )
        deleteChatRoomLocally(chatRoom)
    }

    /**
     * Group FlexisipChat survives on the server — never delete the local room on failure.
     * Refresh catalog route + REGISTER so conference NOTIFY can catch up with current GRUU.
     */
    @JvmStatic
    fun prepareGroupFlexisipChatForSend(chatRoom: ChatRoom) {
        val account = chatRoom.account ?: return
        syncContactGruuAndRecycleRooms(account)
        applyOutboundRouteBeforeSend(chatRoom)
        if (!hasStaleLocalGruuInConference(chatRoom)) return
        Log.w(
            "$TAG group conference lists stale local GRUU — refreshing REGISTER for " +
                "[${account.params.identityAddress?.asStringUriOnly()}]"
        )
        account.refreshRegister()
    }

    /** Our pub-GRUU in conference-info lags behind Contact after re-login / APK reinstall. */
    private fun hasStaleLocalGruuInConference(chatRoom: ChatRoom): Boolean {
        val account = chatRoom.account ?: return false
        val identity = account.params.identityAddress ?: return false
        val localGruu = gruuOf(account.contactAddress)
        if (localGruu.isEmpty()) return false

        for (participant in chatRoom.participants) {
            if (!sameSipIdentity(participant.address, identity)) continue
            for (device in participant.devices) {
                val conferenceGruu = gruuOf(device.address)
                if (conferenceGruu.isNotEmpty() && !conferenceGruu.equals(localGruu, ignoreCase = true)) {
                    Log.w(
                        "$TAG local GRUU mismatch in [${LinphoneUtils.getConversationId(chatRoom)}] " +
                            "conference=[$conferenceGruu] contact=[$localGruu]"
                    )
                    return true
                }
            }
        }
        return false
    }

    /** Drop room when the last outgoing message failed (stale peer GRUU in conference is common). */
    @JvmStatic
    fun shouldRecycleAfterFailedSend(chatRoom: ChatRoom): Boolean {
        if (!chatRoom.hasCapability(ChatRoom.Capabilities.Encrypted.toInt())) return false
        val local = chatRoom.localAddress ?: return false
        for (event in chatRoom.getHistoryEvents(8)) {
            val message = event.chatMessage ?: continue
            if (!message.fromAddress.weakEqual(local)) continue
            if (message.state == ChatMessage.State.NotDelivered) {
                Log.w(
                    "$TAG last outgoing message NotDelivered in " +
                        "[${LinphoneUtils.getConversationId(chatRoom)}] — will recycle room"
                )
                return true
            }
            return false
        }
        return false
    }

    /**
     * Conference NOTIFY can lag after peer re-REGISTER (common in cross-domain reply
     * and in multi-domain group chats). If we know a participant's current device GRUU
     * (friend list) but the room still lists another, recycle.
     */
    @JvmStatic
    fun hasStalePeerGruuInConference(chatRoom: ChatRoom): Boolean {
        if (!chatRoom.hasCapability(ChatRoom.Capabilities.Encrypted.toInt())) return false
        val local = chatRoom.localAddress
        val peers = if (LinphoneUtils.isChatRoomAGroup(chatRoom)) {
            chatRoom.participants.mapNotNull { participant ->
                participant.address?.takeUnless { addr ->
                    LinphoneUtils.isConferenceFocusAddress(addr) ||
                        sameSipIdentity(addr, local)
                }
            }
        } else {
            listOfNotNull(LinphoneUtils.resolveOneToOneRemoteAddress(chatRoom))
        }
        return peers.any { remote -> hasStaleGruuForPeer(chatRoom, remote) }
    }

    private fun hasStaleGruuForPeer(chatRoom: ChatRoom, remote: Address): Boolean {
        val friend = coreContext.contactsManager.findContactByAddress(remote) ?: return false
        val knownGruus = friend.devices
            .mapNotNull { device -> gruuOf(device.address).takeIf { it.isNotEmpty() } }
            .toSet()
        if (knownGruus.isEmpty()) return false

        val conferenceGruus = mutableSetOf<String>()
        for (participant in chatRoom.participants) {
            if (!sameSipIdentity(participant.address, remote)) continue
            for (device in participant.devices) {
                gruuOf(device.address).takeIf { it.isNotEmpty() }?.let { conferenceGruus.add(it) }
            }
            gruuOf(participant.address).takeIf { it.isNotEmpty() }?.let { conferenceGruus.add(it) }
        }
        if (conferenceGruus.isEmpty()) return false
        if (conferenceGruus.any { knownGruus.contains(it) }) return false
        Log.w(
            "$TAG stale peer GRUU in [${LinphoneUtils.getConversationId(chatRoom)}] " +
                "peer=[${remote.asStringUriOnly()}] conference=$conferenceGruus known=$knownGruus"
        )
        return true
    }

    /** Cross-domain FlexisipChat: tell catalog about focus + participant realms before send/open. */
    @JvmStatic
    fun publishChatInterestsForRoom(account: Account, chatRoom: ChatRoom) {
        val domains = linkedSetOf<String>()
        routingAddressForSend(chatRoom)?.domain?.trim()?.takeIf { it.isNotEmpty() }?.let { domains.add(it) }
        for (participant in chatRoom.participants) {
            participant.address?.domain?.trim()?.takeIf { it.isNotEmpty() }?.let { domains.add(it) }
        }
        if (domains.isEmpty()) return
        DomainCatalogController.publishChatInterests(account, domains)
    }

    private fun gruuOf(address: Address?): String =
        address?.getUriParam("gr")?.trim().orEmpty()

    private fun sameSipIdentity(a: Address?, b: Address?): Boolean {
        if (a == null || b == null) return false
        if (a.weakEqual(b)) return true
        return a.username == b.username && a.domain.equals(b.domain, ignoreCase = true)
    }

    @JvmStatic
    fun recycleIfStaleConferenceState(chatRoom: ChatRoom): Boolean {
        if (LinphoneUtils.isChatRoomAGroup(chatRoom)) {
            prepareGroupFlexisipChatForSend(chatRoom)
            return false
        }
        if (!shouldRecycleAfterFailedSend(chatRoom) && !hasStalePeerGruuInConference(chatRoom)) {
            return false
        }
        recycleRoomOnE2EDeliveryFailure(chatRoom)
        return true
    }

    /**
     * Returns an existing Created room, or removes stale/failed rooms so a fresh create can proceed.
     */
    @JvmStatic
    fun findReadyOneToOneChatRoom(
        core: Core,
        params: ConferenceParams,
        localAddress: Address?,
        remote: Address
    ): ChatRoom? {
        params.account?.let { syncContactGruuAndRecycleRooms(it) }
        val participants = arrayOf(remote)
        var stale = core.searchChatRoom(params, localAddress, null, participants) ?: return null

        // SDK refuses delete while a termination is already underway, so the room
        // stays in RAM until its DELETE finishes. Wait for it to disappear instead
        // of handing the caller a "ready" room that will never reach Created → new
        // create would then be impossible.
        if (stale.state == ChatRoom.State.TerminationPending) {
            Log.w(
                "$TAG 1:1 room [${LinphoneUtils.getConversationId(stale)}] termination pending — " +
                    "waiting for it to leave the RAM before re-creating"
            )
            val deadline = System.currentTimeMillis() + FLEXISIP_CHAT_CREATION_TIMEOUT_MS
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(150)
                stale = core.searchChatRoom(params, localAddress, null, participants) ?: return null
                if (stale.state == ChatRoom.State.Created) {
                    return stale
                }
                if (stale.state == ChatRoom.State.Deleted) break
            }
            Log.w("$TAG stale room still pending after timeout — proceeding to create")
        }

        if (stale.state == ChatRoom.State.Created) {
            if (recycleIfStaleConferenceState(stale)) {
                return null
            }
            return stale
        }
        Log.w(
            "$TAG removing stale 1:1 room [${LinphoneUtils.getConversationId(stale)}] " +
                "state=[${stale.state}] peer=[${remote.asStringUriOnly()}]"
        )
        applyOutboundRouteBeforeLeave(stale)
        deleteChatRoomLocally(stale)
        return null
    }

    @JvmStatic
    fun deleteChatRoomIfBroken(chatRoom: ChatRoom) {
        val state = chatRoom.state
        if (state == ChatRoom.State.Created) return
        Log.w(
            "$TAG deleting broken room [${LinphoneUtils.getConversationId(chatRoom)}] state=[$state]"
        )
        deleteChatRoomLocally(chatRoom)
    }

  /**
     * FlexisipChat requires live REGISTER with pub-GRUU in Contact before factory INVITE.
     */
    @JvmStatic
    fun runWhenAccountRegistered(
        account: Account,
        onReady: () -> Unit,
        onFailed: () -> Unit,
        attempt: Int = 0
    ) {
        if (account.state == RegistrationState.Ok && account.contactAddress != null) {
            onReady()
            return
        }
        if (account.state == RegistrationState.Failed || attempt >= REGISTRATION_WAIT_MAX_ATTEMPTS) {
            Log.e(
                "$TAG account [${account.params.identityAddress?.asStringUriOnly()}] " +
                    "not registered (state=[${account.state}], attempt=$attempt)"
            )
            onFailed()
            return
        }
        if (attempt == 0) {
            Log.i(
                "$TAG waiting for REGISTER before FlexisipChat create " +
                    "[${account.params.identityAddress?.asStringUriOnly()}]"
            )
        }
        coreContext.postOnCoreThreadDelayed({
            runWhenAccountRegistered(account, onReady, onFailed, attempt + 1)
        }, REGISTRATION_WAIT_INTERVAL_MS)
    }

    /**
     * Encrypted 1:1 only (FlexisipChat + LIME). No Basic fallback.
     * Clears catalog routes so conference-factory INVITE uses the home registrar.
     */
    @JvmStatic
    fun configureBackend(
        account: Account,
        remote: Address,
        core: Core,
        params: ConferenceParams,
        chatParams: org.linphone.core.ChatParams
    ): Boolean {
        params.account = account

        LimeServerDefaults.ensureRuntimeForAccount(core, account)
        val accountParams = account.params.clone()
        if (ConferenceFactoryDefaults.applyIfEmpty(core, accountParams)) {
            account.params = accountParams
            Log.i(
                "$TAG synced conference factory for [${accountParams.identityAddress?.asStringUriOnly()}]"
            )
        }

        // E2E when the account supports it (LIME + conference factory); otherwise the conversation
        // is created without encryption instead of being refused — see ChatSecurityHelper.
        ChatSecurityHelper.applySecurityLevel(core, account, params)

        // Factory INVITE must hit the home catalog hop (same URI as registrar /
        // same-domain calls). A leftover foreign route steals factory; empty
        // routes leave conference-focus to public DNS.
        DomainCatalogController.applyHomeRegistrarRoute(account)

        val crossDomain = !isSameIdentityDomain(account, remote)
        val remoteDomain = remote.domain?.trim().orEmpty()
        if (crossDomain && remoteDomain.isNotEmpty()) {
            when (val result = DomainCatalogClient.resolve(remoteDomain)) {
                is DomainCatalogClient.ResolveResult.Ok -> {
                    if (result.ours && result.active && result.entry != null) {
                        DomainCatalogController.saveEntry(result.entry)
                    }
                }
                is DomainCatalogClient.ResolveResult.Error -> {
                    Log.w("$TAG cross-domain E2E: catalog resolve failed for [$remoteDomain]: ${result.message}")
                }
            }
            if (DomainCatalogController.loadEntry(remoteDomain) == null) {
                Log.w(
                    "$TAG cross-domain E2E: [$remoteDomain] not in catalog cache after resolve"
                )
            }
            DomainCatalogController.publishChatInterests(account, listOf(remoteDomain))
        }

        Log.i(
            "$TAG 1:1 chat → [${remote.asStringUriOnly()}]" +
                if (crossDomain) " (cross-domain)" else ""
        )
        chatParams.backend = ChatSecurityHelper.backendFor(account)
        return true
    }

    /** Pick local account for a 1:1 chat from the remote peer domain (not [Core.defaultAccount] blindly). */
    @JvmStatic
    fun accountForChat(core: Core, remote: Address): Account? {
        val peerDomain = remote.domain?.trim().orEmpty()
        if (peerDomain.isNotEmpty()) {
            val sameDomain = core.accountList.filter { account ->
                account.params.identityAddress?.domain.equals(peerDomain, ignoreCase = true)
            }
            if (sameDomain.size == 1) return sameDomain.first()
        }
        return core.defaultAccount
    }
}
