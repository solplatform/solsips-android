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
package org.linphone.ui.main.settings.viewmodel

import androidx.annotation.UiThread
import androidx.annotation.WorkerThread
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.R
import org.linphone.core.AVPFMode
import org.linphone.core.Account
import org.linphone.core.Address
import org.linphone.core.AuthInfo
import org.linphone.core.Core
import org.linphone.core.Factory
import org.linphone.core.NatPolicy
import org.linphone.core.ConferenceFactoryDefaults
import org.linphone.core.LimeEndpointResolver
import org.linphone.core.LimeServerDefaults
import org.linphone.core.NatPolicyDefaults
import org.linphone.core.SipCredentialMirror
import org.linphone.core.SipRegistrarDefaults
import org.linphone.core.TransportType
import org.linphone.core.admin.AdminApiClient
import org.linphone.core.admin.AdminEndpointResolver
import org.linphone.core.dns.DomainCatalogController
import org.linphone.core.tools.Log
import org.linphone.ui.GenericViewModel
import org.linphone.utils.Event

class AccountSettingsViewModel
    @UiThread
    constructor() : GenericViewModel() {
    companion object {
        private const val TAG = "[Account Settings ViewModel]"
    }

    val expandAdvancedSettings = MutableLiveData<Boolean>()

    val expandNatPolicySettings = MutableLiveData<Boolean>()

    val isDomainInPushNotificationCompatibleList = MutableLiveData<Boolean>()

    val pushNotificationsAvailable = MutableLiveData<Boolean>()

    val pushNotificationsEnabled = MutableLiveData<Boolean>()

    val imEncryptionMandatoryAvailable = MediatorLiveData<Boolean>()

    val imEncryptionMandatory = MutableLiveData<Boolean>()

    val availableTransports = arrayListOf<String>()

    val sipProxyServer = MutableLiveData<String>()

    val outboundProxyServer = MutableLiveData<String>()

    val stunServer = MutableLiveData<String>()

    val iceEnabled = MutableLiveData<Boolean>()

    val turnEnabled = MutableLiveData<Boolean>()

    val turnUsername = MutableLiveData<String>()

    val turnPassword = MutableLiveData<String>()

    /** Exchange catalog accounts: STUN/ICE/TURN are app-managed; hide manual TURN creds. */
    val natPolicyManagedByCatalog = MutableLiveData(false)

    val showTurnPassword = MutableLiveData<Boolean>()

    val avpfEnabled = MutableLiveData<Boolean>()

    val expire = MutableLiveData<String>()

    val conferenceFactoryUri = MutableLiveData<String>()

    val audioVideoConferenceFactoryUri = MutableLiveData<String>()

    val ccmpServerUrl = MutableLiveData<String>()

    val limeServerUrl = MutableLiveData<String>()

    val bundleModeEnabled = MutableLiveData<Boolean>()

    val mwiUri = MutableLiveData<String>()
    val voicemailUri = MutableLiveData<String>()

    val applyPrefix = MutableLiveData<Boolean>()
    val replacePlusBy00 = MutableLiveData<Boolean>()

    val cpimInBasicChatRooms = MutableLiveData<Boolean>()

    val accountFoundEvent = MutableLiveData<Event<Boolean>>()

    val showDeveloperSettings = MutableLiveData<Boolean>()

    val limeAlgorithms = MutableLiveData<String>()

    private lateinit var account: Account
    private lateinit var natPolicy: NatPolicy
    private lateinit var natPolicyAuthInfo: AuthInfo

    init {
        expandAdvancedSettings.value = false
        expandNatPolicySettings.value = false
        showTurnPassword.value = false

        availableTransports.add(TransportType.Udp.name.uppercase(Locale.getDefault()))
        availableTransports.add(TransportType.Tcp.name.uppercase(Locale.getDefault()))
        availableTransports.add(TransportType.Tls.name.uppercase(Locale.getDefault()))

        imEncryptionMandatoryAvailable.addSource(limeServerUrl) {
            imEncryptionMandatoryAvailable.value = isImEncryptionMandatoryAvailable()
        }
        imEncryptionMandatoryAvailable.addSource(conferenceFactoryUri) {
            imEncryptionMandatoryAvailable.value = isImEncryptionMandatoryAvailable()
        }

        showDeveloperSettings.postValue(corePreferences.showDeveloperSettings)
    }

    @UiThread
    fun findAccountMatchingIdentity(identity: String) {
        coreContext.postOnCoreThread { core ->
            val found = core.accountList.find {
                it.params.identityAddress?.asStringUriOnly() == identity
            }
            if (found != null) {
                Log.i("$TAG Found matching account [$found]")
                account = found

                val params = account.params
                // Push is available for every domain (PushPolicy has no domain whitelist anymore).
                isDomainInPushNotificationCompatibleList.postValue(true)
                pushNotificationsAvailable.postValue(core.isPushNotificationAvailable)
                pushNotificationsEnabled.postValue(
                    core.isPushNotificationAvailable && params.pushNotificationAllowed
                )

                imEncryptionMandatory.postValue(params.instantMessagingEncryptionMandatory)

                // Show Proxy / Outbound as stored (do not hide catalog IP registrar).
                val identityDomain = params.identityAddress?.domain
                val serverAddr = params.serverAddress
                if (serverAddr != null && identityDomain != null && serverAddr.domain == identityDomain) {
                    sipProxyServer.postValue("")
                } else {
                    sipProxyServer.postValue(serverAddr?.asStringUriOnly().orEmpty())
                }
                if (params.routesAddresses.isNotEmpty()) {
                    val route = params.routesAddresses.first()
                    val registrar = params.serverAddress
                    // Same-domain chat copies registrar onto routes; keep Outbound empty in UI.
                    if (registrar != null && route.asStringUriOnly() == registrar.asStringUriOnly()) {
                        outboundProxyServer.postValue("")
                    } else {
                        outboundProxyServer.postValue(route.asStringUriOnly())
                    }
                } else {
                    outboundProxyServer.postValue("")
                }

                DomainCatalogController.init(coreContext.context)
                val natManaged = identityDomain?.let { DomainCatalogController.isAppManagedNatDomain(it) } == true
                natPolicyManagedByCatalog.postValue(natManaged)
                // Catalog domains: STUN/ICE/TURN come from the catalog. Foreign domains: nothing is
                // auto-filled and a persisted TURN (if any) is forced off — see the function below.
                DomainCatalogController.syncNatPolicyForAccount(core, account)

                natPolicy = account.params.natPolicy ?: core.createNatPolicy()
                stunServer.postValue(natPolicy.stunServer)
                iceEnabled.postValue(natPolicy.isIceEnabled)
                turnEnabled.postValue(natPolicy.isTurnEnabled)

                val turnStunUsername = natPolicy.stunServerUsername.orEmpty()
                turnUsername.postValue(turnStunUsername)
                if (turnStunUsername.isNotEmpty()) {
                    val authInfo = core.findAuthInfo(null, turnStunUsername, null)
                    if (authInfo == null) {
                        Log.w("$TAG TURN username not empty but unable to find matching auth info!")
                    } else {
                        natPolicyAuthInfo = authInfo
                        turnPassword.postValue(authInfo.password.orEmpty())
                    }
                }

                avpfEnabled.postValue(account.isAvpfEnabled)

                bundleModeEnabled.postValue(params.isRtpBundleEnabled)

                cpimInBasicChatRooms.postValue(params.isCpimInBasicChatRoomEnabled)

                mwiUri.postValue(params.mwiServerAddress?.asStringUriOnly().orEmpty())
                voicemailUri.postValue(params.voicemailAddress?.asStringUriOnly().orEmpty())

                applyPrefix.postValue(params.useInternationalPrefixForCallsAndChats)
                replacePlusBy00.postValue(params.isDialEscapePlusEnabled)

                expire.postValue(params.expires.toString())

                conferenceFactoryUri.postValue(ConferenceFactoryDefaults.storedUri(params).orEmpty())

                audioVideoConferenceFactoryUri.postValue(
                    params.audioVideoConferenceFactoryAddress?.asStringUriOnly()
                )

                ccmpServerUrl.postValue(params.ccmpServerUrl)

                limeServerUrl.postValue(LimeEndpointResolver.displayUrl(params.limeServerUrl))

                limeAlgorithms.postValue(params.limeAlgo)

                accountFoundEvent.postValue(Event(true))
            } else {
                Log.e("$TAG Failed to find account matching identity [$identity]")
                accountFoundEvent.postValue(Event(false))
            }
        }
    }

    @UiThread
    fun saveChanges() {
        coreContext.postOnCoreThread { core ->
            Log.i("$TAG Saving changes...")

            if (::account.isInitialized) {
                val newParams = account.params.clone()

                newParams.pushNotificationAllowed = core.isPushNotificationAvailable && pushNotificationsEnabled.value == true

                newParams.instantMessagingEncryptionMandatory = imEncryptionMandatory.value == true

                val server = sipProxyServer.value.orEmpty().trim()
                if (server.isNotEmpty()) {
                    Log.i("$TAG Proxy server set to [$server]")
                    val serverAddress = core.interpretUrl(server, false)
                    if (serverAddress != null) {
                        newParams.serverAddress = serverAddress
                    } else {
                        Log.e("$TAG Failed to parse proxy server!")
                    }
                } else {
                    val identity = newParams.identityAddress
                    val domain = identity?.domain
                    DomainCatalogController.init(coreContext.context)
                    val catalogEntry = domain?.let { DomainCatalogController.loadEntry(it) }
                    if (!domain.isNullOrEmpty() && catalogEntry != null) {
                        val previousTransport = account.params.serverAddress?.transport ?: TransportType.Tcp
                        DomainCatalogController.applyPrimaryToAccountParams(
                            core,
                            newParams,
                            catalogEntry,
                            previousTransport
                        )
                        Log.i("$TAG Proxy empty → catalog registrar for [$domain] transport=[$previousTransport]")
                    } else if (!domain.isNullOrEmpty()) {
                        val previousTransport = account.params.serverAddress?.transport
                            ?: TransportType.Tcp
                        val registrar = Factory.instance().createAddress("sip:$domain")
                        if (registrar != null) {
                            SipRegistrarDefaults.applyTransport(registrar, previousTransport)
                            newParams.serverAddress = registrar
                            Log.i(
                                "$TAG Proxy empty → registrar = identity domain [${registrar.asStringUriOnly()}]"
                            )
                        }
                    }
                }
                val outboundProxy = outboundProxyServer.value.orEmpty().trim()
                if (outboundProxy.isNotEmpty()) {
                    Log.i("$TAG Outbound proxy server set to [$outboundProxy]")
                    val outboundProxyAddress = core.interpretUrl(outboundProxy, false)
                    if (outboundProxyAddress != null) {
                        newParams.setRoutesAddresses(arrayOf(outboundProxyAddress))
                    } else {
                        Log.e("$TAG Failed to parse outbound proxy server!")
                    }
                } else {
                    val registrar = newParams.serverAddress
                    val previous = account.params.routesAddresses.firstOrNull()
                    if (previous != null && registrar != null &&
                        previous.asStringUriOnly() == registrar.asStringUriOnly()
                    ) {
                        newParams.setRoutesAddresses(arrayOf(previous))
                    } else {
                        newParams.setRoutesAddresses(arrayOf<Address>())
                    }
                }

                if (::natPolicy.isInitialized) {
                    val identityDomain = account.params.identityAddress?.domain
                    val catalogNat = identityDomain?.let { DomainCatalogController.catalogNatPolicy(it) }
                    if (!identityDomain.isNullOrEmpty() && catalogNat != null) {
                        Log.i("$TAG App-managed STUN/ICE/TURN for [$identityDomain]")
                        val managed = newParams.natPolicy ?: core.createNatPolicy()
                        NatPolicyDefaults.apply(core, managed, catalogNat.first, catalogNat.second)
                        newParams.natPolicy = managed
                    } else {
                        Log.i("$TAG Also applying changes to NAT policy")
                        natPolicy.stunServer = stunServer.value.orEmpty().trim()
                        natPolicy.isStunEnabled = stunServer.value.orEmpty().isNotEmpty()
                        natPolicy.isIceEnabled = iceEnabled.value == true
                        // TURN is never enabled manually: catalog domains take it from the catalog,
                        // foreign domains must stay TURN-less (no relay guaranteed on :3478) —
                        // see DomainCatalogController.syncNatPolicyForAccount().
                        natPolicy.isTurnEnabled = false
                        val stunTurnUsername = turnUsername.value.orEmpty().trim()
                        natPolicy.stunServerUsername = stunTurnUsername
                        newParams.natPolicy = natPolicy

                        if (::natPolicyAuthInfo.isInitialized) {
                            if (stunTurnUsername.isEmpty()) {
                                Log.i(
                                    "$TAG NAT policy TURN username is now empty, removing existing auth info"
                                )
                                core.removeAuthInfo(natPolicyAuthInfo)
                            } else {
                                Log.i("$TAG Found NAT policy auth info, updating it")
                                natPolicyAuthInfo.username = stunTurnUsername
                                natPolicyAuthInfo.password = turnPassword.value.orEmpty()
                            }
                        } else if (stunTurnUsername.isNotEmpty()) {
                            Log.i("$TAG No NAT policy auth info found, creating it with")
                            val authInfo = Factory.instance().createAuthInfo(
                                stunTurnUsername,
                                null,
                                turnPassword.value.orEmpty(),
                                null,
                                null,
                                null
                            )
                            core.addAuthInfo(authInfo)
                        }
                    }
                }

                newParams.avpfMode = if (avpfEnabled.value == true) AVPFMode.Enabled else AVPFMode.Disabled

                newParams.isRtpBundleEnabled = bundleModeEnabled.value == true

                newParams.isCpimInBasicChatRoomEnabled = cpimInBasicChatRooms.value == true

                val mwi = mwiUri.value.orEmpty().trim()
                if (mwi.isNotEmpty()) {
                    val mwiAddress = core.interpretUrl(mwi, false)
                    newParams.mwiServerAddress = mwiAddress
                } else {
                    newParams.mwiServerAddress = null
                }

                val voicemail = voicemailUri.value.orEmpty().trim()
                if (voicemail.isNotEmpty()) {
                    val voicemailAddress = core.interpretUrl(voicemail, false)
                    newParams.voicemailAddress = voicemailAddress
                } else {
                    newParams.voicemailAddress = null
                }

                val expire = expire.value.orEmpty()
                val expireInt = if (expire.isEmpty()) {
                    31536000
                } else {
                    try {
                        expire.toInt()
                    } catch (_: NumberFormatException) {
                        31536000
                    }
                }
                newParams.expires = expireInt

                val resolvedConferenceUri = ConferenceFactoryDefaults.resolve(
                    conferenceFactoryUri.value,
                    account.params.identityAddress?.domain
                ).orEmpty()
                if (resolvedConferenceUri.isNotEmpty()) {
                    val conferenceFactoryAddress = core.interpretUrl(resolvedConferenceUri, false)
                    newParams.conferenceFactoryAddress = conferenceFactoryAddress
                } else {
                    newParams.conferenceFactoryAddress = null
                }

                val audioVideoConferenceUri = audioVideoConferenceFactoryUri.value.orEmpty()
                if (audioVideoConferenceUri.isNotEmpty()) {
                    val audioVideoConferenceFactoryAddress = core.interpretUrl(
                        audioVideoConferenceUri,
                        false
                    )
                    newParams.audioVideoConferenceFactoryAddress =
                        audioVideoConferenceFactoryAddress
                } else {
                    newParams.audioVideoConferenceFactoryAddress = null
                }

                newParams.ccmpServerUrl = ccmpServerUrl.value.orEmpty().trim()
                newParams.limeServerUrl = limeServerUrl.value.orEmpty().trim()
                newParams.limeAlgo = limeAlgorithms.value.orEmpty().trim()
                val limeDomain = newParams.identityAddress?.domain.orEmpty()
                DomainCatalogController.loadEntry(limeDomain)?.let { entry ->
                    val typed = newParams.limeServerUrl.orEmpty()
                    if (typed.isEmpty() || LimeEndpointResolver.isReachableUrl(typed, entry)) {
                        LimeServerDefaults.applyAccountCatalogDial(newParams, entry)
                        LimeServerDefaults.syncCoreRuntimeUrl(core, entry)
                    }
                }

                newParams.useInternationalPrefixForCallsAndChats = applyPrefix.value == true
                newParams.isDialEscapePlusEnabled = replacePlusBy00.value == true

                account.params = newParams
                Log.i("$TAG Changes have been saved")
            }
        }
    }

    @UiThread
    fun isImEncryptionMandatoryAvailable(): Boolean {
        if (limeServerUrl.value.orEmpty().trim().isEmpty()) return false
        val domain = if (::account.isInitialized) account.params.identityAddress?.domain else null
        return ConferenceFactoryDefaults.resolve(conferenceFactoryUri.value, domain) != null
    }

    @UiThread
    fun toggleNatPolicySettingsExpand() {
        expandNatPolicySettings.value = expandNatPolicySettings.value == false
    }

    @UiThread
    fun toggleAdvancedSettingsExpand() {
        expandAdvancedSettings.value = expandAdvancedSettings.value == false
    }

    @UiThread
    fun updateAccountPassword(newPassword: String) = changePasswordOnServer(null, newPassword)

    /**
     * «Сменить пароль»: текущий пароль вводит пользователь — это нужно, когда на устройстве
     * он устарел (пароль меняли из раздела «Админ» или с другого устройства).
     */
    @UiThread
    fun changeAccountPassword(currentPassword: String, newPassword: String) =
        changePasswordOnServer(currentPassword, newPassword)

    /**
     * Смена пароля: сначала сервер (SIP-БД, её же правит раздел «Админ»), и только после его ответа
     * локальные креды — иначе устройство разойдётся с сервером и аккаунт перестанет регистрироваться.
     * [currentPasswordOverride] пусто → берём пароль, сохранённый на устройстве.
     */
    @UiThread
    private fun changePasswordOnServer(currentPasswordOverride: String?, newPassword: String) {
        coreContext.postOnCoreThread { core ->
            if (!::account.isInitialized) return@postOnCoreThread
            val identity = account.params.identityAddress
            val login = identity?.username?.trim().orEmpty()
            val domain = identity?.domain?.trim().orEmpty()
            val storedAuthInfo = account.findAuthInfo() ?: core.findAuthInfo(null, login, domain)
            val currentPassword = currentPasswordOverride?.takeIf { it.isNotEmpty() }
                ?: storedAuthInfo?.password.orEmpty()
            if (login.isEmpty() || domain.isEmpty()) {
                Log.w("$TAG Account [$identity] has no login/domain — password not changed")
                return@postOnCoreThread
            }
            if (currentPassword.isEmpty()) {
                // Креды на устройстве потеряны (см. SipCredentialMirror), поэтому текущий пароль
                // знает только пользователь — для этого и есть диалог «Сменить пароль».
                Log.w("$TAG No current password for [$identity] — use the change-password dialog")
                coreContext.postOnMainThread {
                    showRedToast(
                        R.string.account_settings_password_need_current_toast,
                        R.drawable.warning_circle
                    )
                }
                return@postOnCoreThread
            }

            // Пароль нашего аккаунта живёт в SIP-БД (её же правит раздел «Админ»), поэтому сначала
            // спрашиваем сервер: иначе устройство разойдётся с сервером и аккаунт перестанет
            // регистрироваться («Не удалось подключиться к аккаунту»).
            val entry = DomainCatalogController.loadEntry(domain)
            val endpoint = AdminEndpointResolver.forAccount(domain, entry)
            viewModelScope.launch {
                val result = withContext(Dispatchers.IO) {
                    AdminApiClient.changeOwnPassword(endpoint, domain, login, currentPassword, newPassword)
                }
                when (result) {
                    is AdminApiClient.Result.Ok -> {
                        Log.i("$TAG Server accepted the new password for [$login@$domain]")
                        coreContext.postOnCoreThread { core ->
                            // AuthInfo у нас может «теряться» (для этого есть SipCredentialMirror):
                            // если его нет — applyPasswordOnDevice создаст новый с этим паролем.
                            val fresh = account.findAuthInfo() ?: core.findAuthInfo(null, login, domain)
                            applyPasswordOnDevice(core, fresh, login, domain, newPassword)
                            Log.i("$TAG New password applied on the device for [$login@$domain]")
                        }
                        showGreenToast(R.string.account_settings_password_changed_toast, R.drawable.check)
                    }
                    is AdminApiClient.Result.Err -> {
                        // Сервер ответил — значит это наш аккаунт, и локально менять пароль нельзя.
                        val ours = entry != null || result.httpCode > 0
                        if (ours) {
                            Log.e(
                                "$TAG Server refused the new password for [$login@$domain]:" +
                                    " ${result.message} (http ${result.httpCode})"
                            )
                            showFormattedRedToast(passwordChangeErrorText(result), R.drawable.warning_circle)
                        } else {
                            // Чужой SIP-провайдер: сервер админки для него не отвечает, поэтому, как
                            // в upstream, меняем пароль только на устройстве — и говорим об этом прямо.
                            Log.w("$TAG Admin API is unreachable for [$domain] — updating password on this device only")
                            coreContext.postOnCoreThread { core ->
                                applyPasswordOnDevice(core, storedAuthInfo, login, domain, newPassword)
                            }
                            showRedToast(
                                R.string.account_settings_password_local_only_toast,
                                R.drawable.warning_circle
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Применяет новый пароль к кредам аккаунта на устройстве.
     *
     * AuthInfo у нас умеет «теряться» (см. SipCredentialMirror): если его нет, создаём новый с этим
     * паролем — иначе ядро получает 401 challenge и не может на него ответить («не удалось подключиться
     * к аккаунту»).
     */
    @WorkerThread
    private fun applyPasswordOnDevice(
        core: Core,
        authInfo: AuthInfo?,
        login: String,
        domain: String,
        newPassword: String
    ) {
        val target = authInfo
            ?: Factory.instance().createAuthInfo(login, null, newPassword, null, null, domain)
        if (target == null) {
            Log.e("$TAG Can't create AuthInfo for [$login@$domain], password not applied on the device")
            return
        }
        if (authInfo == null) {
            Log.w("$TAG AuthInfo for [$login@$domain] was missing — created a new one with the new password")
        }
        target.password = newPassword
        core.addAuthInfo(target)
        // Keep the on-device mirror in sync with the new password.
        if (login.isNotEmpty() && domain.isNotEmpty()) {
            SipCredentialMirror.store(coreContext.context, login, domain, newPassword)
        }
        core.refreshRegisters()
    }

    private fun passwordChangeErrorText(result: AdminApiClient.Result.Err): String = when (result.httpCode) {
        401 -> ctx().getString(R.string.account_settings_password_invalid_current_toast)
        403 -> ctx().getString(R.string.account_settings_password_disabled_toast)
        429 -> ctx().getString(R.string.account_settings_password_too_many_toast)
        else -> ctx().getString(R.string.account_settings_password_rejected_toast, result.message)
    }

    private fun ctx() = coreContext.context

    @UiThread
    fun toggleShowTurnPassword() {
        showTurnPassword.value = showTurnPassword.value == false
    }
}
