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
package org.linphone.ui.assistant.viewmodel

import androidx.annotation.UiThread
import androidx.annotation.WorkerThread
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import java.util.Locale
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.R
import org.linphone.core.Account
import org.linphone.core.AuthInfo
import org.linphone.core.ConferenceFactoryDefaults
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.LimeServerDefaults
import org.linphone.core.Reason
import org.linphone.core.RegistrationState
import org.linphone.core.NatPolicyDefaults
import org.linphone.core.SipCredentialMirror
import org.linphone.core.SipRegistrarDefaults
import org.linphone.core.PushPolicy
import org.linphone.core.TransportType
import org.linphone.core.dns.DomainCatalogClient
import org.linphone.core.dns.DomainCatalogController
import org.linphone.core.dns.DomainCatalogLoginDecision
import org.linphone.core.tools.Log
import org.linphone.ui.GenericViewModel
import org.linphone.utils.AppUtils
import org.linphone.utils.Event

class ThirdPartySipAccountLoginViewModel
    @UiThread
    constructor() : GenericViewModel() {
    companion object {
        private const val TAG = "[Third Party SIP Account Login ViewModel]"
    }

    val username = MutableLiveData<String>()

    val authId = MutableLiveData<String>()

    val password = MutableLiveData<String>()

    val domain = MutableLiveData<String>()

    val displayName = MutableLiveData<String>()

    val transport = MutableLiveData<String>()

    val internationalPrefix = MutableLiveData<String>()

    val internationalPrefixIsoCountryCode = MutableLiveData<String>()

    val showPassword = MutableLiveData<Boolean>()

    val expandAdvancedSettings = MutableLiveData<Boolean>()

    val proxy = MutableLiveData<String>()

    val outboundProxy = MutableLiveData<String>()

    val loginEnabled = MediatorLiveData<Boolean>()

    val registrationInProgress = MutableLiveData<Boolean>()

    val accountLoggedInEvent: MutableLiveData<Event<Boolean>> by lazy {
        MutableLiveData()
    }

    val accountLoginErrorEvent: MutableLiveData<Event<String>> by lazy {
        MutableLiveData()
    }

    val availableTransports = arrayListOf<String>()

    private lateinit var newlyCreatedAuthInfo: AuthInfo
    private lateinit var newlyCreatedAccount: Account

    private val coreListener = object : CoreListenerStub() {
        @WorkerThread
        override fun onAccountRegistrationStateChanged(
            core: Core,
            account: Account,
            state: RegistrationState?,
            message: String
        ) {
            if (account == newlyCreatedAccount) {
                Log.i("$TAG Newly created account registration state is [$state] ($message)")

                if (state == RegistrationState.Ok) {
                    registrationInProgress.postValue(false)
                    core.removeListener(this)

                    // Set new account as default
                    core.defaultAccount = newlyCreatedAccount
                    accountLoggedInEvent.postValue(Event(true))
                } else if (state == RegistrationState.Failed) {
                    registrationInProgress.postValue(false)
                    core.removeListener(this)

                    val error = when (account.error) {
                        Reason.Forbidden -> {
                            AppUtils.getString(R.string.assistant_account_login_forbidden_error)
                        }
                        else -> {
                            AppUtils.getFormattedString(
                                R.string.assistant_account_login_error,
                                account.error.toString()
                            )
                        }
                    }
                    accountLoginErrorEvent.postValue(Event(error))

                    Log.e("$TAG Account failed to REGISTER [$message], removing it")
                    newlyCreatedAccount.params.identityAddress?.let { identity ->
                        val u = identity.username?.trim().orEmpty()
                        val d = identity.domain?.trim().orEmpty()
                        if (u.isNotEmpty() && d.isNotEmpty()) {
                            SipCredentialMirror.remove(coreContext.context, u, d)
                        }
                    }
                    core.removeAuthInfo(newlyCreatedAuthInfo)
                    core.removeAccount(newlyCreatedAccount)
                }
            }
        }
    }

    init {
        showPassword.value = false
        expandAdvancedSettings.value = false
        registrationInProgress.value = false

        loginEnabled.addSource(username) {
            loginEnabled.value = isLoginButtonEnabled()
        }
        loginEnabled.addSource(domain) {
            loginEnabled.value = isLoginButtonEnabled()
        }

        // TODO: handle formatting errors ?

        availableTransports.add(TransportType.Udp.name.uppercase(Locale.getDefault()))
        availableTransports.add(TransportType.Tcp.name.uppercase(Locale.getDefault()))
        availableTransports.add(TransportType.Tls.name.uppercase(Locale.getDefault()))

        coreContext.postOnCoreThread {
            domain.postValue(corePreferences.thirdPartySipAccountDefaultDomain)

            // Default transport for this first-run account form. The config default is TLS
            // (linphonerc_default → ui/assistant_third_party_sip_account_transport=tls).
            // Store it directly so an untouched dropdown can never fall back to UDP/TCP,
            // and expose it for the spinner to preselect TLS deterministically.
            val defaultTransport = corePreferences.thirdPartySipAccountDefaultTransport.uppercase(
                Locale.getDefault()
            )
            val index = if (defaultTransport.isNotEmpty()) {
                availableTransports.indexOf(defaultTransport)
            } else {
                availableTransports.size - 1
            }
            val safeIndex = if (index < 0) availableTransports.size - 1 else index
            transport.postValue(availableTransports[safeIndex])
        }
    }

    @UiThread
    fun login() {
        coreContext.postOnCoreThread { core ->
            core.loadConfigFromXml(corePreferences.thirdPartyDefaultValuesPath)

            // Remove sip: in front of domain, just in case...
            val domainValue = domain.value.orEmpty().trim()
            val domainWithoutSip = if (domainValue.startsWith("sip:")) {
                domainValue.substring("sip:".length)
            } else {
                domainValue
            }
            val domainAddress = Factory.instance().createAddress("sip:$domainWithoutSip")
            val port = domainAddress?.port ?: -1
            if (port != -1) {
                Log.w("$TAG It seems a port [$port] was set in the domain [$domainValue], removing it from SIP identity but setting it to proxy server URI")
            }
            val domain = domainAddress?.domain ?: domainWithoutSip

            // Allow to enter SIP identity instead of simply username
            // in case identity domain doesn't match proxy domain
            var user = username.value.orEmpty().trim()
            if (user.startsWith("sip:")) {
                user = user.substring("sip:".length)
            } else if (user.startsWith("sips:")) {
                user = user.substring("sips:".length)
            }
            if (user.contains("@")) {
                user = user.split("@")[0]
            }

            val userId = authId.value.orEmpty().trim()

            Log.i("$TAG Parsed username is [$user], user ID [$userId] and domain [$domain]")
            val identity = "sip:$user@$domain"
            val identityAddress = Factory.instance().createAddress(identity)
            if (identityAddress == null) {
                Log.e("$TAG Can't parse [$identity] as Address!")
                showRedToast(R.string.assistant_login_cant_parse_address_toast, R.drawable.warning_circle)
                return@postOnCoreThread
            }
            Log.i("$TAG Computed SIP identity is [${identityAddress.asStringUriOnly()}]")

            val accounts = core.accountList
            val found = accounts.find {
                it.params.identityAddress?.weakEqual(identityAddress) == true
            }
            if (found != null) {
                Log.w("$TAG An account with the same identity address [${found.params.identityAddress?.asStringUriOnly()}] already exists, do not add it again!")
                showRedToast(R.string.assistant_account_login_already_connected_error, R.drawable.warning_circle)
                return@postOnCoreThread
            }

            // Catalog: resolve ecosystem domains before createAccount (identity stays typed name).
            DomainCatalogController.init(coreContext.context)
            val catalogDecision = DomainCatalogClient.decideForLogin(domain)
            when (catalogDecision) {
                is DomainCatalogLoginDecision.OursInactive -> {
                    Log.w("$TAG Domain [$domain] is ours but inactive — refuse login")
                    showRedToast(
                        R.string.assistant_domain_catalog_inactive_error,
                        R.drawable.warning_circle
                    )
                    return@postOnCoreThread
                }
                is DomainCatalogLoginDecision.CatalogUnreachable -> {
                    // Catalog unreachable — allow registration.
                    // If cached entry exists, use it for auto-config.
                    // If no cache — register as regular SIP domain (no catalog auto-config).
                    val cachedEntry = DomainCatalogController.loadEntry(domain)
                    if (cachedEntry != null) {
                        Log.w("$TAG Catalog unreachable for [$domain] — using cached entry from [${cachedEntry.resolvedAtEpochMs}]")
                    } else {
                        Log.i("$TAG Catalog unreachable for [$domain] — no cached entry, registering without catalog config")
                    }
                }
                is DomainCatalogLoginDecision.Failed -> {
                    Log.e("$TAG Domain catalog failed for [$domain]: ${catalogDecision.message}")
                    showRedToast(
                        R.string.assistant_domain_catalog_unreachable_error,
                        R.drawable.warning_circle
                    )
                    return@postOnCoreThread
                }
                else -> {}
            }

            // Digest realm must match Flexisip challenge (From-domain when realm= is empty).
            val authDomain = domainAddress?.domain ?: domainValue
            newlyCreatedAuthInfo = Factory.instance().createAuthInfo(
                user,
                userId,
                password.value.orEmpty().trim(),
                null,
                authDomain,
                authDomain
            )
            core.addAuthInfo(newlyCreatedAuthInfo)

            // Keep the on-device mirror in sync from the very first login so a later
            // .linphonerc rewrite can never force the user to retype the password.
            val mirrorDomain = identityAddress.domain?.trim().orEmpty().ifEmpty { domain }
            SipCredentialMirror.store(coreContext.context, user, mirrorDomain, password.value.orEmpty().trim())

            val accountParams = core.createAccountParams()

            if (displayName.value.orEmpty().isNotEmpty()) {
                identityAddress.displayName = displayName.value.orEmpty().trim()
            }
            accountParams.identityAddress = identityAddress

            val transportType = when (transport.value.orEmpty().trim()) {
                TransportType.Tcp.name.uppercase(Locale.getDefault()) -> TransportType.Tcp
                TransportType.Tls.name.uppercase(Locale.getDefault()) -> TransportType.Tls
                else -> TransportType.Udp
            }

            val proxyServerValue = proxy.value.orEmpty().trim()
            // OursActive: fresh entry from catalog. CatalogUnreachable: already checked cache above.
            val catalogEntry = (catalogDecision as? DomainCatalogLoginDecision.OursActive)?.entry
                ?: (catalogDecision as? DomainCatalogLoginDecision.CatalogUnreachable)?.let {
                    DomainCatalogController.loadEntry(domain)
                }
            if (catalogEntry != null && proxyServerValue.isEmpty()) {
                DomainCatalogController.saveEntry(catalogEntry)
                DomainCatalogController.applyPrimaryToAccountParams(
                    core,
                    accountParams,
                    catalogEntry,
                    transportType
                )
            } else {
                val proxyServerAddress = if (proxyServerValue.isNotEmpty()) {
                    val server = if (proxyServerValue.startsWith("sip:")) {
                        proxyServerValue
                    } else {
                        "sip:$proxyServerValue"
                    }
                    Factory.instance().createAddress(server)
                } else {
                    domainAddress ?: Factory.instance().createAddress("sip:$domainWithoutSip")
                }
                proxyServerAddress?.let { addr ->
                    SipRegistrarDefaults.applyTransport(addr, transportType)
                }
                Log.i("$TAG Created proxy server SIP address [${proxyServerAddress?.asStringUriOnly()}]")
                accountParams.serverAddress = proxyServerAddress

                if (catalogEntry != null) {
                    DomainCatalogController.saveEntry(catalogEntry)
                    val stunHost = DomainCatalogController.catalogStunHost(catalogEntry)
                    val natPolicy = accountParams.natPolicy ?: core.createNatPolicy()
                    NatPolicyDefaults.apply(core, natPolicy, stunHost, catalogEntry.turnEnabled)
                    accountParams.natPolicy = natPolicy
                    Log.i("$TAG NAT policy: STUN/TURN host=[$stunHost] TURN=${catalogEntry.turnEnabled} (catalog domain)")
                } else {
                    // Foreign/third-party SIP domain: do NOT auto-fill STUN/ICE/TURN (no Coturn
                    // guarantee on :3478, no-auth TURN would break calls). Leave NAT policy unset;
                    // the user can still configure it manually in account settings.
                    Log.i("$TAG No catalog entry for domain=[$domain]; NAT policy left unset (manual third-party SIP)")
                    // LIME: real domains are never in our catalog, so fill the conventional
                    // per-domain endpoint when it is empty (never overwrites an existing value).
                    if (LimeServerDefaults.ensurePublicDomainDefault(accountParams)) {
                        Log.i("$TAG LIME default applied for third-party domain=[$domain]")
                    }
                }
            }

            val outboundProxyValue = outboundProxy.value.orEmpty().trim()
            val outboundProxyAddress = if (outboundProxyValue.isNotEmpty()) {
                val server = if (outboundProxyValue.startsWith("sip:")) {
                    outboundProxyValue
                } else {
                    "sip:$outboundProxyValue"
                }
                Factory.instance().createAddress(server)
            } else {
                null
            }
            if (outboundProxyAddress != null) {
                outboundProxyAddress.transport = transportType
                Log.i("$TAG Created outbound proxy server SIP address [${outboundProxyAddress.asStringUriOnly()}]")
                accountParams.setRoutesAddresses(arrayOf(outboundProxyAddress))
            }

            val prefix = internationalPrefix.value.orEmpty().trim()
            val isoCountryCode = internationalPrefixIsoCountryCode.value.orEmpty()
            if (prefix.isNotEmpty()) {
                val prefixDigits = if (prefix.startsWith("+")) {
                    prefix.substring(1)
                } else {
                    prefix
                }
                if (prefixDigits.isNotEmpty()) {
                    Log.i(
                        "$TAG Setting international prefix [$prefixDigits]($isoCountryCode) in account params"
                    )
                    accountParams.internationalPrefix = prefixDigits
                    accountParams.internationalPrefixIsoCountryCode = isoCountryCode
                }
            }

            val identityDomain = identityAddress.domain
            val onBackupRegistrar = catalogEntry != null &&
                catalogDecision is DomainCatalogLoginDecision.OursActive &&
                !DomainCatalogController.primaryReachable(catalogEntry)
            PushPolicy.applyToNewAccount(
                core,
                accountParams,
                identityDomain,
                onBackupRegistrar,
                corePreferences
            )

            ConferenceFactoryDefaults.applyIfEmpty(core, accountParams)

            newlyCreatedAccount = core.createAccount(accountParams)

            registrationInProgress.postValue(true)
            core.addListener(coreListener)
            core.addAccount(newlyCreatedAccount)
        }
    }

    @UiThread
    fun toggleShowPassword() {
        showPassword.value = showPassword.value == false
    }

    @UiThread
    private fun isLoginButtonEnabled(): Boolean {
        // Password isn't mandatory as authentication could be Bearer
        return username.value.orEmpty().isNotEmpty() && domain.value.orEmpty().isNotEmpty()
    }

    @UiThread
    fun toggleAdvancedSettingsExpand() {
        expandAdvancedSettings.value = expandAdvancedSettings.value == false
    }
}
