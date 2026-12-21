package org.linphone.core

import org.linphone.BuildConfig
import org.linphone.core.dns.DomainCatalogController
import org.linphone.core.tools.Log

/**
 * FCM push policy for XMobile accounts.
 *
 * Push is enabled for **every SIP domain** this app registers an account to — catalog
 * (`ours:true`) nodes and ordinary/third-party Flexisip servers alike. The REGISTER
 * push parameters follow RFC 8599 (`pn-provider`/`pn-prid`/… in Contact), and a server
 * without a push gateway simply ignores them, so no domain whitelist is needed.
 *
 * Push stays off when:
 * - [BuildConfig.FCM_AVAILABLE] is false (no google-services.json in the build), or
 * - the Core reports push unavailable, or
 * - the account REGISTERs to the emergency backup registrar (push bindings live on primary).
 *
 * `app/push_notification_domains` is kept as a legacy list (old clients, debugging only)
 * and is **not** a gate anymore — see [seedCompatibleDomains].
 */
object PushPolicy {
    private const val TAG = "[Push Policy]"

    fun seedCompatibleDomains(core: Core?, preferences: CorePreferences) {
        val fromCatalog = DomainCatalogController.cachedDomains().map { it.lowercase() }
        val fromAccounts = core?.accountList.orEmpty().mapNotNull { account ->
            val domain = account.params.identityAddress?.domain?.trim()?.lowercase().orEmpty()
            domain.takeIf { it.isNotEmpty() && DomainCatalogController.isCatalogManagedIdentity(it) }
        }
        val branded = compatibleDomainsFromBuild()
        val current = preferences.pushNotificationCompatibleDomains.map { it.lowercase() }
        val merged = (current + fromCatalog + fromAccounts + branded).distinct()
        if (merged.toSet() != current.toSet()) {
            preferences.pushNotificationCompatibleDomains = merged.toTypedArray()
            Log.i("$TAG Seeded legacy push domain list: ${merged.joinToString()}")
        }
    }

    fun compatibleDomainsFromBuild(): List<String> =
        BuildConfig.PUSH_COMPATIBLE_DOMAINS
            .split(',')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

    /**
     * Push is allowed when FCM is in the build, the Core reports push available and the account
     * does not REGISTER to the emergency backup registrar (push bindings live on primary).
     */
    fun shouldAllowPush(core: Core, onBackupRegistrar: Boolean): Boolean {
        if (!BuildConfig.FCM_AVAILABLE) return false
        if (onBackupRegistrar) return false
        if (!core.isPushNotificationAvailable) return false
        return true
    }

    /**
     * Apply push allowed flag on new account params before [core.createAccount].
     */
    fun applyToNewAccount(
        core: Core,
        params: AccountParams,
        domain: String?,
        onBackupRegistrar: Boolean,
        preferences: CorePreferences
    ) {
        seedCompatibleDomains(core, preferences)
        val allow = shouldAllowPush(core, onBackupRegistrar)
        params.pushNotificationAllowed = allow
        Log.i(
            "$TAG new account push allowed=$allow domain=[$domain] backup=$onBackupRegistrar fcm=${BuildConfig.FCM_AVAILABLE}"
        )
    }

    /**
     * Sync push flag for an existing account (after registrar hop change or policy re-run).
     * Refreshes REGISTER when push is turned on so pn-* params reach Flexisip.
     */
    fun syncExistingAccount(
        core: Core,
        account: Account,
        onBackupRegistrar: Boolean,
        preferences: CorePreferences
    ) {
        seedCompatibleDomains(core, preferences)
        val want = shouldAllowPush(core, onBackupRegistrar)
        val params = account.params
        if (params.pushNotificationAllowed == want) return
        val clone = params.clone()
        clone.pushNotificationAllowed = want
        account.params = clone
        if (want) {
            account.refreshRegister()
        }
        Log.i(
            "$TAG updated [${params.identityAddress?.asStringUriOnly()}] push allowed=$want backup=$onBackupRegistrar"
        )
    }

    /**
     * Re-apply the push flag on every account. Push is on for all domains except the emergency
     * backup registrar (catalog accounts whose entry is currently on backup hop).
     */
    fun syncAllAccounts(core: Core, preferences: CorePreferences) {
        seedCompatibleDomains(core, preferences)
        for (account in core.accountList) {
            val domain = account.params.identityAddress?.domain ?: continue
            val entry = DomainCatalogController.loadEntry(domain)
            val onBackup = entry != null &&
                DomainCatalogController.isAccountOnBackupRegistrar(account, entry)
            syncExistingAccount(core, account, onBackup, preferences)
        }
    }
}
