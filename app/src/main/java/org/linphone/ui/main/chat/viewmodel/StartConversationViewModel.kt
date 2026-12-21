/*
 * Copyright (c) 2010-2023 Belledonne Communications SARL.
 *
 * This file is part of linphone-android
 * (see https://www.linphone.org).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.linphone.ui.main.chat.viewmodel

import androidx.annotation.UiThread
import androidx.annotation.WorkerThread
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.R
import org.linphone.core.Account
import org.linphone.core.Address
import org.linphone.core.ChatRoom
import org.linphone.core.ChatRoomListenerStub
import org.linphone.core.Factory
import org.linphone.core.Friend
import org.linphone.core.LimeServerDefaults
import org.linphone.core.RegistrationState
import org.linphone.core.dns.DomainCatalogClient
import org.linphone.core.dns.DomainCatalogController
import org.linphone.core.tools.Log
import org.linphone.ui.main.viewmodel.AddressSelectionViewModel
import org.linphone.utils.AppUtils
import org.linphone.utils.ChatSecurityHelper
import org.linphone.utils.Event
import org.linphone.utils.GroupChatCreateHelper
import org.linphone.utils.LinphoneUtils
import org.linphone.utils.OneToOneChatRoomHelper

class StartConversationViewModel
    @UiThread
    constructor() : AddressSelectionViewModel() {
    companion object {
        private const val TAG = "[Start Conversation ViewModel]"
    }

    override fun shouldSearchContactsAcrossAllDomains(): Boolean = true

    val hideGroupChatButton = MutableLiveData<Boolean>()

    val subject = MutableLiveData<String>()

    val createGroupConversationButtonEnabled = MediatorLiveData<Boolean>()

    val operationInProgress = MutableLiveData<Boolean>()

    val chatRoomCreatedEvent: MutableLiveData<Event<String>> by lazy {
        MutableLiveData()
    }

    /** ChatRoom, только что созданный в sendToAdsDestination — Fragment перенесёт в sharedViewModel.displayedChatRoom */
    var pendingCreatedChatRoom: ChatRoom? = null

    private var pendingGroupCreate: GroupChatCreateHelper.PendingCreate? = null

    private fun failGroupCreate(chatRoom: ChatRoom?, trigger: String) {
        val failure = GroupChatCreateHelper.diagnoseFailure(
            pendingGroupCreate,
            chatRoom,
            trigger,
            coreContext.core
        ) { address ->
            coreContext.contactsManager.findContactByAddress(address)
        }
        pendingGroupCreate = null
        if (chatRoom != null) {
            OneToOneChatRoomHelper.deleteChatRoomIfBroken(chatRoom)
        }
        operationInProgress.postValue(false)
        showFormattedRedToast(failure.userMessage, R.drawable.warning_circle)
    }

    private val chatRoomListener = object : ChatRoomListenerStub() {
        @WorkerThread
        override fun onStateChanged(chatRoom: ChatRoom, newState: ChatRoom.State?) {
            val state = chatRoom.state
            if (state == ChatRoom.State.Instantiated) return

            val id = LinphoneUtils.getConversationId(chatRoom)
            Log.i("$TAG Conversation [$id] (${chatRoom.subjectUtf8}) state changed: [$state]")

            if (state == ChatRoom.State.Created) {
                Log.i("$TAG Conversation [$id] successfully created")
                chatRoom.removeListener(this)
                operationInProgress.postValue(false)
                chatRoomCreatedEvent.postValue(Event(LinphoneUtils.getConversationId(chatRoom)))
            } else if (state == ChatRoom.State.CreationFailed) {
                chatRoom.removeListener(this)
                failGroupCreate(chatRoom, "CreationFailed")
            }
        }
    }

    private fun watchFlexisipChatRoomCreation(chatRoom: ChatRoom) {
        chatRoom.addListener(chatRoomListener)
        coreContext.postOnCoreThreadDelayed({ core ->
            val state = chatRoom.state
            if (state == ChatRoom.State.Created || state == ChatRoom.State.CreationFailed) {
                return@postOnCoreThreadDelayed
            }
            chatRoom.removeListener(chatRoomListener)
            failGroupCreate(chatRoom, "stuck in [$state]")
        }, OneToOneChatRoomHelper.FLEXISIP_CHAT_CREATION_TIMEOUT_MS)
    }

    init {
        createGroupConversationButtonEnabled.value = false
        createGroupConversationButtonEnabled.addSource(selection) {
            createGroupConversationButtonEnabled.value = it.isNotEmpty()
        }

        updateGroupChatButtonVisibility()
    }

    @WorkerThread
    override fun onSingleAddressSelected(address: Address, friend: Friend?) {
        createOneToOneChatRoomWith(address)
    }

    @UiThread
    fun createGroupChatRoom() {
        coreContext.postOnCoreThread { core ->
            val selectedParticipants = selection.value.orEmpty()
            val account = accountForGroupCreate(core, selectedParticipants)
            if (account == null) {
                Log.e("$TAG No suitable account for group create")
                val domains = selectedParticipants
                    .mapNotNull { it.address.domain?.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
                val message = if (domains.size == 1) {
                    "Нет аккаунта на домене ${domains.first()} для группы с этими участниками."
                } else {
                    "Нет подходящего аккаунта для группы с выбранными участниками."
                }
                showFormattedRedToast(message, R.drawable.warning_circle)
                return@postOnCoreThread
            }

            createGroupChatRoomNow(account)
        }
    }

    /** Отправить сообщение на жёстко заданный адрес (ads@sip.xdexboard.com) */
    @WorkerThread
    fun sendToAdsDestination(destination: String) {
        Log.i("$TAG sendToAdsDestination START destination=$destination")
        val core = coreContext.core

        val remoteAddress = Factory.instance().createAddress(destination) ?: run {
            Log.e("$TAG Failed to create address for $destination")
            return
        }
        Log.i("$TAG remoteAddress created: ${remoteAddress.asStringUriOnly()}")

        // Добавляем ads@ как FakeFriend — Linphone не показывает чат с неизвестным контактом
        addFakeFriendForAddress(core, remoteAddress)

        val chatAccount = core.defaultAccount ?: run {
            Log.e("$TAG No default account for ads")
            coreContext.postOnMainThread {
                showFormattedRedToast("Нет зарегистрированного аккаунта.", R.drawable.warning_circle)
            }
            return
        }
        Log.i("$TAG chatAccount=${chatAccount.params.identityAddress?.asStringUriOnly()}, state=${chatAccount.state}")

        val params = core.createConferenceParams(null).apply {
            isChatEnabled = true
            isGroupEnabled = false
            subject = AppUtils.getString(R.string.conversation_one_to_one_hidden_subject)
            account = chatAccount
        }
        Log.i("$TAG params created")

        val chatParams = params.chatParams ?: run {
            Log.e("$TAG No chat params for ads")
            return
        }
        chatParams.ephemeralLifetime = 0

        // ВАЖНО: вызываем configureBackend как в createOneToOneChatRoomWith —
        // без этого SDK не сохраняет сообщения в чат-руме
        if (!OneToOneChatRoomHelper.configureBackend(chatAccount, remoteAddress, core, params, chatParams)) {
            Log.e("$TAG configureBackend failed for ads")
            coreContext.postOnMainThread {
                showFormattedRedToast("Не удалось настроить чат.", R.drawable.warning_circle)
            }
            return
        }
        Log.i("$TAG chatParams.backend=${chatParams.backend}")

        val participants = arrayOf(remoteAddress)
        val localAddress = chatAccount.params.identityAddress

        val existingChatRoom = core.searchChatRoom(params, localAddress, null, participants)
        if (existingChatRoom != null) {
            Log.i("$TAG Found existing ads chat id=${LinphoneUtils.getConversationId(existingChatRoom)}")
            OneToOneChatRoomHelper.applyOutboundRouteBeforeSend(existingChatRoom)
            pendingCreatedChatRoom = existingChatRoom
            chatRoomCreatedEvent.postValue(Event(LinphoneUtils.getConversationId(existingChatRoom)))
        } else {
            Log.i("$TAG No existing chat, creating new one with params")
            val chatRoom = core.createChatRoom(params, participants)
            if (chatRoom != null) {
                OneToOneChatRoomHelper.applyOutboundRouteBeforeSend(chatRoom)
                pendingCreatedChatRoom = chatRoom
                val id = LinphoneUtils.getConversationId(chatRoom)
                Log.i("$TAG Chat created id=$id peer=${chatRoom.peerAddress?.asStringUriOnly()} state=${chatRoom.state}")
                chatRoomCreatedEvent.postValue(Event(id))
            } else {
                Log.e("$TAG core.createChatRoom returned null")
                coreContext.postOnMainThread {
                    showFormattedRedToast("Не удалось создать чат.", R.drawable.warning_circle)
                }
            }
        }
    }

    /** Добавить адрес как FakeFriend — Linphone показывает чат только с известными контактами */
    @WorkerThread
    private fun addFakeFriendForAddress(core: org.linphone.core.Core, address: org.linphone.core.Address) {
        try {
            // Получаем или создаём friend list
            val friendList = core.getFriendListByName("Linphone address-book")
                ?: core.getFriendListByName("Native address-book")
                ?: core.createFriendList().also { fl -> core.addFriendList(fl) }
            
            // Проверяем, есть ли уже такой Friend
            val addressStr = address.asStringUriOnly()
            var found = false
            for (i in 0 until friendList.friends.size) {
                val friend = friendList.friends[i] as org.linphone.core.Friend
                for (j in 0 until friend.addresses.size) {
                    val addr = friend.addresses[j] as org.linphone.core.Address
                    if (addr.asStringUriOnly() == addressStr) {
                        found = true
                        break
                    }
                }
                if (found) break
            }
            
            if (found) {
                Log.i("$TAG FakeFriend already exists for $addressStr")
                return
            }
            
            // Создаём FakeFriend — используем edit()/addAddress()/done()
            val fakeFriend = core.createFriend()
            fakeFriend.edit()
            fakeFriend.name = "Реклама"
            fakeFriend.addAddress(address)
            fakeFriend.isSubscribesEnabled = false
            fakeFriend.incSubscribePolicy = org.linphone.core.SubscribePolicy.SPDeny
            fakeFriend.done()
            
            val status = friendList.addFriend(fakeFriend)
            if (status == org.linphone.core.FriendList.Status.OK) {
                Log.i("$TAG FakeFriend added for $addressStr")
            } else {
                Log.e("$TAG Failed to add FakeFriend: $status")
            }
        } catch (e: Exception) {
            Log.e("$TAG Failed to add FakeFriend: ${e.message}", e)
        }
    }

    /**
     * points at another realm — e.g. 102@solsip.com default but x.com participants).
     */
    @WorkerThread
    private fun accountForGroupCreate(
        core: org.linphone.core.Core,
        participants: List<org.linphone.ui.main.model.SelectedAddressModel>
    ): Account? {
        val domains = participants
            .mapNotNull { it.address.domain?.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (domains.size == 1) {
            val domain = domains.first()
            val candidates = core.accountList.filter { acc ->
                acc.params.identityAddress?.domain.equals(domain, ignoreCase = true)
            }
            when {
                candidates.isEmpty() -> {
                    Log.e("$TAG No local account on participant domain [$domain] for group create")
                    return null
                }
                candidates.size == 1 -> {
                    val picked = candidates.first()
                    if (picked != core.defaultAccount) {
                        Log.i(
                            "$TAG group create on [$domain] using " +
                                "[${picked.params.identityAddress?.asStringUriOnly()}] " +
                                "(default is [${core.defaultAccount?.params?.identityAddress?.asStringUriOnly()}])"
                        )
                    }
                    return picked
                }
                else -> {
                    val default = core.defaultAccount
                    if (default != null && candidates.any { it == default }) return default
                    Log.e(
                        "$TAG Multiple accounts on [$domain]; set default before group create: " +
                            candidates.joinToString { it.params.identityAddress?.asStringUriOnly().orEmpty() }
                    )
                    return null
                }
            }
        }
        return core.defaultAccount
    }

    @WorkerThread
    private fun waitForRegistrationThenCreateGroup(account: Account, attempt: Int = 0) {
        if (account.state == RegistrationState.Ok && account.contactAddress != null) {
            createGroupChatRoomNow(account)
            return
        }
        if (account.state == RegistrationState.Failed || attempt >= 30) {
            Log.e(
                "$TAG Can't create group while account " +
                    "[${account.params.identityAddress?.asStringUriOnly()}] is [${account.state}]"
            )
            operationInProgress.postValue(false)
            showRedToast(R.string.conversation_failed_to_create_toast, R.drawable.warning_circle)
            return
        }
        if (attempt == 0) {
            Log.i(
                "$TAG Waiting for account [${account.params.identityAddress?.asStringUriOnly()}] " +
                    "registration before group create"
            )
        }
        coreContext.postOnCoreThreadDelayed({
            waitForRegistrationThenCreateGroup(account, attempt + 1)
        }, 500L)
    }

    @WorkerThread
    private fun createGroupChatRoomNow(account: Account) {
        val core = coreContext.core
        val groupChatRoomSubject = subject.value.orEmpty()
        val selectedParticipants = selection.value.orEmpty()
        val identityDomain = account.params.identityAddress?.domain.orEmpty()
        val hasForeignParticipant = selectedParticipants.any {
            !identityDomain.equals(it.address.domain, ignoreCase = true)
        }

        LimeServerDefaults.ensureRuntimeForAccount(core, account)
        DomainCatalogController.applyHomeRegistrarRoute(account)

        // A group chat is a server-side FlexisipChat room, so it needs a conference factory. E2E is
        // applied when the account supports it; otherwise the room is created without encryption
        // instead of refusing to create it (see ChatSecurityHelper).
        if (account.params.conferenceFactoryAddress == null) {
            Log.e(
                "$TAG group chat needs a conference factory, none configured for [$identityDomain] " +
                    "(lime=[${LimeServerDefaults.resolve(account.params)}] x3dh=[${core.isLimeX3DhEnabled}])"
            )
            operationInProgress.postValue(false)
            showRedToast(
                R.string.conversation_group_requires_conference_server_toast,
                R.drawable.warning_circle
            )
            return
        }

        for (participant in selectedParticipants) {
            val remoteDomain = participant.address.domain?.trim().orEmpty()
            if (remoteDomain.isEmpty() || identityDomain.equals(remoteDomain, ignoreCase = true)) continue
            when (val result = DomainCatalogClient.resolve(remoteDomain)) {
                is DomainCatalogClient.ResolveResult.Ok -> {
                    if (result.ours && result.active && result.entry != null) {
                        DomainCatalogController.saveEntry(result.entry)
                    }
                }
                is DomainCatalogClient.ResolveResult.Error -> {
                    Log.w("$TAG cross-domain group: catalog resolve failed for [$remoteDomain]: ${result.message}")
                }
            }
        }

        val params = core.createConferenceParams(null)
        params.isChatEnabled = true
        params.isGroupEnabled = true
        params.subject = groupChatRoomSubject
        ChatSecurityHelper.applySecurityLevel(core, account, params)
        Log.i(
            "$TAG Group → securityLevel=[${params.securityLevel}]" +
                if (hasForeignParticipant) " (cross-domain)" else ""
        )
        params.account = account

        val chatParams = params.chatParams
        if (chatParams == null) {
            operationInProgress.postValue(false)
            showRedToast(R.string.conversation_failed_to_create_toast, R.drawable.warning_circle)
            return
        }
        chatParams.ephemeralLifetime = 0 // Make sure ephemeral is disabled by default
        chatParams.backend = ChatRoom.Backend.FlexisipChat

        val participants = arrayListOf<Address>()
        for (participant in selectedParticipants) {
            participants.add(participant.address)
        }

        val validation = GroupChatCreateHelper.validateParticipantsBeforeCreate(participants) { address ->
            coreContext.contactsManager.findContactByAddress(address)
        }
        if (validation != null) {
            operationInProgress.postValue(false)
            showFormattedRedToast(validation.userMessage, R.drawable.warning_circle)
            return
        }

        pendingGroupCreate = GroupChatCreateHelper.logCreateStart(groupChatRoomSubject, account, participants)
        DomainCatalogController.publishChatInterests(
            account,
            participants.mapNotNull { it.domain }
        )

        val participantsArray = arrayOf<Address>()
        OneToOneChatRoomHelper.runWhenAccountRegistered(
            account,
            onReady = {
                DomainCatalogController.applyHomeRegistrarRoute(account)
                val chatRoom = core.createChatRoom(params, participants.toArray(participantsArray))
                handleGroupChatRoomCreated(chatRoom, chatParams, groupChatRoomSubject)
            },
            onFailed = {
                Log.e(
                    "$TAG Group create aborted — account " +
                        "[${account.params.identityAddress?.asStringUriOnly()}] not registered"
                )
                operationInProgress.postValue(false)
                showRedToast(R.string.conversation_failed_to_create_toast, R.drawable.warning_circle)
            }
        )
    }

    @WorkerThread
    private fun handleGroupChatRoomCreated(
        chatRoom: ChatRoom?,
        chatParams: org.linphone.core.ChatParams,
        groupChatRoomSubject: String
    ) {
        if (chatRoom != null) {
            // Сохраняем чат — Fragment перенесёт в sharedViewModel.displayedChatRoom
            pendingCreatedChatRoom = chatRoom

            if (chatParams.backend == ChatRoom.Backend.FlexisipChat) {
                if (chatRoom.state == ChatRoom.State.Created) {
                    val id = LinphoneUtils.getConversationId(chatRoom)
                    Log.i(
                        "$TAG Group conversation [$id] ($groupChatRoomSubject) has been created"
                    )
                    pendingGroupCreate = null
                    operationInProgress.postValue(false)
                    chatRoomCreatedEvent.postValue(Event(LinphoneUtils.getConversationId(chatRoom)))
                } else {
                    Log.i(
                        "$TAG Conversation [$groupChatRoomSubject] isn't in Created state yet, wait for it"
                    )
                    watchFlexisipChatRoomCreation(chatRoom)
                }
            } else {
                val id = LinphoneUtils.getConversationId(chatRoom)
                Log.i("$TAG Conversation successfully created [$id] ($groupChatRoomSubject)")
                operationInProgress.postValue(false)
                chatRoomCreatedEvent.postValue(Event(LinphoneUtils.getConversationId(chatRoom)))
            }
        } else {
            Log.e("$TAG Failed to create group conversation [$groupChatRoomSubject]!")
            failGroupCreate(null, "createChatRoom returned null")
        }
    }

    @WorkerThread
    fun createOneToOneChatRoomWith(remote: Address) {
        val core = coreContext.core
        val validation = GroupChatCreateHelper.validateParticipantsBeforeCreate(listOf(remote)) { address ->
            coreContext.contactsManager.findContactByAddress(address)
        }
        if (validation != null) {
            Log.e("$TAG 1:1 blocked: ${validation.logLine}")
            showFormattedRedToast(validation.userMessage, R.drawable.warning_circle)
            return
        }

        val account = OneToOneChatRoomHelper.accountForChat(core, remote) ?: run {
            Log.e(
                "$TAG No suitable account for 1:1 with [${remote.asStringUriOnly()}]"
            )
            showRedToast(R.string.conversation_failed_to_create_toast, R.drawable.warning_circle)
            return
        }

        operationInProgress.postValue(true)

        Log.i(
            "$TAG 1:1 START remote=[${remote.asStringUriOnly()}] " +
                "account=[${account.params.identityAddress?.asStringUriOnly()}]"
        )

        DomainCatalogController.applyHomeRegistrarRoute(account)
        LimeServerDefaults.ensureRuntimeForAccount(core, account)

        val params = coreContext.core.createConferenceParams(null)
        params.isChatEnabled = true
        params.isGroupEnabled = false
        params.subject = AppUtils.getString(R.string.conversation_one_to_one_hidden_subject)
        params.account = account

        val chatParams = params.chatParams ?: return
        chatParams.ephemeralLifetime = 0 // Make sure ephemeral is disabled by default

        if (!OneToOneChatRoomHelper.configureBackend(account, remote, core, params, chatParams)) {
            operationInProgress.postValue(false)
            showRedToast(R.string.conversation_invalid_participant_due_to_security_mode_toast, R.drawable.warning_circle)
            return
        }

        val participants = arrayOf(remote)
        val localAddress = account.params.identityAddress
        val existingChatRoom = OneToOneChatRoomHelper.findReadyOneToOneChatRoom(
            core,
            params,
            localAddress,
            remote
        )
        if (existingChatRoom == null) {
            Log.i(
                "$TAG No existing 1-1 conversation between local account [${localAddress?.asStringUriOnly()}] and remote [${remote.asStringUriOnly()}] was found for given parameters, let's create it"
            )
            OneToOneChatRoomHelper.runWhenAccountRegistered(
                account,
                onReady = {
                    DomainCatalogController.applyHomeRegistrarRoute(account)
                    val chatRoom = core.createChatRoom(params, participants)
                    handleOneToOneChatRoomCreated(chatRoom, chatParams, remote)
                },
                onFailed = {
                    operationInProgress.postValue(false)
                    showRedToast(R.string.conversation_failed_to_create_toast, R.drawable.warning_circle)
                }
            )
        } else {
            Log.w(
                "$TAG A 1-1 conversation between local account [${localAddress?.asStringUriOnly()}] and remote [${remote.asStringUriOnly()}] for given parameters already exists!"
            )
            OneToOneChatRoomHelper.applyOutboundRouteBeforeSend(existingChatRoom)
            pendingCreatedChatRoom = existingChatRoom
            operationInProgress.postValue(false)
            chatRoomCreatedEvent.postValue(Event(LinphoneUtils.getConversationId(existingChatRoom)))
        }
    }

    @WorkerThread
    private fun handleOneToOneChatRoomCreated(
        chatRoom: ChatRoom?,
        chatParams: org.linphone.core.ChatParams,
        remote: Address
    ) {
        if (chatRoom != null) {
            // Сохраняем чат — Fragment перенесёт в sharedViewModel.displayedChatRoom
            pendingCreatedChatRoom = chatRoom

            if (chatParams.backend == ChatRoom.Backend.FlexisipChat) {
                val state = chatRoom.state
                if (state == ChatRoom.State.Created) {
                    val id = LinphoneUtils.getConversationId(chatRoom)
                    Log.i("$TAG 1-1 conversation [$id] has been created")
                    operationInProgress.postValue(false)
                    chatRoomCreatedEvent.postValue(Event(LinphoneUtils.getConversationId(chatRoom)))
                } else {
                    Log.i("$TAG Conversation isn't in Created state yet (state is [$state]), wait for it")
                    watchFlexisipChatRoomCreation(chatRoom)
                }
            } else {
                val id = LinphoneUtils.getConversationId(chatRoom)
                Log.i("$TAG Conversation successfully created [$id]")
                operationInProgress.postValue(false)
                chatRoomCreatedEvent.postValue(Event(LinphoneUtils.getConversationId(chatRoom)))
            }
        } else {
            Log.e("$TAG Failed to create 1-1 conversation with [${remote.asStringUriOnly()}]!")
            operationInProgress.postValue(false)
            showRedToast(R.string.conversation_failed_to_create_toast, R.drawable.warning_circle)
        }
    }

    @UiThread
    fun updateGroupChatButtonVisibility() {
        coreContext.postOnCoreThread { core ->
            val hideGroupChat = core.accountList.none { account ->
                LinphoneUtils.isEndToEndEncryptedChatAvailable(core, account)
            }
            hideGroupChatButton.postValue(hideGroupChat)
        }
    }
}
