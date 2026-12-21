/*
 * LIME X3DH keys server URL when Advanced field is empty (from domain catalog resolve).
 */
package org.linphone.core

import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.core.dns.DomainCatalogController
import org.linphone.core.dns.DomainCatalogEntry
import org.linphone.core.tools.Log

object LimeServerDefaults {
    private const val TAG = "[Lime Server Defaults]"
    private const val X3DH_DB = "x3dh.c25519.sqlite3"
    const val DEFAULT_ALGO = "c25519"

    fun resolve(url: String?, catalogUrl: String?): String? {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isNotEmpty()) return trimmed
        return catalogUrl?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun resolve(params: AccountParams): String? {
        val domain = params.identityAddress?.domain.orEmpty()
        val catalogUrl = DomainCatalogController.loadEntry(domain)?.limeServerUrl
        return resolve(params.limeServerUrl, catalogUrl)
    }

    fun applyIfEmpty(params: AccountParams): Boolean {
        if (!params.limeServerUrl.isNullOrBlank()) return false
        val domain = params.identityAddress?.domain?.trim().orEmpty()
        val entry = DomainCatalogController.loadEntry(domain) ?: return false
        return applyAccountCatalogDial(params, entry)
    }

    fun applyIfEmptyOrCatalogManaged(params: AccountParams): Boolean {
        val domain = params.identityAddress?.domain?.trim().orEmpty()
        val entry = DomainCatalogController.loadEntry(domain) ?: return applyIfEmpty(params)
        val current = params.limeServerUrl?.trim().orEmpty()
        if (current.isNotEmpty() && !LimeEndpointResolver.isCatalogManagedUrl(current, entry)) {
            return false
        }
        return applyAccountCatalogDial(params, entry)
    }

    /** Fix broken host `;maddr=` only — keep SDK path suffix on `.php;maddr=ip`. */
    fun sanitizePersistedUrl(params: AccountParams): Boolean {
        val current = params.limeServerUrl?.trim().orEmpty()
        if (current.isEmpty()) return false
        val sanitized = LimeEndpointResolver.sanitizeBrokenHostMaddr(current)
        if (sanitized == current) return false
        params.limeServerUrl = sanitized
        return true
    }

    /**
     * Account params only (safe in multi-account loops). Does not touch [Core.limeX3DhServerUrl].
     */
    fun applyAccountCatalogDial(params: AccountParams, entry: DomainCatalogEntry): Boolean {
        var changed = sanitizePersistedUrl(params)
        val reachable = LimeEndpointResolver.buildReachableUrl(entry) ?: return changed
        val current = params.limeServerUrl?.trim().orEmpty()
        if (current.isEmpty()) {
            params.limeServerUrl = reachable
            if (params.limeAlgo.isNullOrBlank()) {
                params.limeAlgo = DEFAULT_ALGO
            }
            return true
        }
        if (LimeEndpointResolver.isReachableUrl(current, entry)) {
            if (params.limeAlgo.isNullOrBlank()) {
                params.limeAlgo = DEFAULT_ALGO
                return true
            }
            return changed
        }
        if (!LimeEndpointResolver.isCatalogManagedUrl(current, entry)) {
            return changed
        }
        params.limeServerUrl = reachable
        if (params.limeAlgo.isNullOrBlank()) {
            params.limeAlgo = DEFAULT_ALGO
        }
        return true
    }

    /**
     * Before FlexisipChat / LIME: align account params and the single Core LIME URL for this identity.
     * Core URL is global in the SDK — must be set per active account, not in a batch over all accounts.
     */
    fun ensureRuntimeForAccount(core: Core, account: Account): Boolean {
        val domain = account.params.identityAddress?.domain?.trim().orEmpty()
        val entry = DomainCatalogController.loadEntry(domain) ?: return false
        val beforeAccount = account.params.limeServerUrl?.trim().orEmpty()
        val clone = account.params.clone()
        val paramsChanged = applyAccountCatalogDial(clone, entry)
        val limeMigrated =
            paramsChanged && !LimeEndpointResolver.sameLogicalUrl(beforeAccount, clone.limeServerUrl)
        if (paramsChanged) {
            account.params = clone
            if (limeMigrated) {
                invalidateX3DhStore()
                Log.i(
                    "$TAG account LIME URL migrated → [${clone.limeServerUrl}] (was [$beforeAccount]) " +
                        "for [${account.params.identityAddress?.asStringUriOnly()}]"
                )
            } else if (!beforeAccount.equals(clone.limeServerUrl, ignoreCase = true)) {
                Log.i(
                    "$TAG account LIME host-maddr sanitized (no x3dh reset) " +
                        "for [${account.params.identityAddress?.asStringUriOnly()}]"
                )
            }
        }
        val coreChanged = syncCoreRuntimeUrl(core, entry)
        if (paramsChanged || coreChanged) {
            account.refreshRegister()
        }
        return paramsChanged || coreChanged
    }

