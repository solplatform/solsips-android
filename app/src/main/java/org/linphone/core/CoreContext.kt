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
package org.linphone.core

import android.annotation.SuppressLint
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Context.POWER_SERVICE
import android.content.Context.SENSOR_SERVICE
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.AnyThread
import androidx.annotation.UiThread
import androidx.annotation.WorkerThread
import androidx.core.text.isDigitsOnly
import androidx.lifecycle.MutableLiveData
import com.google.firebase.crashlytics.FirebaseCrashlytics
import kotlin.system.exitProcess
import org.linphone.BuildConfig
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.antispam.SpamClassifier
import org.linphone.antispam.SpamSettingsStore
import org.linphone.compatibility.Compatibility
import org.linphone.contacts.ContactsManager
import org.linphone.core.tools.Log
import org.linphone.core.dns.DomainCatalogController
import org.linphone.notifications.NotificationsManager
import org.linphone.telecom.TelecomManager
import org.linphone.ui.call.CallActivity
import org.linphone.utils.ActivityMonitor
import org.linphone.utils.AppUtils
import org.linphone.utils.AudioUtils
import org.linphone.utils.Event
import org.linphone.utils.DismissedChatRoomStore
import org.linphone.utils.FileUtils
import org.linphone.utils.LinphoneUtils

