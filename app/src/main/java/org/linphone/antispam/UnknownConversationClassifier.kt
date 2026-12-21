package org.linphone.antispam

import androidx.annotation.WorkerThread
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.core.Account
import org.linphone.core.Address
import org.linphone.core.ChatRoom
import org.linphone.utils.LinphoneUtils

/**
 * Shared anti-spam classification: whether a chat room is considered
 * "not in contacts" (used by the conversations section, silent notifications
 * and the unread auto-delete sweep).
 */
object UnknownConversationClassifier {

    @WorkerThread
    fun isNotFromContacts(chatRoom: ChatRoom): Boolean {
        // Product decision 2026-09-10: group chats are NEVER treated as "not in contacts".
        // A member of a group is frequently absent from the local address book (lab evidence:
        // account 001 on Huawei was not saved as a contact, so every group message was
        // silently swallowed and its unread messages were eligible for auto-deletion).
        // Only 1:1 conversations use this classification; groups rely on the blacklist alone.
        if (LinphoneUtils.isChatRoomAGroup(chatRoom)) return false

        val candidates = candidatesFor(chatRoom)
        if (candidates.isEmpty()) return false

        val store = UnknownSenderStore(coreContext.context)
        var anyKnownContact = false
        var anyUnknownMarked = false
        for (candidate in candidates.values) {
            val uri = candidate.asStringUriOnly()
            // A conversation for which the user explicitly restored notifications is
            // always treated as regular, even if the peer isn't in the address book.
            if (store.isNotificationAllowed(uri)) return false

            val friend = coreContext.contactsManager.findContactByAddress(candidate)
            if (friend != null && coreContext.contactsManager.isContactAvailable(friend)) {
                anyKnownContact = true
                continue
            }
            if (store.isUnknown(uri)) {
                anyUnknownMarked = true
            }
        }
        return !anyKnownContact && anyUnknownMarked
    }

    /** Whether the «Тихие сообщения от незнакомых» switch is ON for the account owning [chatRoom]. */
    @WorkerThread
    private fun silentUnknownEnabledFor(chatRoom: ChatRoom): Boolean {
        val core = coreContext.core
        val identity = core.accountList
            .firstOrNull { account ->
                account.params.identityAddress?.weakEqual(chatRoom.localAddress) == true
            }?.params?.identityAddress?.asStringUriOnly()
            ?: LinphoneUtils.getDefaultAccount()?.params?.identityAddress?.asStringUriOnly().orEmpty()
        if (identity.isEmpty()) return false
        return SpamSettingsStore(coreContext.context).settingsFor(identity).silentUnknownMessages
    }

    /**
     * True when [chatRoom] carries unread messages that must stay out of the red unread badges:
     * the room is "not in contacts" and the «Тихие сообщения» mode is enabled for its account.
     */
    @WorkerThread
    fun isSilentUnknownUnreadRoom(chatRoom: ChatRoom): Boolean {
        if (chatRoom.unreadMessagesCount <= 0) return false
        if (!silentUnknownEnabledFor(chatRoom)) return false
        return isNotFromContacts(chatRoom)
    }

    /** Unread count that should be displayed: 0 for silent-unknown rooms while the mode is ON. */
    @WorkerThread
    fun effectiveUnreadMessagesCount(chatRoom: ChatRoom): Int =
        if (isSilentUnknownUnreadRoom(chatRoom)) 0 else chatRoom.unreadMessagesCount

    /**
     * Unread chat messages of [account] that should feed the red badges (bottom «Беседы» badge
     * and the per-account badge in the accounts drawer): silent-unknown rooms are excluded
     * while the «Тихие сообщения» mode is ON.
     */
    @WorkerThread
    fun accountUnreadExcludingSilentUnknown(account: Account): Int {
        if (account.unreadChatMessageCount <= 0) return 0
        var silentUnknownUnread = 0
        for (room in account.chatRooms.orEmpty()) {
            if (isSilentUnknownUnreadRoom(room)) silentUnknownUnread += room.unreadMessagesCount
        }
        return (account.unreadChatMessageCount - silentUnknownUnread).coerceAtLeast(0)
    }

    /** Address of the "not in contacts" peer to act on (contact / notifications / blacklist). */
    @WorkerThread
    fun remotePeerForAction(chatRoom: ChatRoom): Address? {
        val candidates = candidatesFor(chatRoom)
        if (candidates.isEmpty()) return null

        val store = UnknownSenderStore(coreContext.context)
        for (candidate in candidates.values) {
            val friend = coreContext.contactsManager.findContactByAddress(candidate)
            if (friend != null && coreContext.contactsManager.isContactAvailable(friend)) continue
            val uri = candidate.asStringUriOnly()
            if (store.isUnknown(uri)) return candidate
        }
        // Fallback for conversations classified as "not in contacts" through other means.
        for (candidate in candidates.values) {
            val friend = coreContext.contactsManager.findContactByAddress(candidate)
            if (friend == null || !coreContext.contactsManager.isContactAvailable(friend)) {
                return candidate
            }
        }
        return null
    }

    @WorkerThread
    private fun candidatesFor(chatRoom: ChatRoom): HashMap<String, Address> {
        val candidates = HashMap<String, Address>()

        fun addCandidate(address: Address?) {
            if (address == null) return
            if (LinphoneUtils.isConferenceFocusAddress(address)) return
            val local = LinphoneUtils.getDefaultAccount()?.params?.identityAddress
            if (local != null && local.weakEqual(address)) return

            candidates.putIfAbsent(
                SpamClassifier.normalize(address.asStringUriOnly()),
                address
            )
        }

        if (chatRoom.hasCapability(ChatRoom.Capabilities.Basic.toInt())) {
            addCandidate(chatRoom.peerAddress)
        } else if (!LinphoneUtils.isChatRoomAGroup(chatRoom)) {
            val remote = LinphoneUtils.resolveOneToOneRemoteAddress(chatRoom)
            if (remote != null) addCandidate(remote) else addCandidate(chatRoom.peerAddress)
        } else {
            for (participant in chatRoom.participants) {
                addCandidate(participant.address)
            }
            addCandidate(chatRoom.peerAddress)
        }

        // Anti-spam marks are stored per message author; make sure we also check it even if
        // the chat room above doesn't expose the real remote participant (e.g. Flexisip chat).
        for (event in chatRoom.getHistoryEvents(30)) {
            val message = event.chatMessage ?: continue
            if (!message.isOutgoing) addCandidate(message.fromAddress)
        }
        return candidates
    }
}