    fun ensureRuntimeForAllAccounts(core: Core) {
        val account = core.defaultAccount ?: return
        ensureRuntimeForAccount(core, account)
    }

    /** @deprecated batch paths — use [applyAccountCatalogDial] or [ensureRuntimeForAccount]. */
    fun applyCatalogDial(core: Core, params: AccountParams, entry: DomainCatalogEntry): Boolean {
        return applyAccountCatalogDial(params, entry)
    }

    fun syncCoreRuntimeUrl(core: Core, entry: DomainCatalogEntry): Boolean {
        val reachable = LimeEndpointResolver.buildReachableUrl(entry) ?: return false
        val coreUrl = core.limeX3DhServerUrl?.trim().orEmpty()
        if (LimeEndpointResolver.sameLogicalUrl(coreUrl, reachable)) return false
        core.limeX3DhServerUrl = reachable
        Log.i("$TAG core LIME URL → [$reachable] (was [$coreUrl])")
        return true
    }

    fun invalidateX3DhStore() {
        val db = java.io.File(coreContext.context.filesDir, X3DH_DB)
        if (!db.exists()) return
        if (db.delete()) {
            Log.i("$TAG removed stale [$X3DH_DB] after LIME URL change")
        }
    }

    /**
     * Conventional per-domain LIME endpoint: `https://<domain>/lime-server/lime-server.php`.
     */
    fun defaultUrlFor(domain: String): String? {
        val d = domain.trim().lowercase()
        if (d.isEmpty()) return null
        return "https://$d/lime-server/lime-server.php"
    }

    /**
     * Real (public) SIP domains are intentionally **not** part of our catalog (`ours:false`), so no
     * catalog entry ever provides their LIME server URL. When such an account has no LIME URL yet,
     * fill the conventional per-domain endpoint `https://<domain>/lime-server/lime-server.php` so
     * the client can publish/fetch X3DH keys and E2E works (product decision 2026-09-11).
     *
     * Never overwrites an existing value: an operator/user setting always wins.
     */
    fun ensurePublicDomainDefault(params: AccountParams): Boolean {
        if (!params.limeServerUrl.isNullOrBlank()) return false
        val domain = params.identityAddress?.domain?.trim().orEmpty()
        if (domain.isEmpty()) return false
        // Catalog domains get their URL from the catalog resolve (or from an operator override).
        if (DomainCatalogController.loadEntry(domain) != null) return false
        val url = defaultUrlFor(domain) ?: return false
        params.limeServerUrl = url
        if (params.limeAlgo.isNullOrBlank()) {
            params.limeAlgo = DEFAULT_ALGO
        }
        Log.i(
            "$TAG public domain LIME URL set → [$url] for [${params.identityAddress?.asStringUriOnly()}]"
        )
        return true
    }

    /** Same as [ensurePublicDomainDefault] for one account, persisted and re-registered. */
    fun ensurePublicDomainDefaultForAccount(account: Account): Boolean {
        val clone = account.params.clone()
        if (!ensurePublicDomainDefault(clone)) return false
        account.params = clone
        account.refreshRegister()
        return true
    }

    /** Startup / network-up sweep: give every public-domain account its default LIME URL once. */
    fun ensurePublicDomainDefaultForAllAccounts(core: Core) {
        for (account in core.accountList) {
            ensurePublicDomainDefaultForAccount(account)
        }
    }
}