class CoreContext
    @UiThread
    constructor(val context: Context) : HandlerThread("Core Thread") {
    companion object {
        private const val TAG = "[Core Context]"
    }

    lateinit var core: Core

    fun isCoreAvailable(): Boolean {
        return ::core.isInitialized
    }

    val contactsManager = ContactsManager()

    val notificationsManager = NotificationsManager(context)

    val telecomManager = TelecomManager(context)

    @get:AnyThread
    val sdkVersion: String by lazy {
        val sdkVersion = context.getString(R.string.linphone_sdk_version)
        val sdkBranch = context.getString(R.string.linphone_sdk_branch)
        val sdkBuildType = org.linphone.core.BuildConfig.BUILD_TYPE
        "$sdkVersion ($sdkBranch, $sdkBuildType)"
    }

    private val activityMonitor = ActivityMonitor()

    private val outgoingConnectingTone = OutgoingConnectingTone(context)

    private val mainThread = Handler(Looper.getMainLooper())

    var defaultAccountHasVideoConferenceFactoryUri: Boolean = false

    var bearerAuthInfoPendingPasswordUpdate: AuthInfo? = null
    var digestAuthInfoPendingPasswordUpdate: AuthInfo? = null

    var isConnectedToAndroidAuto: Boolean = false

    val bearerAuthenticationRequestedEvent: MutableLiveData<Event<Pair<String, String?>>> by lazy {
        MutableLiveData()
    }

    val digestAuthenticationRequestedEvent: MutableLiveData<Event<String>> by lazy {
        MutableLiveData()
    }

    val clearAuthenticationRequestDialogEvent: MutableLiveData<Event<Boolean>> by lazy {
        MutableLiveData()
    }

    val refreshMicrophoneMuteStateEvent: MutableLiveData<Event<Boolean>> by lazy {
        MutableLiveData()
    }

    val showGreenToastEvent: MutableLiveData<Event<Pair<Int, Int>>> by lazy {
        MutableLiveData()
    }

    val showRedToastEvent: MutableLiveData<Event<Pair<Int, Int>>> by lazy {
        MutableLiveData()
    }

    val showFormattedRedToastEvent: MutableLiveData<Event<Pair<String, Int>>> by lazy {
        MutableLiveData()
    }

    val provisioningAppliedEvent: MutableLiveData<Event<Boolean>> by lazy {
        MutableLiveData()
    }

    val mdmConfigAppliedEvent: MutableLiveData<Event<Boolean>> by lazy {
        MutableLiveData<Event<Boolean>>()
    }

    val mdmConfigRemovedEvent: MutableLiveData<Event<Boolean>> by lazy {
        MutableLiveData<Event<Boolean>>()
    }

    private var filesToExportToNativeMediaGallery = arrayListOf<String>()
    val filesToExportToNativeMediaGalleryEvent: MutableLiveData<Event<List<String>>> by lazy {
        MutableLiveData()
    }

    private var keepAliveServiceStarted = false

    private lateinit var proximityWakeLock: PowerManager.WakeLock

    @SuppressLint("HandlerLeak")
    private lateinit var coreThread: Handler

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        @WorkerThread
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (!addedDevices.isNullOrEmpty()) {
                Log.i("$TAG [${addedDevices.size}] new device(s) have been added:")
                var atLeastOneNewDeviceIsBluetooth = false
                var atLeastOneNewDeviceIsHeadset = false
                for (device in addedDevices) {
                    Log.i(
                        "$TAG Added device [${device.productName}] with ID [${device.id}] and type [${device.type}]"
                    )

                    when (device.type) {
                        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLE_HEARING_AID -> {
                            atLeastOneNewDeviceIsBluetooth = true
                        }

                        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> {
                            atLeastOneNewDeviceIsHeadset = true
                        }
                        else -> {}
                    }
                }

                Log.i("$TAG Reloading sound devices in 500ms")
                postOnCoreThreadDelayed({
                    Log.i("$TAG Reloading sound devices")
                    core.reloadSoundDevices()

                    if (atLeastOneNewDeviceIsBluetooth && core.callsNb > 0 && corePreferences.routeAudioToBluetoothWhenPossible) {
                        Log.i("$TAG It seems a bluetooth device is now available, trying to route audio to it")
                        AudioUtils.routeAudioBluetoothOrHearingAid()
                    } else if (atLeastOneNewDeviceIsHeadset && core.callsNb > 0) {
                        Log.i("$TAG It seems a headset or headphones device is now available, trying to route audio to it")
                        AudioUtils.routeAudioToHeadset()
                    }
                }, 500)
            }
        }

        @WorkerThread
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (!removedDevices.isNullOrEmpty()) {
                Log.i("$TAG [${removedDevices.size}] existing device(s) have been removed")
                for (device in removedDevices) {
                    Log.i(
                        "$TAG Removed device [${device.id}][${device.productName}][${device.type}]"
                    )
                }

                Log.i("$TAG Reloading sound devices in 500ms")
                postOnCoreThreadDelayed({
                    Log.i("$TAG Reloading sound devices")
                    core.reloadSoundDevices()
                }, 500)
            }
        }
    }

    private var previousCallState = Call.State.Idle

    private val antispamStore by lazy { SpamSettingsStore(context) }

    @WorkerThread
    private fun handleIncomingCallAntispam(call: Call) {
        if (call.state != Call.State.IncomingReceived) return

        // Анти-спам привязан к аккаунту, на который звонят (local/to address),
        // а не к «выбранному» в UI (default account).
        val localAddress = call.callLog.toAddress
        val identity = core.accountList.find {
            it.params.identityAddress?.weakEqual(localAddress) == true
        }?.params?.identityAddress?.asStringUriOnly()
            ?: core.defaultAccount?.params?.identityAddress?.asStringUriOnly().orEmpty()
        if (identity.isEmpty()) {
            Log.d("$TAG Antispam: no account identity for incoming call, skipping incoming-call filtering")
            return
        }
        val remote = call.remoteAddress ?: return
        val remoteUri = remote.asStringUriOnly()

        val settings = antispamStore.settingsFor(identity)
        if (!settings.callFilterEnabled) {
            Log.d("$TAG Antispam: call filter disabled for [$identity], letting call from [$remoteUri] ring")
            return
        }

        val friend = contactsManager.findContactByAddress(remote)
        val isInContacts = friend != null && contactsManager.isContactAvailable(friend)
        val isBlacklisted = SpamClassifier.isBlacklisted(remoteUri, antispamStore.blacklist())
        val decision = SpamClassifier.classifyCall(
            isBlacklisted = isBlacklisted,
            isInContacts = isInContacts,
            isServerVerified = false, // P-XMobile-Verified tag parsing lands with server tag-mode (§3)
            settings = settings
        )

        when (decision) {
            SpamClassifier.CallDecision.BLOCKED -> {
                Log.w(
                    "$TAG Antispam: auto-rejecting call from [$remoteUri] for [$identity] " +
                        "(inContacts=$isInContacts, blacklisted=$isBlacklisted)"
                )
                if (call.state == Call.State.IncomingReceived) {
                    call.decline(Reason.Declined)
                }
                if (!isBlacklisted && !settings.silentUnknownCallMisses) {
                    // Mode B: non-contact was auto-rejected -> silent missed-unknown notification.
                    // Full-hard mode (silentUnknownCallMisses) drops it entirely.
                    postOnCoreThreadDelayed({
                        Log.i("$TAG Antispam: showing missed-unknown call notification for [$remoteUri]")
                        notificationsManager.showMissedUnknownCallNotification(remoteUri, identity)
                    }, 1500)
                }
            }
            SpamClassifier.CallDecision.TRUSTED -> {
                Log.d("$TAG Antispam: trusted call from [$remoteUri] (inContacts=$isInContacts)")
            }
            SpamClassifier.CallDecision.UNKNOWN_VERIFIED -> {
                // Verified-but-not-in-contacts: rings; smart-screen marking handled in call UI.
                Log.d("$TAG Antispam: verified unknown call from [$remoteUri] is ringing (mode A)")
            }
            SpamClassifier.CallDecision.UNKNOWN -> {
                // Not in contacts, mode A (smart screen): ring as usual, marking handled in call UI.
                Log.d("$TAG Antispam: unknown call from [$remoteUri] is ringing (mode A)")
            }
        }
    }

    private val coreListener = object : CoreListenerStub() {
        @WorkerThread
        override fun onDefaultAccountChanged(core: Core, account: Account?) {
            defaultAccountHasVideoConferenceFactoryUri = account?.params?.audioVideoConferenceFactoryAddress != null

            val defaultDomain = corePreferences.defaultDomain
            val isAccountOnDefaultDomain = account?.params?.domain == defaultDomain
            val domainFilter = corePreferences.contactsFilter
            Log.i("$TAG Currently selected filter is [$domainFilter]")

            if (!isAccountOnDefaultDomain && domainFilter == defaultDomain) {
                corePreferences.contactsFilter = "*"
                Log.i(
                    "$TAG New default account isn't on default domain, changing filter to any SIP contacts instead"
                )
            } else if (isAccountOnDefaultDomain && domainFilter != "") {
                corePreferences.contactsFilter = defaultDomain
                Log.i("$TAG New default account is on default domain, using that domain as filter instead of wildcard")
            }
        }

        @WorkerThread
        override fun onNetworkReachable(core: Core, reachable: Boolean) {
            if (reachable) {
                Log.i("$TAG Network reachable")
                DomainCatalogController.syncRegistrarForAllAccounts(core)
                DomainCatalogController.syncNatPolicyForAllAccounts(core)
                LimeServerDefaults.ensurePublicDomainDefaultForAllAccounts(core)
                DomainCatalogController.refreshAccountsIfNeeded(core)
                return
            }
            if (!corePreferences.keepServiceAlive) {
                Log.w("$TAG Network marked unreachable and keep-alive is off")
                return
            }
            // Android Data Saver / Huawei background data: SDK treats mobile as unreachable
            // while the UI is in background, so REGISTER never starts and incoming SIP dies.
            Log.w(
                "$TAG SDK marked network unreachable (background/data saver); keep-alive is on, forcing reachable"
            )
            core.isNetworkReachable = true
        }

        @WorkerThread
        override fun onMessagesReceived(
            core: Core,
            chatRoom: ChatRoom,
            messages: Array<out ChatMessage?>
        ) {
            if (corePreferences.makePublicMediaFilesDownloaded && core.maxSizeForAutoDownloadIncomingFiles >= 0) {
                for (message in messages) {
                    // Never do auto media export for ephemeral messages!
                    if (message?.isEphemeral == true) continue

                    for (content in message?.contents.orEmpty()) {
                        if (content.isFile) {
                            val path = content.filePath
                            if (path.isNullOrEmpty()) continue

                            val mime = "${content.type}/${content.subtype}"
                            val mimeType = FileUtils.getMimeType(mime)
                            when (mimeType) {
                                FileUtils.MimeType.Image, FileUtils.MimeType.Video, FileUtils.MimeType.Audio -> {
                                    Log.i("$TAG Added file path [$path] to the list of media to export to native media gallery")
                                    filesToExportToNativeMediaGallery.add(path)
                                }
                                else -> {}
                            }
                        }
                    }
                }
            }

            if (filesToExportToNativeMediaGallery.isNotEmpty()) {
                Log.i("$TAG Creating event with [${filesToExportToNativeMediaGallery.size}] files to export to native media gallery")
                filesToExportToNativeMediaGalleryEvent.postValue(Event(filesToExportToNativeMediaGallery))
            }
        }

        @WorkerThread
        override fun onGlobalStateChanged(core: Core, state: GlobalState, message: String) {
            Log.i("$TAG Global state changed [$state]")

            if (state == GlobalState.On) {
                // Wait for GlobalState.ON as some settings modification won't be saved
                // in RC file if Core isn't ON
                onCoreStarted()
            } else if (state == GlobalState.Shutdown) {
                onCoreStopped()
            }
        }

        @WorkerThread
        override fun onConfiguringStatus(
            core: Core,
            status: ConfiguringState?,
            message: String?
        ) {
            Log.i("$TAG Configuring state changed [$status], message is [$message]")
            if (status == ConfiguringState.Successful) {
                val accounts = core.accountList
                if (core.defaultAccount == null && accounts.isNotEmpty()) {
                    val firstAccount = accounts.firstOrNull()
                    if (firstAccount != null) {
                        val sipUri = firstAccount.params.identityAddress?.asStringUriOnly()
                        Log.w(
                            "$TAG Default account is null but account list isn't empty, using account [$sipUri] as default"
                        )
                        core.defaultAccount = firstAccount
                    }
                }

                provisioningAppliedEvent.postValue(Event(true))
                corePreferences.firstLaunch = false
                showGreenToastEvent.postValue(
                    Event(
                        Pair(
                            org.linphone.R.string.remote_provisioning_config_applied_toast,
                            org.linphone.R.drawable.smiley
                        )
                    )
                )
            } else if (status == ConfiguringState.Failed) {
                showRedToastEvent.postValue(
                    Event(
                        Pair(
                            org.linphone.R.string.remote_provisioning_config_failed_toast,
                            org.linphone.R.drawable.warning_circle
                        )
                    )
                )
            }
        }

        @WorkerThread
        override fun onCallStateChanged(
            core: Core,
            call: Call,
            state: Call.State?,
            message: String
        ) {
            val currentState = call.state
            Log.i(
                "$TAG Call [${call.remoteAddress.asStringUriOnly()}] state changed [$currentState]"
            )
            when (currentState) {
                Call.State.IncomingReceived -> {
                    handleIncomingCallAntispam(call)
                    if (corePreferences.autoAnswerEnabled && call.state == Call.State.IncomingReceived) {
                        val autoAnswerDelay = corePreferences.autoAnswerDelay
                        if (autoAnswerDelay == 0) {
                            Log.w("$TAG Auto answering call immediately")
                            answerCall(call, true)
                        } else {
                            Log.i("$TAG Scheduling auto answering in $autoAnswerDelay milliseconds")
                            postOnCoreThreadDelayed({
                                Log.w("$TAG Auto answering call")
                                answerCall(call, true)
                            }, autoAnswerDelay.toLong())
                        }
                    }
                }
                Call.State.IncomingEarlyMedia -> {
                    if (core.ringDuringIncomingEarlyMedia) {
                        val speaker = core.audioDevices.find {
                            it.type == AudioDevice.Type.Speaker
                        }
                        if (speaker != null) {
                            Log.i("$TAG Ringing during incoming early media enabled, make sure speaker audio device [${speaker.id}] is used")
                            call.outputAudioDevice = speaker
                        } else {
                            Log.w("$TAG No speaker device found, incoming call early media ringing will be played on default device")
                        }
                    }
                }
                Call.State.OutgoingInit, Call.State.OutgoingProgress,
                Call.State.OutgoingRinging, Call.State.OutgoingEarlyMedia -> {
                    if (currentState == Call.State.OutgoingInit) {
                        val conferenceInfo = core.findConferenceInformationFromUri(call.remoteAddress)
                        // Do not show outgoing call view for conference calls, wait for connected state
                        if (conferenceInfo == null) {
                            postOnMainThread {
                                showCallActivity()
                            }
                        } else {
                            Log.i(
                                "$TAG Call peer address matches known conference, delaying in-call UI until Connected state"
                            )
                        }
                    }
                    // Caller ringback (local or early-media) must stay on earpiece, not loudspeaker
                    preferEarpieceForOutgoingDialTone(call)
                    if (currentState == Call.State.OutgoingRinging ||
                        currentState == Call.State.OutgoingEarlyMedia
                    ) {
                        // SDK / Telecom may flip to Speaker shortly after early media starts
                        postOnCoreThreadDelayed({
                            if (call.state == Call.State.OutgoingRinging ||
                                call.state == Call.State.OutgoingEarlyMedia
                            ) {
                                preferEarpieceForOutgoingDialTone(call)
                            }
                        }, 400)
                    }
                }
                Call.State.Connected -> {
                    postOnMainThread {
                        showCallActivity()
                    }
                    restoreLoudspeakerRingerDevice()

                    if (previousCallState == Call.State.IncomingEarlyMedia && core.ringDuringIncomingEarlyMedia && !LinphoneUtils.isVideoEnabled(call)) {
                        Log.i("$TAG Audio call is in Connected state and was in IncomingEarlyMedia before with ring during early media enabled")
                        val earpiece = core.audioDevices.find {
                            it.type == AudioDevice.Type.Earpiece
                        }
                        if (earpiece != null) {
                            Log.i("$TAG Switching audio back to earpiece ([${earpiece.id}])")
                            call.outputAudioDevice = earpiece
                        } else {
                            Log.w("$TAG No earpiece device found")
                        }
                    }

                    if (corePreferences.routeAudioToBluetoothWhenPossible) {
                        Log.i("$TAG Call is connected, trying to route audio to either bluetooth, hearing aid, headphones or headset if available")
                        AudioUtils.routeAudioToAnyConnectedAudioDeviceOtherThanEarpieceAndSpeaker(call)
                    }
                }
                Call.State.StreamsRunning -> {
                    if (previousCallState == Call.State.Connected) {
                        if (corePreferences.automaticallyStartCallRecording && !call.params.isRecording) {
                            if (call.conference == null) { // TODO: FIXME: Conference recordings are currently disabled
                                Log.i("$TAG Auto record calls is enabled, starting it now")
                                call.startRecording()
                            }
                        }

                        if (core.isInBackground) {
                            // App is in background which means user likely answered the call from the notification
                            // In this case start proximity sensor, otherwise CallActivity will handle it
                            postOnMainThread {
                                Log.i("$TAG App is in background, start proximity sensor")
                                enableProximitySensor(true)
                            }
                        }
                    }
                }
                Call.State.Error -> {
                    restoreLoudspeakerRingerDevice()
                    val errorInfo = call.errorInfo
                    Log.w(
                        "$TAG Call error reason is [${errorInfo.reason}](${errorInfo.protocolCode}): ${errorInfo.phrase}"
                    )
                    val text = LinphoneUtils.getCallErrorInfoToast(call)
                    showFormattedRedToastEvent.postValue(
                        Event(Pair(text, org.linphone.R.drawable.warning_circle))
                    )
                }
                Call.State.End, Call.State.Released -> {
                    restoreLoudspeakerRingerDevice()
                    call.params.account?.let { DomainCatalogController.clearPersistedOutboundRoutes(it) }
                }
                else -> {
                }
            }

            updateOutgoingConnectingTone(call, currentState)
            previousCallState = currentState
        }

        @WorkerThread
        override fun onTransferStateChanged(core: Core, transfered: Call, state: Call.State) {
            Log.i(
                "$TAG Transferred call [${transfered.remoteAddress.asStringUriOnly()}] state changed [$state]"
            )
            if (state == Call.State.Connected) {
                val icon = org.linphone.R.drawable.phone_transfer
                showGreenToastEvent.postValue(
                    Event(Pair(org.linphone.R.string.call_transfer_successful_toast, icon))
                )
            }
        }

        @WorkerThread
        override fun onAudioDevicesListUpdated(core: Core) {
            Log.i("$TAG Available audio devices list was updated")
        }

        @WorkerThread
        override fun onFirstCallStarted(core: Core) {
            Log.i("$TAG First call started")
        }

        @WorkerThread
        override fun onLastCallEnded(core: Core) {
            Log.i("$TAG Last call ended")
            val currentCamera = core.videoDevice
            if (currentCamera != "FrontFacingCamera") {
                val frontFacing = core.videoDevicesList.find { it == "FrontFacingCamera" }
                if (frontFacing == null) {
                    Log.w("$TAG Failed to find [FrontFacingCamera] camera, doing nothing...")
                } else {
                    Log.i("$TAG Last call ended, setting [$frontFacing] as the default one")
                    core.videoDevice = frontFacing
                }
            }

            postOnMainThread {
                Log.i("$TAG Releasing proximity sensor if it was enabled")
                enableProximitySensor(false)
            }
        }

        @WorkerThread
        override fun onAuthenticationRequested(core: Core, authInfo: AuthInfo, method: AuthMethod) {
            when (method) {
                AuthMethod.Bearer -> {
                    if (authInfo.authorizationServer == null) {
                        Log.e(
                            "$TAG Authentication request using Bearer method but authorization server is null!"
                        )
                        core.abortAuthentication(null)
                        return
                    }

                    val serverUrl = authInfo.authorizationServer
                    val username = authInfo.username
                    if (!serverUrl.isNullOrEmpty()) {
                        Log.i(
                            "$TAG Authentication requested method is Bearer, starting Single Sign On activity with server URL [$serverUrl] and username [$username]"
                        )
                        bearerAuthInfoPendingPasswordUpdate = authInfo
                        bearerAuthenticationRequestedEvent.postValue(
                            Event(Pair(serverUrl, username))
                        )
                    } else {
                        Log.e(
                            "$TAG Authentication requested method is Bearer but no authorization server was found in auth info!"
                        )
                        core.abortAuthentication(null)
                    }
                }
                AuthMethod.HttpDigest -> {
                    if (authInfo.username == null || authInfo.domain == null || authInfo.realm == null) {
                        Log.e(
                            "$TAG Authentication request using Digest method but either username [${authInfo.username}], domain [${authInfo.domain}] or realm [${authInfo.realm}] is null!"
                        )
                        return
                    }

                    val accountFound = core.accountList.find {
                        it.params.identityAddress?.username == authInfo.username && it.params.identityAddress?.domain == authInfo.domain
                    }
                    if (accountFound == null) {
                        Log.w(
                            "$TAG Failed to find account matching auth info, aborting auth dialog"
                        )
                        return
                    }

                    val identity = "${authInfo.username}@${authInfo.domain}"
                    Log.i(
                        "$TAG Authentication requested method is HttpDigest, showing dialog asking user for password for identity [$identity]"
                    )
                    digestAuthInfoPendingPasswordUpdate = authInfo
                    digestAuthenticationRequestedEvent.postValue(Event(identity))
                }
                AuthMethod.Tls -> {
                    Log.w("$TAG Authentication requested method is TLS, not doing anything...")
                }
                else -> {
                    Log.w("$TAG Unexpected authentication request method [$method]")
                }
            }
        }

        @WorkerThread
        override fun onAccountAdded(core: Core, account: Account) {
            // Prevent this trigger when core is stopped/start in remote prov
            if (core.globalState == GlobalState.Off) return

            Log.i(
                "$TAG New account configured: [${account.params.identityAddress?.asStringUriOnly()}]"
            )
            // Classic Linphone behaviour: if a newly added account has no push support,
            // keep-alive foreground service is required — enable it automatically.
            if (!account.params.isPushNotificationAvailable) {
                if (!corePreferences.keepServiceAlive) {
                    Log.w(
                        "$TAG Newly added account (or the whole Core) doesn't support push notifications, enabling keep-alive foreground service..."
                    )
                    corePreferences.keepServiceAlive = true
                } else {
                    Log.i(
                        "$TAG Newly added account (or the whole Core) doesn't support push notifications but keep-alive foreground service is already enabled, nothing to do"
                    )
                }
                startKeepAliveService()
            }
        }

        @WorkerThread
        override fun onAccountRemoved(core: Core, account: Account) {
            Log.i("$TAG Account [${account.params.identityAddress?.asStringUriOnly()}] removed, clearing auth request dialog if needed")
            account.params.identityAddress?.let { identity ->
                val username = identity.username?.trim().orEmpty()
                val domain = identity.domain?.trim().orEmpty()
                if (username.isNotEmpty() && domain.isNotEmpty()) {
                    SipCredentialMirror.remove(context, username, domain)
                }
            }
            if (account.findAuthInfo() == digestAuthInfoPendingPasswordUpdate) {
                Log.i("$TAG Removed account matches auth info pending password update, removing dialog")
                clearAuthenticationRequestDialogEvent.postValue(Event(true))
                digestAuthInfoPendingPasswordUpdate = null
            }

            if (core.defaultAccount == null || core.defaultAccount == account) {
                Log.w("$TAG Removed account was the default one, choosing another as default if possible")
                val newDefaultAccount = core.accountList.find {
                    it.params.isRegisterEnabled
                } ?: core.accountList.firstOrNull()
                if (newDefaultAccount == null) {
                    Log.e("$TAG Failed to find a new default account!")
                } else {
                    Log.i("$TAG New default account will be [${newDefaultAccount.params.identityAddress?.asStringUriOnly()}]")
                    // Delay changing default account to allow for other onAccountRemoved listeners to trigger first
                    postOnCoreThread {
                        core.defaultAccount = newDefaultAccount
                    }
                }
            }
        }
    }

    private var logcatEnabled: Boolean = corePreferences.printLogsInLogcat

    private var crashlyticsEnabled: Boolean = corePreferences.sendLogsToCrashlytics
    private var crashlyticsAvailable = BuildConfig.CRASHLYTICS_ENABLED

    private val loggingServiceListener = object : LoggingServiceListenerStub() {
        @WorkerThread
        override fun onLogMessageWritten(
            logService: LoggingService,
            domain: String,
            level: LogLevel,
            message: String
        ) {
            if (logcatEnabled) {
                when (level) {
                    LogLevel.Error -> android.util.Log.e(domain, message)
                    LogLevel.Warning -> android.util.Log.w(domain, message)
                    LogLevel.Message -> android.util.Log.i(domain, message)
                    LogLevel.Fatal -> android.util.Log.wtf(domain, message)
                    else -> android.util.Log.d(domain, message)
                }
            }
            if (crashlyticsAvailable && crashlyticsEnabled) {
                FirebaseCrashlytics.getInstance().log("[$domain] [${level.name}] $message")
            }
        }
    }

    private val proximitySensorListener = object : SensorEventListener {
        override fun onAccuracyChanged(
            sensor: Sensor?,
            accuracy: Int
        ) {
        }

        override fun onSensorChanged(event: SensorEvent?) {
            if (event?.sensor?.type == Sensor.TYPE_PROXIMITY) {
                if (event.values[0] == 0f) {
                    Log.i("$TAG Proximity sensor triggered, screen will turn off")
                } else {
                    Log.i("$TAG Proximity sensor released, screen will turn back on")
                }
            }
        }
    }

    init {
        (context as Application).registerActivityLifecycleCallbacks(activityMonitor)
    }

    @WorkerThread
    override fun run() {
        Log.i("$TAG Creating Core")
        Looper.prepare()

        if (BuildConfig.CRASHLYTICS_ENABLED) {
            Log.i("$TAG Crashlytics is enabled, registering logging service listener")
            try {
                FirebaseCrashlytics.getInstance()
                Factory.instance().loggingService.addListener(loggingServiceListener)
            } catch (e: Exception) {
                Log.e("$TAG Failed to instantiate Crashlytics: $e")
                crashlyticsEnabled = false
                crashlyticsAvailable = false
            }
        } else {
            Log.i("$TAG Crashlytics is disabled")
            crashlyticsAvailable = false
        }
        Log.i("=========================================")
        Log.i("==== Linphone-android information dump ====")
        val gitVersion = AppUtils.getString(org.linphone.R.string.linphone_app_version)
        val gitBranch = AppUtils.getString(org.linphone.R.string.linphone_app_branch)
        Log.i("VERSION=${BuildConfig.VERSION_NAME} / ${BuildConfig.VERSION_CODE} ($gitVersion from $gitBranch branch)")
        Log.i("PACKAGE=${BuildConfig.APPLICATION_ID}")
        Log.i("BUILD TYPE=${BuildConfig.BUILD_TYPE}")
        Log.i("=========================================")

        val looper = Looper.myLooper() ?: return
        coreThread = Handler(looper)

        core = Factory.instance().createCoreWithConfig(corePreferences.config, context)
        core.isAutoIterateEnabled = true
        core.addListener(coreListener)

        defaultAccountHasVideoConferenceFactoryUri = core.defaultAccount?.params?.audioVideoConferenceFactoryAddress != null

        coreThread.postDelayed({
            startCore()
            ManagedConfiguration.applyMdmConfigToCore(context, core)
        }, 50)

        Looper.loop()
    }

    override fun quit(): Boolean {
        destroyCore()
        return super.quit()
    }

    override fun quitSafely(): Boolean {
        destroyCore()
        return super.quitSafely()
    }

    @WorkerThread
    fun startCore() {
        Log.i("$TAG Starting Core")

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, coreThread)

        val accounts = core.accountList
        if (core.defaultAccount == null && accounts.isNotEmpty()) {
            Log.e("$TAG No default account set but accounts list not empty!")
            val firstAccount = accounts.first()
            core.defaultAccount = firstAccount
            Log.w("$TAG Set account [${firstAccount?.params?.identityAddress?.asStringUriOnly()}] as default")
        }

        computeUserAgent()
        // Lab Wi-Fi + Domain=public: rport rewrites Contact to router 192.168.1.1 → INVITE undeliverable.
        // Keep phone LAN IP in Contact; Domain stays 195.46.191.38.
        core.config.setBool("sip", "use_rport", false)
        Log.i("$TAG sip.use_rport=0 (REGISTER Contact on phone LAN IP)")
        // Keep cleartext password so Admin API Basic Auth works after restart (default is HA1-only).
        core.config.setInt("sip", "store_ha1_passwd", 0)
        Log.i("$TAG sip.store_ha1_passwd=0 (keep cleartext for Admin)")
        // ICE "P2P first": with TURN enabled liblinphone otherwise picks the relay as the RTP default
        // candidate (media starts through the Coturn even when a direct host path exists, then switches).
        // This makes host the default candidate (host → relay fallback); srflx/relay still participate
        // in ICE checks, so relay remains a working fallback when P2P is impossible.
        core.config.setBool("net", "dont_default_to_stun_candidates", true)
        Log.i("$TAG net.dont_default_to_stun_candidates=1 (ICE default = host, relay as fallback)")
        // Catalog pseudo-domain TLS trust (DNS leaf certs). MDM may override rootCa after startCore.
        CatalogRootCa.installAndApply(context, core)
        DomainCatalogController.init(context)
        ensureAccountScopedAuthInfos(core)
        Log.i("$TAG Core has been configured with user-agent [${core.userAgent}], starting it")
        core.start()
        // After start the Core has fully loaded accounts and AuthInfo from the config;
        // re-run so a missing scoped credential is restored from the on-device mirror
        // even when accounts only become visible at start time.
        ensureAccountScopedAuthInfos(core)
    }

    @WorkerThread
    fun onCoreStarted() {
        Log.i("$TAG Core started, updating configuration if required")
        core.videoCodecPriorityPolicy = CodecPriorityPolicy.Auto

        // Set in the Core the list of directories from which it is allowed to delete a file related to a chat message
        val paths = arrayListOf<String>()
        if (Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED) {
            paths.add(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.absolutePath.orEmpty())
            paths.add(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)?.absolutePath.orEmpty())
            paths.add(context.getExternalFilesDir(Compatibility.getRecordingsDirectory())?.absolutePath.orEmpty())
        }
        paths.add(context.filesDir?.absolutePath.orEmpty())
        val pathsArray = arrayOfNulls<String>(paths.size)
        paths.toArray(pathsArray)
        core.setChatMessageFilesDirectories(pathsArray)
        for (path in paths) {
            Log.i("$TAG Adding path [$path] to list of directories from which Core is allowed to delete files from")
        }

        val currentVersion = BuildConfig.VERSION_CODE
        val oldVersion = corePreferences.linphoneConfigurationVersion
        Log.w("$TAG Current configuration version is [$oldVersion]")

        if (oldVersion < currentVersion) {
            Log.w("$TAG Migrating configuration to [$currentVersion]")

            if (oldVersion < 600000) { // 6.0.0 initial release
                configurationMigration5To6()
            } else if (oldVersion < 600004) { // 6.0.4
                // Push for third-party SIP accounts used to be force-disabled here (domain
                // whitelist era). Since the PushPolicy rework every domain is push-capable
                // (RFC 8599 pn-* in REGISTER) — nothing to migrate.
            } else if (oldVersion < 600009) { // 6.0.9
                removePortFromSipIdentity()
            } else if (oldVersion < 602000) { // 6.2.0
                if (!core.isChatMessageFilesDeletionEnabled) {
                    core.isChatMessageFilesDeletionEnabled = true
                    Log.i("$TAG Core is allowed to automatically delete files from previously logged directories when a chat message is deleted")
                }

                val rlsUri = core.config.getString("sip", "rls_uri", "").orEmpty()
                if (rlsUri.isNotEmpty()) {
                    var accountOnDefaultDomainFound = false
                    for (account in core.accountList) {
                        if (account.params.identityAddress?.domain == corePreferences.defaultDomain) {
                            accountOnDefaultDomainFound = true
                            break
                        }
                    }
                    if (!accountOnDefaultDomainFound) {
                        Log.w("$TAG Removing rls_uri from [sip] section & all friend lists to prevent sending SUBSCRIBE")
                        core.config.setString("sip", "rls_uri", "")
                        for (friendList in core.friendsLists) {
                            if (friendList.rlsAddress != null) {
                                Log.i("$TAG Removing RLS URI from friend list [${friendList.displayName}]")
                                friendList.rlsAddress = null
                            }
                        }
                    } else {
                        Log.i("$TAG Keeping RLS URI as an account on the default domain has been found")
                    }
                }
            }

            // Independent of the branch above: any install older than 6.02.006 gets safe early-media defaults
            if (oldVersion < 602006) {
                applyDefaultEarlyMediaPreferences()
            }

            if (oldVersion < 602008) {
                PushPolicy.seedCompatibleDomains(core, corePreferences)
                PushPolicy.syncAllAccounts(core, corePreferences)
            }

            // Адрес приёма журналов здесь не подставляем: он берётся из каталога (LogCollectionDefaults
            // ниже), а адреса linphone.org вычищаются — приложение не шлёт журналы на чужой сервер.

            corePreferences.linphoneConfigurationVersion = currentVersion
            Log.w(
                "$TAG Core configuration updated to version [${corePreferences.linphoneConfigurationVersion}]"
            )
        } else {
            Log.i("$TAG No configuration migration required")
        }

        applyDefaultEarlyMediaPreferences()

        contactsManager.onCoreStarted(core)
        telecomManager.onCoreStarted(core)
        notificationsManager.onCoreStarted(core, oldVersion < 600000) // Re-create channels when migrating from a non 6.0 version
        Log.i("$TAG Started contacts, telecom & notifications managers")

        DomainCatalogController.init(context)
        DomainCatalogController.applyCatalogDnsHosts(core)
        syncChatPrerequisitesForAllAccounts(core)
        FileTransferServerDefaults.sanitizeUpstreamUrl(core)
        core.defaultAccount?.let { FileTransferServerDefaults.ensureRuntimeForAccount(core, it) }
        LogCollectionDefaults.sanitizeUpstreamUrl(core)
        core.defaultAccount?.let { LogCollectionDefaults.ensureRuntimeForAccount(core, it) }
        // Встроенная проверка обновлений Linphone выключена: SDK запрашивает с серверов Linphone
        // файлы недокументированного формата (на самом download.linphone.org очевидные пути дают 404).
        // Обновления проверяет AppUpdateChecker по <brand>-version.txt, который публикует
        // scripts/build-download-prod.ps1. Адрес чистим при каждом старте: у установок, обновившихся
        // с 5.x, он остался в .linphonerc, а одноразовая миграция 5→6 для них уже давно прошла.
        val storedUpdateRoot = corePreferences.checkForUpdateServerUrl
        if (storedUpdateRoot.isNotEmpty()) {
            Log.w("$TAG Disabling built-in Linphone update check (was [$storedUpdateRoot])")
            corePreferences.checkForUpdateServerUrl = ""
        }
        LimeServerDefaults.ensureRuntimeForAllAccounts(core)
        DismissedChatRoomStore.purgeFromCore(core)
        PushPolicy.seedCompatibleDomains(core, corePreferences)
        PushPolicy.syncAllAccounts(core, corePreferences)
        // FCM token may arrive after first sync; re-apply push flags once Core reports push ready.
        schedulePushPolicyResync()
        // Do NOT call syncRegistrarForAllAccounts/syncNatPolicyForAllAccounts here:
        // they run HTTP resolve (up to 8+8s per domain) on the Core thread and make startup
        // (or push wake) hang before REGISTER. REGISTER starts immediately with the values
        // already stored on the account; catalog reconcile runs later by scheduleDomainCatalogRefresh.
        scheduleDomainCatalogRefresh()
        postOnCoreThreadDelayed({
            if (!isCoreAvailable()) return@postOnCoreThreadDelayed
            Log.i("$TAG Startup: applying catalog registrar/NAT asynchronously after initial REGISTER")
            DomainCatalogController.syncRegistrarForAllAccounts(core)
            DomainCatalogController.syncNatPolicyForAllAccounts(core)
            // Real (public) domains are never in our catalog, so give such accounts the conventional
            // per-domain LIME URL once (they cannot fetch keys without it — product decision).
            LimeServerDefaults.ensurePublicDomainDefaultForAllAccounts(core)
        }, 1_500L)

        // Classic Linphone: keep-alive is the user's choice (Settings / Lab switch).
        // Only accounts added without push support enable it automatically (onAccountAdded).
        if (corePreferences.keepServiceAlive) {
            Log.i("$TAG Keep alive service is enabled, starting it for SIP without push")
            startKeepAliveService()
        }

        val powerManager = context.getSystemService(POWER_SERVICE) as PowerManager
        if (!powerManager.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            Log.w("$TAG PROXIMITY_SCREEN_OFF_WAKE_LOCK isn't supported on this device!")
        } else {
            proximityWakeLock = powerManager.newWakeLock(
                PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,
                "${context.packageName};proximity_sensor"
            )
            val sensorManager = context.getSystemService(SENSOR_SERVICE) as SensorManager
            val proximity = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
            val added = sensorManager.registerListener(proximitySensorListener, proximity, SensorManager.SENSOR_DELAY_NORMAL)
            if (!added) {
                Log.e("$TAG Failed to add proximity sensor listener!")
            }
        }
    }

    @WorkerThread
    private fun onCoreStopped() {
        Log.w("$TAG Core is being shut down, notifying managers so they can remove their listeners and do some cleanup if needed")
        val sensorManager = context.getSystemService(SENSOR_SERVICE) as SensorManager
        sensorManager.unregisterListener(proximitySensorListener)

        contactsManager.onCoreStopped(core)
        telecomManager.onCoreStopped(core)
        notificationsManager.onCoreStopped(core)
    }

    @WorkerThread
    private fun destroyCore() {
        if (!::core.isInitialized) {
            return
        }

        val state = core.globalState
        if (state != GlobalState.On) {
            Log.w("$TAG Core is in state [$state], do not continue destroy process")
            return
        }
        Log.w("$TAG Stopping Core and destroying context related objects")

        postOnMainThread {
            (context as Application).unregisterActivityLifecycleCallbacks(activityMonitor)
        }

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)

        core.stop()

        // It's very unlikely the process will survive until the Core reaches GlobalStateOff sadly
        Log.w("$TAG Core has been shut down")
        exitProcess(0)
    }

    @AnyThread
    fun isReady(): Boolean {
        return ::core.isInitialized
    }

    @AnyThread
    fun pingSipRegistration(reason: String, forceRefresh: Boolean = false) {
        postOnCoreThread { core ->
            if (corePreferences.keepServiceAlive && !core.isNetworkReachable) {
                Log.w("$TAG Keep-alive ping ($reason): SDK said unreachable, forcing reachable")
                core.isNetworkReachable = true
            }
            if (forceRefresh) {
                if (core.callsNb > 0) {
                    Log.i("$TAG Keep-alive ping ($reason): call active, skip forced refreshRegisters")
                    return@postOnCoreThread
                }
                Log.i("$TAG Keep-alive ping ($reason): forced refreshRegisters")
                DomainCatalogController.refreshAccountsIfNeeded(core)
                core.refreshRegisters()
                return@postOnCoreThread
            }
            if (core.callsNb > 0) {
                Log.i("$TAG Keep-alive ping ($reason): call active, skip registration recovery")
                return@postOnCoreThread
            }
            // Primary down → move catalog REGISTER to backup before refreshRegister (live Contact).
            // В режиме fallback-only каталог вызывается только при реальной ошибке регистрации.
            if (!DomainCatalogController.isFallbackOnlyMode()) {
                DomainCatalogController.refreshAccountsIfNeeded(core)
            }
            var recovered = 0
            for (account in core.accountList) {
                val identity = account.params.identityAddress?.asStringUriOnly().orEmpty()
                when (account.state) {
                    RegistrationState.Failed,
                    RegistrationState.None,
                    RegistrationState.Cleared -> {
                        recovered++
                        Log.w(
                            "$TAG Keep-alive ping ($reason): account [$identity] " +
                                "${account.state} → refreshRegister"
                        )
                        // В режиме fallback-only вызываем каталог как фоллбэк при реальной ошибке.
                        if (DomainCatalogController.isFallbackOnlyMode()) {
                            val domain = account.params.identityAddress?.domain ?: ""
                            if (domain.isNotEmpty()) {
                                val catalogEntry = DomainCatalogController.resolveAsFallback(domain)
                                if (catalogEntry != null) {
                                    Log.i("$TAG Catalog fallback resolved for [$domain]: primary=[${catalogEntry.primaryExternalIp}]")
                                    DomainCatalogController.applyPrimaryToAccountParams(core, account.params, catalogEntry, account.params.serverAddress?.transport ?: TransportType.Tcp)
                                }
                            }
                        }
                        account.refreshRegister()
                    }
                    else -> {
                        Log.i(
                            "$TAG Keep-alive ping ($reason): account [$identity] " +
                                "${account.state}, skip refresh"
                        )
                    }
                }
            }
            if (recovered == 0) {
                Log.i("$TAG Keep-alive ping ($reason): all accounts OK, no REGISTER sent")
            }
        }
    }

    @AnyThread
    fun postOnCoreThread(
        @WorkerThread lambda: (core: Core) -> Unit
    ) {
        if (::coreThread.isInitialized) {
            coreThread.post {
                lambda.invoke(core)
            }
        } else {
            Log.e("$TAG Core's thread not initialized yet!")
        }
    }

    @AnyThread
    fun postOnCoreThreadDelayed(
        @WorkerThread lambda: (core: Core) -> Unit,
        delay: Long
    ) {
        if (::coreThread.isInitialized) {
            coreThread.postDelayed({
                lambda.invoke(core)
            }, delay)
        } else {
            Log.e("$TAG Core's thread not initialized yet!")
        }
    }

    @AnyThread
    fun postOnCoreThreadWhenAvailableForHeavyTask(@WorkerThread lambda: (core: Core) -> Unit, name: String) {
        postOnCoreThread {
            if (core.callsNb >= 1) {
                Log.i("$TAG At least one call is active, wait until there is no more call before executing lambda [$name] (checking again in 1 sec)")
                coreContext.postOnCoreThreadDelayed({
                    postOnCoreThreadWhenAvailableForHeavyTask(lambda, name)
                }, 1000)
            } else {
                Log.i("$TAG No active call at the moment, executing lambda [$name] right now")
                lambda.invoke(core)
            }
        }
    }

    @AnyThread
    fun postOnMainThread(
        @UiThread lambda: () -> Unit
    ) {
        mainThread.post {
            lambda.invoke()
        }
    }

    @UiThread
    fun onForeground() {
        postOnCoreThread {
            // We can't rely on defaultAccount?.params?.isPublishEnabled
            // as it will be modified by the SDK when changing the presence status
            if (corePreferences.publishPresence) {
                Log.i("$TAG App is in foreground, PUBLISHING presence as Online")
                core.consolidatedPresence = ConsolidatedPresence.Online
            }

            if (corePreferences.keepServiceAlive && !keepAliveServiceStarted) {
                startKeepAliveService()
            }
        }
    }

    @UiThread
    fun onBackground() {
        postOnCoreThread {
            // We can't rely on defaultAccount?.params?.isPublishEnabled
            // as it will be modified by the SDK when changing the presence status
            if (corePreferences.publishPresence) {
                Log.i("$TAG App is in background, un-PUBLISHING presence info")
                // We don't use ConsolidatedPresence.Busy but Offline to do an unsubscribe,
                // Flexisip will handle the Busy status depending on other devices
                core.consolidatedPresence = ConsolidatedPresence.Offline
            }
        }

        // Android/OEMs are the most likely to have dropped the ongoing keep-alive
        // notification while the app was in the foreground: check it now that we leave the
        // foreground (it is only re-posted when it really disappeared).
        postOnMainThread {
            notificationsManager.ensureKeepAliveServiceForegroundNotification("app-background")
        }
    }

    @WorkerThread
    fun updateAuthInfo(password: String) {
        val authInfo = digestAuthInfoPendingPasswordUpdate
        if (authInfo != null) {
            Log.i(
                "$TAG Updating password for username [${authInfo.username}] using auth info [$authInfo]"
            )
            authInfo.password = password
            core.addAuthInfo(authInfo)
            // Mirror the fresh password so a later config rewrite can't make the user retype it.
            val username = authInfo.username?.trim().orEmpty()
            val domain = authInfo.domain?.trim()?.takeIf { it.isNotEmpty() } ?: authInfo.realm?.trim().orEmpty()
            if (username.isNotEmpty() && domain.isNotEmpty()) {
                SipCredentialMirror.store(context, username, domain, password)
            }
            digestAuthInfoPendingPasswordUpdate = null
            core.refreshRegisters()
        } else {
            Log.e("$TAG No pending auth info for digest authentication!")
        }
    }

    @AnyThread
    fun abortBearerAuthIfAny() {
        coreContext.postOnCoreThread { core ->
            if (bearerAuthInfoPendingPasswordUpdate != null) {
                Log.e("$TAG Aborting bearer authentication")
                core.abortAuthentication(bearerAuthInfoPendingPasswordUpdate)
            }
        }
    }

    @WorkerThread
    fun isAddressMyself(address: Address): Boolean {
        val found = core.accountList.find {
            it.params.identityAddress?.weakEqual(address) == true
        }
        return found != null
    }

    @WorkerThread
    fun clearFilesToExportToNativeGallery() {
        filesToExportToNativeMediaGallery.clear()
    }

    @WorkerThread
    fun startAudioCall(
        address: Address,
        forceZRTP: Boolean = false,
        localAddress: Address? = null,
        skipNetworkReachabilityTest: Boolean = false
    ) {
        val params = core.createCallParams(null)
        params?.isVideoEnabled = false
        startCall(address, params, forceZRTP, localAddress, skipNetworkReachabilityTest)
    }

    @WorkerThread
    fun startVideoCall(
        address: Address,
        forceZRTP: Boolean = false,
        localAddress: Address? = null,
        skipNetworkReachabilityTest: Boolean = false
    ) {
        val params = core.createCallParams(null)
        params?.isVideoEnabled = true
        params?.videoDirection = MediaDirection.SendRecv
        startCall(address, params, forceZRTP, localAddress, skipNetworkReachabilityTest)
    }

    @WorkerThread
    fun startCall(
        address: Address,
        callParams: CallParams? = null,
        forceZRTP: Boolean = false,
        localAddress: Address? = null,
        skipNetworkReachabilityTest: Boolean = false
    ) {
        if (!skipNetworkReachabilityTest && !core.isNetworkReachable) {
            Log.e("$TAG Network unreachable, abort outgoing call")
            return
        }

        val currentCall = core.currentCall
        if (currentCall != null) {
            Log.w(
                "$TAG Found current call [${currentCall.remoteAddress.asStringUriOnly()}], pausing it first"
            )
            currentCall.pause()
        }

        val params = callParams ?: core.createCallParams(null)
        if (params == null) {
            val call = core.inviteAddress(address)
            Log.w("$TAG Starting call $call without params")
            return
        }

        if (forceZRTP) {
            params.mediaEncryption = MediaEncryption.ZRTP
        }

        params.recordFile = LinphoneUtils.getRecordingFilePathForAddress(address)

        if (localAddress != null) {
            val account = core.accountList.find { account ->
                account.params.identityAddress?.weakEqual(localAddress) == true
            }
            if (account != null) {
                params.account = account
                Log.i(
                    "$TAG Using account matching address ${localAddress.asStringUriOnly()} as From"
                )
            } else {
                val defaultAccount = core.defaultAccount
                params.account = defaultAccount
                Log.e(
                    "$TAG Failed to find account matching address ${localAddress.asStringUriOnly()}, using default one [${defaultAccount?.params?.identityAddress?.asStringUriOnly()}]"
                )
            }
        } else {
            val defaultAccount = core.defaultAccount
            params.account = defaultAccount
            Log.i("$TAG No local address given, using default account [${defaultAccount?.params?.identityAddress?.asStringUriOnly()}]")
        }

        // Catalog: primary down → emergency REGISTER on backup + INVITE via same hop.
        val routedToBackup = DomainCatalogController.applyCallRouteHint(core, params.account, params)
        if (routedToBackup) {
            // Do not wait for the normal TTL tick — probe primary (+ resolve) in 1 minute.
            postOnCoreThreadDelayed({
                if (!isCoreAvailable()) return@postOnCoreThreadDelayed
                Log.i("$TAG Emergency call used backup — recovery catalog refresh")
                DomainCatalogController.refreshAccountsIfNeeded(core)
            }, 60_000L)
        }
        params.account?.let { account ->
            DomainCatalogController.applyRegistrarRouteIfNeeded(account, address.domain)
            params.account = account
        }

        val username = address.username.orEmpty()
        val domain = address.domain.orEmpty()
        val account = params.account ?: core.defaultAccount
        if (account != null && Compatibility.isIpAddress(domain)) {
            Log.i("$TAG SIP URI [${address.asStringUriOnly()}] seems to have an IP address as domain")
            if (username.isNotEmpty() && (username.startsWith("+") || username.isDigitsOnly())) {
                val identityDomain = account.params.identityAddress?.domain
                Log.w("$TAG Username [$username] looks like a phone number, replacing domain [$domain] by the local account one [$identityDomain]")
                if (identityDomain != null) {
                    val newAddress = address.clone()
                    newAddress.domain = identityDomain

                    core.inviteAddressWithParams(newAddress, params)
                    Log.i("$TAG Starting call to [${newAddress.asStringUriOnly()}]")
                    return
                }
            }
        }

        core.inviteAddressWithParams(address, params)
        Log.i("$TAG Starting call to [${address.asStringUriOnly()}]")
    }

    @WorkerThread
    fun switchCamera() {
        val currentDevice = core.videoDevice
        Log.i("$TAG Current camera device is $currentDevice")

        for (camera in core.videoDevicesList) {
            if (camera != currentDevice && camera != "StaticImage: Static picture") {
                Log.i("$TAG New camera device will be $camera")
                core.videoDevice = camera
                break
            }
        }

        val call = core.currentCall
        if (call == null) {
            Log.w("$TAG Switching camera while not in call")
            return
        }
        call.update(null)
    }

    @WorkerThread
    fun showSwitchCameraButton(): Boolean {
        return core.isVideoCaptureEnabled && core.videoDevicesList.size > 2 // Count StaticImage camera
    }

    @WorkerThread
    fun answerCall(call: Call, autoAnswer: Boolean = false) {
        Log.i(
            "$TAG Answering call with remote address [${call.remoteAddress.asStringUriOnly()}] and to address [${call.toAddress.asStringUriOnly()}]"
        )
        val params = core.createCallParams(call)
        if (params == null) {
            Log.w("$TAG Answering call without params!")
            call.accept()
            return
        }

        params.recordFile = LinphoneUtils.getRecordingFilePathForAddress(call.remoteAddress)

        /*if (LinphoneUtils.checkIfNetworkHasLowBandwidth(context)) {
            Log.w("$TAG Enabling low bandwidth mode!")
            params.isLowBandwidthEnabled = true
        }*/

        if (call.callLog.wasConference()) {
            // Prevent incoming group call to start in audio only layout
            // Do the same as the conference waiting room
            params.isVideoEnabled = true
            params.videoDirection = if (core.videoActivationPolicy.automaticallyInitiate) MediaDirection.SendRecv else MediaDirection.RecvOnly
            Log.i(
                "$TAG Enabling video on call params to prevent audio-only layout when answering"
            )
        } else if (autoAnswer) {
            val videoBothWays = corePreferences.autoAnswerVideoCallsWithVideoDirectionSendReceive
            if (videoBothWays) {
                Log.i("$TAG Call is being auto-answered, requesting video in both ways according to user setting")
                params.videoDirection = MediaDirection.SendRecv
            }
        }

        call.acceptWithParams(params)
    }

    @WorkerThread
    fun terminateCall(call: Call) {
        val conference = call.conference
        if (conference != null) {
            Log.i("$TAG Terminating conference [${call.remoteAddress.asStringUriOnly()}]")
            conference.terminate()
        } else {
            if (call.dir == Call.Dir.Incoming && LinphoneUtils.isCallIncoming(call.state)) {
                val reason = if (call.core.callsNb > 1) Reason.Busy else Reason.Declined
                Log.i(
                    "$TAG Declining call [${call.remoteAddress.asStringUriOnly()}] with reason [$reason]"
                )
                call.decline(reason)
            } else {
                Log.i("$TAG Terminating call [${call.remoteAddress.asStringUriOnly()}]")
                call.terminate()
            }
        }
    }

    @UiThread
    fun showCallActivity() {
        Log.i("$TAG Starting Call activity")
        val intent = Intent(context, CallActivity::class.java)
        // This flag is required to start an Activity from a Service context
        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        )
        val options = Compatibility.getPendingIntentActivityOptions(true)
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            options.toBundle()
        )

        val senderOptions = Compatibility.getPendingIntentActivityOptions(false)
        Compatibility.sendPendingIntent(pendingIntent, senderOptions.toBundle())
    }

    @WorkerThread
    private fun schedulePushPolicyResync() {
        if (!BuildConfig.FCM_AVAILABLE) return
        for (delayMs in longArrayOf(2_000L, 6_000L)) {
            postOnCoreThreadDelayed({
                if (!isCoreAvailable()) return@postOnCoreThreadDelayed
                if (!core.isPushNotificationAvailable) return@postOnCoreThreadDelayed
                Log.i("$TAG FCM ready — re-sync push policy for catalog accounts")
                PushPolicy.syncAllAccounts(core, corePreferences)
            }, delayMs)
        }
    }

    @WorkerThread
    private fun scheduleDomainCatalogRefresh() {
        val delayMs = DomainCatalogController.nextCheckDelayMinutes().coerceAtLeast(1L) * 60_000L
        postOnCoreThreadDelayed({
            if (!isCoreAvailable()) return@postOnCoreThreadDelayed
            DomainCatalogController.refreshAccountsIfNeeded(core)
            scheduleDomainCatalogRefresh()
        }, delayMs)
        Log.i("$TAG Next domain catalog refresh in [${delayMs / 1000}s]")
    }

    @WorkerThread
    fun startKeepAliveService() {
        if (keepAliveServiceStarted) {
            Log.w("$TAG Keep alive service already started, skipping")
            return
        }

        val serviceIntent = Intent(Intent.ACTION_MAIN).setClass(
            context,
            CoreKeepAliveThirdPartyAccountsService::class.java
        )
        Log.i("$TAG Starting Keep alive for third party accounts Service")
        try {
            context.startService(serviceIntent)
            keepAliveServiceStarted = true
            if (!core.isNetworkReachable) {
                Log.w("$TAG Keep-alive started while network was marked unreachable, forcing reachable so REGISTER can run")
                core.isNetworkReachable = true
            }
        } catch (e: Exception) {
            Log.e("$TAG Failed to start keep alive service: $e")
        }
    }

    @WorkerThread
    fun stopKeepAliveService() {
        val serviceIntent = Intent(Intent.ACTION_MAIN).setClass(
            context,
            CoreKeepAliveThirdPartyAccountsService::class.java
        )
        Log.i(
            "$TAG Stopping Keep alive for third party accounts Service"
        )
        context.stopService(serviceIntent)
        keepAliveServiceStarted = false
    }

    @WorkerThread
    fun computeUserAgent() {
        val savedDeviceName = corePreferences.deviceName
        val deviceName = if (savedDeviceName.isEmpty()) {
            Log.i("$TAG Device name not fetched yet, doing it now")
            AppUtils.getDeviceName(context)
        } else if (savedDeviceName.contains("'")) {
            // Some VoIP providers such as voip.ms seem to not like apostrophe in user-agent
            // https://github.com/BelledonneCommunications/linphone-android/issues/2287
            Log.i("$TAG Found an apostrophe in device name, removing it")
            savedDeviceName.replace("'", "")
        } else {
            savedDeviceName
        }
        if (savedDeviceName != deviceName) {
            corePreferences.deviceName = deviceName
        }
        Log.i("$TAG Device name for user-agent is [$deviceName]")

        val appName = context.getString(org.linphone.R.string.app_name)
        val androidVersion = BuildConfig.VERSION_NAME
        val userAgent = "${appName}Android/$androidVersion ($deviceName) LinphoneSDK"
        val sdkVersion = context.getString(R.string.linphone_sdk_version)
        val sdkBranch = context.getString(R.string.linphone_sdk_branch)
        val sdkUserAgent = "$sdkVersion ($sdkBranch)"
        core.setUserAgent(userAgent, sdkUserAgent)
    }

    @WorkerThread
    private fun removePortFromSipIdentity() {
        for (account in core.accountList) {
            val params = account.params
            val identity = params.identityAddress
            if (identity != null && identity.port != 0) {
                val clone = params.clone()
                val newIdentity = identity.clone()
                newIdentity.port = 0
                clone.identityAddress = newIdentity
                Log.w("$TAG Found account with identity address [${identity.asStringUriOnly()}] that contains port information in domain, removing port information in new identity [${newIdentity.asStringUriOnly()}]")
                account.params = clone
            }
        }
    }

    /**
     * Product default: early media off so dialing/ringback does not force Speaker
     * (see IncomingEarlyMedia + ringDuringIncomingEarlyMedia in onCallStateChanged).
     */
    @WorkerThread
    private fun applyDefaultEarlyMediaPreferences() {
        corePreferences.acceptEarlyMedia = false
        corePreferences.allowOutgoingEarlyMedia = false
        core.ringDuringIncomingEarlyMedia = false
        core.config.setBool("sip", "incoming_calls_early_media", false)
        core.config.setBool("misc", "real_early_media", false)
        core.config.setBool("sound", "ring_during_incoming_early_media", false)
        Log.i(
            "$TAG Early media defaults applied: accept=0, outgoing_real=0, ring_during_incoming=0"
        )
    }

    /**
     * Outgoing "connecting" tone while the call waits for signaling to answer.
     *
     * Flexisip holds the INVITE during an FCM wake (fork-late), so 180 Ringing can take
     * ~10-20 s. During that OutgoingInit/OutgoingProgress window we play a distinct short
     * tone in the earpiece (same ringer device as the standard local ringback). As soon as
     * the call reaches OutgoingRinging / early media / connected / ended, the tone stops and
     * the SDK plays the standard ringback by itself (180 Ringing) or real media takes over.
     */
    @WorkerThread
    private fun updateOutgoingConnectingTone(call: Call, state: Call.State) {
        if (state == Call.State.OutgoingInit || state == Call.State.OutgoingProgress) {
            // Start slightly late so a fast 180/answer (normal online callee) does not blip.
            postOnCoreThreadDelayed({
                if (call.state == Call.State.OutgoingInit || call.state == Call.State.OutgoingProgress) {
                    outgoingConnectingTone.start()
                }
            }, 400L)
        } else {
            outgoingConnectingTone.stop()
        }
    }

    /**
     * Outgoing dial tone / ringback: use headset/BT if present, otherwise earpiece.
     * Also points Core ringer device at earpiece — local ringback often uses ringer (speaker).
     */
    @WorkerThread
    private fun preferEarpieceForOutgoingDialTone(call: Call) {
        if (corePreferences.routeAudioToBluetoothWhenPossible) {
            AudioUtils.routeAudioToAnyConnectedAudioDeviceOtherThanEarpieceAndSpeaker(call)
        }
        val outputType = call.outputAudioDevice?.type
        val keepHeadsetOrBt = outputType == AudioDevice.Type.Bluetooth ||
            outputType == AudioDevice.Type.HearingAid ||
            outputType == AudioDevice.Type.Headset ||
            outputType == AudioDevice.Type.Headphones
        if (!keepHeadsetOrBt) {
            Log.i(
                "$TAG Outgoing dial tone: force earpiece (was [${outputType ?: "null"}])"
            )
            AudioUtils.routeAudioToEarpiece(call)
            val earpiece = core.audioDevices.find {
                it.type == AudioDevice.Type.Earpiece &&
                    it.hasCapability(AudioDevice.Capabilities.CapabilityPlay)
            }
            if (earpiece != null) {
                core.outputAudioDevice = earpiece
                core.defaultOutputAudioDevice = earpiece
                // Local ringback file is played on the ringer device (defaults to loudspeaker)
                val ringerResult = core.setRingerDevice(earpiece.id)
                Log.i(
                    "$TAG Outgoing dial tone: ringerDevice -> [${earpiece.id}] result=$ringerResult"
                )
            }
            // Android Telecom / AudioManager often keeps speakerphoneOn during dialing
            try {
                val audioManager =
                    context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                if (audioManager.isSpeakerphoneOn) {
                    Log.i("$TAG Outgoing dial tone: AudioManager.setSpeakerphoneOn(false)")
                    audioManager.isSpeakerphoneOn = false
                }
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            } catch (e: Exception) {
                Log.w("$TAG Failed to clear AudioManager speakerphone: $e")
            }
        }
    }

    /** Incoming ringtone must stay on loudspeaker after we temporarily used earpiece for dial tone. */
    @WorkerThread
    private fun restoreLoudspeakerRingerDevice() {
        val speaker = core.audioDevices.find {
            it.type == AudioDevice.Type.Speaker &&
                it.hasCapability(AudioDevice.Capabilities.CapabilityPlay)
        } ?: return
        val current = core.ringerDevice
        if (current == speaker.id) return
        val result = core.setRingerDevice(speaker.id)
        Log.i("$TAG Restored ringerDevice to speaker [${speaker.id}] result=$result")
    }

    /**
     * Keep one credential per SIP identity. This lets liblinphone select the password by
     * (realm, username, domain) when several accounts use the same username.
     *
     * Existing credentials are never removed or rewritten. A missing scoped entry is copied
     * only when the account already exposes a cleartext password.
     */
    @WorkerThread
    private fun ensureAccountScopedAuthInfos(core: Core) {
        for (account in core.accountList) {
            val identity = account.params.identityAddress ?: continue
            val username = identity.username?.trim().orEmpty()
            val domain = identity.domain?.trim().orEmpty()
            if (username.isEmpty() || domain.isEmpty()) continue

            val found = core.findAuthInfo(domain, username, domain)
            val exact = found?.realm.equals(domain, ignoreCase = true) &&
                found?.domain.equals(domain, ignoreCase = true)
            if (exact) {
                // Keep the on-device mirror fresh (heals old installs after a code update).
                found?.password?.let { password ->
                    if (password.isNotEmpty()) {
                        SipCredentialMirror.store(context, username, domain, password)
                    }
                }
                continue
            }

            val source = account.findAuthInfo() ?: found ?: core.findAuthInfo(null, username, domain)
            val password = source?.password
            if (password.isNullOrEmpty()) {
                // Last resort: restore from the on-device mirror so a lost `[auth_info_*]`
                // section in .linphonerc does not turn into a background password dialog
                // (REGISTER 401 → incoming call 408 after FCM wake).
                val mirrored = SipCredentialMirror.load(context, username, domain)
                if (mirrored.isNullOrEmpty()) {
                    Log.w(
                        "$TAG Can't add scoped AuthInfo for [$username@$domain]: " +
                            "no existing cleartext password"
                    )
                    continue
                }
                val restored = Factory.instance().createAuthInfo(
                    username,
                    null,
                    mirrored,
                    null,
                    domain,
                    domain
                )
                core.addAuthInfo(restored)
                Log.w("$TAG Restored scoped AuthInfo from mirror for [$username@$domain] realm=[$domain]")
                continue
            }

            // A real cleartext password exists somewhere on core: keep the mirror in sync.
            SipCredentialMirror.store(context, username, domain, password)
            val scoped = Factory.instance().createAuthInfo(
                username,
                null,
                password,
                null,
                domain,
                domain
            )
            core.addAuthInfo(scoped)
            Log.i("$TAG Added scoped AuthInfo for [$username@$domain] realm=[$domain]")
        }
    }

    @WorkerThread
    private fun syncChatPrerequisitesForAllAccounts(core: Core) {
        for (account in core.accountList) {
            val clone = account.params.clone()
            var changed = false
            if (LimeServerDefaults.sanitizePersistedUrl(clone)) changed = true
            if (LimeServerDefaults.applyIfEmptyOrCatalogManaged(clone)) changed = true
            val domain = clone.identityAddress?.domain?.trim().orEmpty()
            val catalogEntry = DomainCatalogController.loadEntry(domain)
            if (catalogEntry != null && LimeServerDefaults.applyAccountCatalogDial(clone, catalogEntry)) {
                changed = true
            }
            if (ConferenceFactoryDefaults.applyIfEmpty(core, clone)) changed = true
            if (changed) {
                Log.i(
                    "$TAG Synced LIME/conference factory/Supported tags for " +
                        "[${clone.identityAddress?.asStringUriOnly()}]"
                )
                account.params = clone
                account.refreshRegister()
            }
        }
    }

    @WorkerThread
    private fun configurationMigration5To6() {
        val policy = core.videoActivationPolicy.clone()
        policy.automaticallyInitiate = false
        policy.automaticallyAccept = true
        policy.automaticallyAcceptDirection = MediaDirection.RecvOnly
        core.videoActivationPolicy = policy
        Log.i(
            "$TAG Updated video activation policy to disable auto initiate, enable auto accept with media direction RecvOnly"
        )

        core.isFecEnabled = true
        Log.i("$TAG Video FEC has been enabled")

        core.config.setBool("magic_search", "return_empty_friends", true)
        Log.i("$TAG Showing 'empty' friends enabled")

        if (LinphoneUtils.getDefaultAccount()?.params?.domain == corePreferences.defaultDomain) {
            corePreferences.contactsFilter = corePreferences.defaultDomain
            Log.i(
                "$TAG Setting default contacts list filter to [${corePreferences.contactsFilter}]"
            )
        }

        for (account in core.accountList) {
            val params = account.params
            val clone = params.clone()
            var changed = false
            if (params.identityAddress?.domain == corePreferences.defaultDomain && params.limeAlgo.isNullOrEmpty()) {
                clone.limeAlgo = LimeServerDefaults.DEFAULT_ALGO
                changed = true
            }
            if (LimeServerDefaults.sanitizePersistedUrl(clone)) {
                changed = true
            }
            if (LimeServerDefaults.applyIfEmptyOrCatalogManaged(clone)) {
                changed = true
            }
            if (ConferenceFactoryDefaults.applyIfEmpty(core, clone)) {
                changed = true
            }
            if (SupportedTagsDefaults.applyIfMissing(clone)) {
                changed = true
            }
            if (changed) {
                Log.i(
                    "$TAG Updating account [${params.identityAddress?.asStringUriOnly()}] params (LIME / conference factory / Supported)"
                )
                account.params = clone
                account.refreshRegister()
            }
        }

        Log.i("$TAG Making sure both RFC2833 & SIP INFO are enabled for DTMFs")
        core.useRfc2833ForDtmf = true
        core.useInfoForDtmf = true

        // Add that flag back, was disabled for a time during dev process
        Log.i("$TAG Enabling hiding empty chat rooms")
        core.config.setBool("misc", "hide_empty_chat_rooms", true)

        // Replace old URLs by new ones
        if (core.fileTransferServer == "https://www.linphone.org:444/lft.php" ||
            FileTransferEndpointResolver.isUpstreamLinphoneUrl(core.fileTransferServer)
        ) {
            core.fileTransferServer = ""
        }
        FileTransferServerDefaults.sanitizeUpstreamUrl(core)
        core.defaultAccount?.let { FileTransferServerDefaults.ensureRuntimeForAccount(core, it) }
        LogCollectionDefaults.sanitizeUpstreamUrl(core)
        core.defaultAccount?.let { LogCollectionDefaults.ensureRuntimeForAccount(core, it) }

        Log.i("$TAG IMDN threshold set to 1 (meaning only sender will receive delivery & read notifications)")
        core.imdnToEverybodyThreshold = 1

        Log.i("$TAG Removing previous grammar files (without .belr extension)")
        corePreferences.clearPreviousGrammars()
    }

    @WorkerThread
    fun isCrashlyticsAvailable(): Boolean {
        return crashlyticsAvailable
    }

    @WorkerThread
    fun updateLogcatEnabledSetting(enabled: Boolean) {
        logcatEnabled = enabled
    }

    @WorkerThread
    fun updateCrashlyticsEnabledSetting(enabled: Boolean) {
        crashlyticsEnabled = enabled
    }

    @UiThread
    fun enableProximitySensor(enable: Boolean) {
        if (enable && !corePreferences.useProximitySensor) {
            Log.w("$TAG App tried to enable proximity sensor but it's been disabled in settings, doing nothing")
            return
        }

        if (::proximityWakeLock.isInitialized) {
            if (enable && !proximityWakeLock.isHeld) {
                Log.i("$TAG Acquiring proximity sensor wake lock for 2 hours")
                proximityWakeLock.acquire(7200 * 1000L) // 2 hours
            } else if (!enable && proximityWakeLock.isHeld) {
                Log.i("$TAG Releasing proximity sensor wake lock")
                proximityWakeLock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
            }
        }
    }

    fun setBackCamera(): Boolean {
        val list = core.videoDevicesList
        for (camera in list) {
            if (camera.contains("Back")) {
                Log.i("$TAG Found back facing camera [$camera], using it")
                coreContext.core.videoDevice = camera
                return true
            }
        }
        Log.i("$TAG Back camera wasn't found in [${list.size}] detected video devices")
        return false
    }

    fun setFrontCamera(): Boolean {
        val list = core.videoDevicesList
        for (camera in list) {
            if (camera.contains("Front")) {
                Log.i("$TAG Found front facing camera [$camera], using it")
                coreContext.core.videoDevice = camera
                return true
            }
        }
        Log.i("$TAG Front camera wasn't found in [${list.size}] detected video devices")
        return false
    }
}
