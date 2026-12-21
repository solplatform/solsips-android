/*
 * Apply catalog IPs to Account / calls. Identity Domain stays the typed name (NO_HACKS).
 */
package org.linphone.core.dns

import android.content.Context
import androidx.annotation.WorkerThread
import org.linphone.compatibility.Compatibility
import org.linphone.core.Account
import org.linphone.core.AccountParams
import org.linphone.core.CallParams
import org.linphone.core.Core
import org.linphone.core.Factory
import org.linphone.core.ConferenceFactoryDefaults
import org.linphone.core.LimeEndpointResolver
import org.linphone.core.LimeServerDefaults
import org.linphone.core.NatPolicyDefaults
import org.linphone.core.PushPolicy
import org.linphone.core.SipRegistrarDefaults
import org.linphone.core.TransportType
import org.linphone.core.tools.Log
import org.linphone.LinphoneApplication.Companion.corePreferences

object DomainCatalogController {
    private const val TAG = "[Domain Catalog Ctrl]"

    @Volatile
    private var cache: DomainCatalogCache? = null

    @Volatile
    private var appContext: Context? = null

    /**
     * Если true — каталог используется только как фоллбэк (при реальной ошибке подключения).
     * Если false — каталог вызывается превентивно при каждом действии.
     * По умолчанию true: сначала обычный домен (DNS), потом фоллбэк на каталог.
     */
    @Volatile
    private var fallbackOnly = true

    /** Domains that already got auto DNS refresh this session (one-shot per session). */
    private val autoRefreshedDomains = mutableSetOf<String>()

    /** Установить режим работы каталога. */
    fun setFallbackOnlyMode(enabled: Boolean) {
        fallbackOnly = enabled
        Log.i("$TAG Catalog mode: ${if (enabled) "fallback-only" else "preventive"}")
    }

    /** Проверить, включён ли режим fallback-only. */
    fun isFallbackOnlyMode(): Boolean = fallbackOnly

    /**
     * Auto-refresh DNS for a catalog domain that failed registration.
     * Called once per session per domain — idempotent via [autoRefreshedDomains].
     */
    @WorkerThread
    fun autoRefreshDnsForFailedAccount(core: Core, account: Account): Boolean {
        val domain = account.params.identityAddress?.domain?.trim().orEmpty()
        if (domain.isEmpty()) return false
        if (!isCatalogManagedIdentity(domain)) return false
        if (!autoRefreshedDomains.add(domain)) {
            Log.i("$TAG auto-refresh DNS skipped for [$domain] (already refreshed this session)")
            return false
        }

        Log.i("$TAG auto-refresh DNS for failed catalog domain [$domain]")
        try {
            val resolveResult = DomainCatalogClient.resolve(domain)
            var entry: DomainCatalogEntry? = null
            when (resolveResult) {
                is DomainCatalogClient.ResolveResult.Ok -> {
                    if (resolveResult.ours && resolveResult.active && resolveResult.entry != null) {
                        entry = resolveResult.entry
                        saveEntry(entry)
                        applyCatalogDnsHosts(core)
                        Log.i("$TAG auto-refresh: DNS cache updated for [$domain] ip=[${entry.primaryExternalIp}]")
                    } else {
                        Log.w("$TAG auto-refresh: catalog OK but not ours/active for [$domain]")
                    }
                }
                is DomainCatalogClient.ResolveResult.Error -> {
                    Log.w("$TAG auto-refresh: catalog unreachable for [$domain]: ${resolveResult.message}")
                    // Try cache
                    val cached = cache?.load(domain)
                    if (cached != null) {
                        entry = cached
                        applyCatalogDnsHosts(core)
                        Log.i("$TAG auto-refresh: re-applied cached hosts for [$domain] ip=[${cached.primaryExternalIp}]")
                    }
                }
            }

            if (entry != null) {
                val transport = account.params.serverAddress?.transport ?: TransportType.Tcp
                val params = account.params.clone()
                applyPrimaryToAccountParams(core, params, entry, transport)
                account.params = params
                account.refreshRegister()
                Log.i("$TAG auto-refresh: account params updated, refreshing register for [$domain]")
                return true
            }
        } catch (e: Exception) {
            Log.e("$TAG auto-refresh DNS failed for [$domain]: $e")
        }
        return false
    }

    /**
     * Clear auto-refresh tracking — call when all accounts are registered OK
     * (session recovered).
     */
    fun resetAutoRefreshedDomains() {
        if (autoRefreshedDomains.isNotEmpty()) {
            Log.i("$TAG reset auto-refresh tracking (${autoRefreshedDomains.size} domains cleared)")
            autoRefreshedDomains.clear()
        }
    }

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (cache == null) {
            cache = DomainCatalogCache(app)
        }
    }

    private fun requireCache(): DomainCatalogCache {
        return cache ?: error("DomainCatalogController.init() not called")
    }

    fun saveEntry(entry: DomainCatalogEntry) {
        requireCache().save(entry)
        try {
            val ctx = org.linphone.LinphoneApplication.coreContext
            if (ctx.isCoreAvailable()) {
                applyCatalogDnsHosts(ctx.core)
            }
        } catch (_: Exception) {
            // Application / Core not ready — onCoreStarted will apply.
        }
    }

/**
 * Rewrite belle-sip catalog.hosts from cache (domain → primary_external_ip).
 * Call after Core.start and after catalog refresh so LIME/HTTPS dial skips public DNS.
 */
@WorkerThread
fun applyCatalogDnsHosts(core: Core): Boolean {
    val ctx = appContext ?: return false
    val c = cache ?: return false
    return try {
        CatalogDnsHosts.syncFromCache(ctx, core, c)
    } catch (e: UnsatisfiedLinkError) {
        Log.e("$TAG CatalogDnsHosts native lib missing: $e")
        false
    } catch (e: Exception) {
        Log.e("$TAG applyCatalogDnsHosts failed: $e")
        false
    }
}

    fun loadEntry(domain: String): DomainCatalogEntry? = cache?.load(domain)

    /** All SIP names currently in the catalog cache (ours:true resolves). */
    fun cachedDomains(): List<String> = cache?.allDomains().orEmpty()

    /** Catalog ours:true domain with cached entry — registrar IP is internal, not user-facing proxy. */
    fun isCatalogManagedIdentity(identityDomain: String): Boolean {
        val domain = identityDomain.trim()
        return domain.isNotEmpty() && loadEntry(domain) != null
    }

    /**
     * Tell xmobile-dns which catalog domains this chat will use so every
     * involved Flexisip node can pull them into container /etc/hosts.
     * Unknown/foreign domains are ignored by the catalog and continue via DNS.
     */
    @WorkerThread
    fun publishChatInterests(account: Account, peerDomains: Collection<String>) {
        val localDomain = account.params.identityAddress?.domain?.trim().orEmpty()
        if (localDomain.isEmpty() || !isCatalogManagedIdentity(localDomain)) return
        val peers = peerDomains
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(localDomain, ignoreCase = true) }
            .distinctBy { it.lowercase() }
        if (peers.isEmpty()) return
        DomainCatalogClient.publishChatInterests(localDomain, peers)
    }

    /**
     * Same-domain FlexisipChat (factory INVITE, conference-focus SUBSCRIBE/MESSAGE/leave)
     * must use the same catalog hop as calls' registrar. Call INVITE goes through
     * [AccountParams.serverAddress] even with empty routes; ChatRoom Request-URI
     * `conference-focus@domain` does not — belle-sip then getaddrinfo(domain) (Cloudflare).
     * Route URI is the registrar hop ([SipRegistrarDefaults]); Proxy/Outbound stay empty
     * in settings when the route equals registrar.
     */
    @WorkerThread
    fun applyHomeRegistrarRoute(account: Account) {
        val identityDomain = account.params.identityAddress?.domain?.trim().orEmpty()
        if (identityDomain.isEmpty() || !isCatalogManagedIdentity(identityDomain)) return
        val server = account.params.serverAddress ?: return
        val current = account.params.routesAddresses.firstOrNull()
        if (current != null && current.asStringUriOnly() == server.asStringUriOnly()) return
        val cloned = account.params.clone()
        cloned.setRoutesAddresses(arrayOf(server))
        account.params = cloned
        Log.i(
            "$TAG same-domain SIP hop = registrar [${server.asStringUriOnly()}] for [$identityDomain]"
        )
    }

    /** Clear catalog per-call routes (hop to foreign exchange). Keeps user-set outbound proxy. */
    @WorkerThread
    fun clearPersistedOutboundRoutes(account: Account) {
        if (account.params.routesAddresses.isEmpty()) return
        val identityDomain = account.params.identityAddress?.domain ?: return
        if (!isCatalogManagedIdentity(identityDomain) && !hasCatalogCrossDomainRoute(account)) return
        val cloned = account.params.clone()
        cloned.setRoutesAddresses(emptyArray())
        account.params = cloned
        Log.i("$TAG cleared persisted outbound routes for [$identityDomain]")
    }

    /**
     * Routes set by [applyRegistrarRouteIfNeeded] (catalog hop), not a user outbound proxy.
     * TCP/UDP → host is bare IP; TLS → host is domain + `maddr=<ip>` ([SipRegistrarDefaults]).
     */
    private fun hasCatalogCrossDomainRoute(account: Account): Boolean {
        val route = account.params.routesAddresses.firstOrNull() ?: return false
        val host = route.domain?.trim().orEmpty()
        if (host.isEmpty()) return false
        if (Compatibility.isIpAddress(host)) return true
        val maddr = route.getUriParam("maddr")?.trim().orEmpty()
        return maddr.isNotEmpty() && Compatibility.isIpAddress(maddr)
    }

    /**
     * Point registrar + STUN at catalog routing. Does not change identity Address.
     * Hop URI via [SipRegistrarDefaults.createCatalogHopAddress] (TLS: domain+maddr, TCP: IP).
     */
    @WorkerThread
    fun applyPrimaryToAccountParams(
        core: Core,
        accountParams: AccountParams,
        entry: DomainCatalogEntry,
        transport: TransportType
    ) {
        applyCatalogHopToAccountParams(
            core,
            accountParams,
            entry,
            transport,
            hopIp = entry.primaryExternalIp,
            roleLabel = "primary"
        )
    }

    /**
     * Emergency registrar on backup hop (REGISTER + IM). Needed so Flexisip on the backup
     * node gets a live Contact/`fs-conn-id` — Redis alone does not move TCP from primary.
     */
    @WorkerThread
    private fun applyBackupToAccountParams(
        core: Core,
        accountParams: AccountParams,
        entry: DomainCatalogEntry,
        transport: TransportType,
        backupHopIp: String
    ) {
        applyCatalogHopToAccountParams(
            core,
            accountParams,
            entry,
            transport,
            hopIp = backupHopIp,
            roleLabel = "backup"
        )
    }

    @WorkerThread
    private fun applyCatalogHopToAccountParams(
        core: Core,
        accountParams: AccountParams,
        entry: DomainCatalogEntry,
        transport: TransportType,
        hopIp: String,
        roleLabel: String
    ) {
        val server = SipRegistrarDefaults.createCatalogHopAddress(
            entry.domain,
            hopIp,
            transport,
            entry.sipPort
        ) ?: return
        Log.i(
            "$TAG catalog hop applied: domain=[${entry.domain}] hop_ip=[$hopIp] " +
                "server=[${server.asStringUriOnly()}] transport=[$transport] account=[${accountParams.identityAddress?.asStringUriOnly()}]"
        )
        accountParams.serverAddress = server
        // Outbound proxy empty unless the user set it. Cross-domain INVITE routes are per-call only.
        accountParams.setRoutesAddresses(emptyArray())

        // STUN/TURN host = catalog identity domain (resolved via belle-sip catalog.hosts), not the raw IP.
        val stunHost = catalogStunHost(entry)
        val natPolicy = accountParams.natPolicy ?: core.createNatPolicy()
        NatPolicyDefaults.apply(core, natPolicy, stunHost, entry.turnEnabled)
        accountParams.natPolicy = natPolicy
        LimeServerDefaults.applyAccountCatalogDial(accountParams, entry)
        Log.i(
            "$TAG apply $roleLabel server=[${server.asStringUriOnly()}] STUN=[$stunHost] for catalog domain=[${entry.domain}] transport=[$transport]"
        )
    }

    /** True when account REGISTER targets a catalog backup hop (emergency registrar). */
    fun isAccountOnBackupRegistrar(account: Account, entry: DomainCatalogEntry): Boolean {
        val transport = account.params.serverAddress?.transport ?: TransportType.Tcp
        val server = account.params.serverAddress ?: return false
        // Lab WAN: primary_external_ip often equals backup_external_ip (shared DNAT).
        // Prefer primary match so push stays enabled on the live primary registrar.
        for (hop in entry.primarySipHosts()) {
            if (catalogHopMatches(server, entry.domain, hop, transport)) {
                return false
            }
        }
        for (hop in entry.backupSipHosts()) {
            if (catalogHopMatches(server, entry.domain, hop, transport)) {
                return true
            }
        }
        return false
    }

    private fun syncPushAfterRegistrarChange(core: Core, account: Account, entry: DomainCatalogEntry) {
        val onBackup = isAccountOnBackupRegistrar(account, entry)
        PushPolicy.syncExistingAccount(core, account, onBackup, corePreferences)
    }

    /** True when [server] already targets [hopIp] for this catalog domain/transport. */
    private fun catalogHopMatches(
        server: org.linphone.core.Address?,
        domain: String,
        hopIp: String,
        transport: TransportType
    ): Boolean {
        if (server == null || server.transport != transport) return false
        if (SipRegistrarDefaults.hasTlsPortMismatch(server)) return false
        return if (transport == TransportType.Tls) {
            server.domain == domain && server.getUriParam("maddr") == hopIp
        } else {
            server.domain == hopIp
        }
    }

    /**
     * Refresh cached catalog domains: TTL expired and/or primary TCP down.
     * While primary is unreachable, re-resolve at least every minute (see [nextCheckDelayMinutes])
     * and point REGISTER/IM at backup so the live Contact exists on that Flexisip.
     * When primary returns → registrar back to primary, clear backup routes.
     *
     * В режиме fallback-only пропускаем превентивный вызов каталога — он вызывается только
     * при реальной ошибке регистрации через pingSipRegistration.
     */
    @WorkerThread
    fun refreshAccountsIfNeeded(core: Core) {
        // В режиме fallback-only пропускаем превентивный вызов каталога.
        if (fallbackOnly) return

        val c = cache ?: return
        var hostsDirty = false
        for (account in core.accountList) {
            val identityDomain = account.params.identityAddress?.domain ?: continue
            val cached = c.load(identityDomain) ?: continue
            val primaryOk = primaryReachable(cached)
            val needRefresh = cached.isTtlExpired() || !primaryOk
            if (!needRefresh) continue
            if (!primaryOk) {
                Log.i("$TAG primary unreachable for [$identityDomain] — resolve+probe; emergency REGISTER if backup up")
            } else {
                Log.i("$TAG refresh needed for [$identityDomain] (ttl)")
            }
            when (val result = DomainCatalogClient.resolve(identityDomain)) {
                is DomainCatalogClient.ResolveResult.Ok -> {
                    if (!result.ours) {
                        Log.w("$TAG domain [$identityDomain] is ours:false — drop stale catalog cache, repair registrar")
                        c.remove(identityDomain)
                        hostsDirty = true
                        syncRegistrarForAccount(core, account)
                        continue
                    }
                    if (!result.active || result.entry == null) {
                        Log.w("$TAG domain [$identityDomain] ours but inactive")
                        continue
                    }
                    c.save(result.entry)
                    hostsDirty = true
                    applyEntryToExistingAccount(core, account, result.entry)
                }
                is DomainCatalogClient.ResolveResult.Error -> {
                    Log.e("$TAG refresh failed for [$identityDomain]: ${result.message}")
                    // Still switch REGISTER to backup from cache so calls are not stuck on dead primary.
                    if (!primaryOk) {
                        applyEntryToExistingAccount(core, account, cached)
                    }
                }
            }
        }
        if (hostsDirty) {
            applyCatalogDnsHosts(core)
        }
    }

    /**
     * Apply primary or emergency-backup registrar from [entry] and refresh REGISTER when hop changes.
     */
    @WorkerThread
    private fun applyEntryToExistingAccount(core: Core, account: Account, entry: DomainCatalogEntry) {
        syncCatalogLime(account, entry)
        syncConferenceFactoryIfEmpty(core, account)
        val transport = account.params.serverAddress?.transport ?: TransportType.Tcp
        val primaryOk = primaryReachable(entry)
        if (!primaryOk &&
            entry.hasBackup &&
            entry.callsPrefer == "primary_then_backup"
        ) {
            val backupHost = DomainCatalogClient.firstReachableHost(entry.backupSipHosts(), entry.sipPort)
            if (backupHost != null) {
                if (catalogHopMatches(account.params.serverAddress, entry.domain, backupHost, transport)) {
                    Log.i("$TAG already on emergency registrar for [${entry.domain}] hop=[$backupHost]")
                    syncPushAfterRegistrarChange(core, account, entry)
                    return
                }
                val params = account.params.clone()
                applyBackupToAccountParams(core, params, entry, transport, backupHost)
                account.params = params
                account.refreshRegister()
                syncPushAfterRegistrarChange(core, account, entry)
                Log.i("$TAG emergency REGISTER → backup for [${entry.domain}] hop=[$backupHost]")
                return
            }
            Log.w("$TAG primary and backup TCP down for [${entry.domain}]; keep current registrar")
            return
        }

        if (catalogHopMatches(
                account.params.serverAddress,
                entry.domain,
                entry.primaryExternalIp,
                transport
            )
        ) {
            clearPersistedOutboundRoutes(account)
            syncPushAfterRegistrarChange(core, account, entry)
            return
        }
        val params = account.params.clone()
        applyPrimaryToAccountParams(core, params, entry, transport)
        account.params = params
        account.refreshRegister()
        clearPersistedOutboundRoutes(account)
        syncPushAfterRegistrarChange(core, account, entry)
        Log.i("$TAG updated existing account → primary for [${entry.domain}]")
    }

    /** Catalog LIME: rewrite empty / logical / stale maddr on account params. */
    private fun syncCatalogLime(account: Account, entry: DomainCatalogEntry) {
        val logical = LimeEndpointResolver.logicalUrl(entry) ?: return
        val current = account.params.limeServerUrl?.trim().orEmpty()
        if (current.isNotEmpty() && !LimeEndpointResolver.isCatalogManagedUrl(current, entry)) {
            return
        }
        if (LimeEndpointResolver.isReachableUrl(current, entry)) {
            return
        }
        val params = account.params.clone()
        if (!LimeServerDefaults.applyAccountCatalogDial(params, entry)) return
        account.params = params
        account.refreshRegister()
        Log.i(
            "$TAG LIME dial URL for [${entry.domain}]: [${params.limeServerUrl}] (logical [$logical])"
        )
    }

    /** FlexisipChat needs sip:conference-factory@<domain> on the account (not only in UI resolve). */
    private fun syncConferenceFactoryIfEmpty(core: Core, account: Account) {
        val clone = account.params.clone()
        if (!ConferenceFactoryDefaults.applyIfEmpty(core, clone)) return
        account.params = clone
        Log.i(
            "$TAG conference factory for [${clone.identityAddress?.domain}]: " +
                "[${ConferenceFactoryDefaults.resolve(clone)}]"
        )
    }

    /** True when TCP to primary (internal then external) succeeds. */
    fun primaryReachable(entry: DomainCatalogEntry): Boolean {
        return DomainCatalogClient.firstReachableHost(entry.primarySipHosts(), entry.sipPort) != null
    }

    /**
     * Voice/video when primary TCP down and backup up (`calls_prefer=primary_then_backup`):
     * 1) Move REGISTER/IM to backup hop (live Contact/`fs-conn-id` on that node).
     * 2) Ensure INVITE uses the same hop (routes empty if serverAddress already backup).
     * @return true if this call uses emergency path (caller should schedule a 1‑min recovery probe).
     */
    @WorkerThread
    fun applyCallRouteHint(core: Core, account: Account?, params: CallParams): Boolean {
        if (account == null) return false
        val domain = account.params.identityAddress?.domain ?: return false
        val entry = cache?.load(domain) ?: return false
        if (!entry.hasBackup) return false
        if (entry.callsPrefer != "primary_then_backup") return false

        if (primaryReachable(entry)) {
            return false
        }
        val backupHost = DomainCatalogClient.firstReachableHost(entry.backupSipHosts(), entry.sipPort)
        if (backupHost == null) {
            Log.w("$TAG primary and backup TCP down for [$domain]; re-resolve catalog")
            refreshAccountsIfNeeded(core)
            return false
        }
        val transport = account.params.serverAddress?.transport ?: TransportType.Tcp
        // Prefer moving registrar (not only temporary routes) so callee/fork use a live connection.
        applyEntryToExistingAccount(core, account, entry)
        val hop = SipRegistrarDefaults.createCatalogHopAddress(
            entry.domain,
            backupHost,
            transport,
            entry.sipPort
        ) ?: return false
        if (catalogHopMatches(account.params.serverAddress, entry.domain, backupHost, transport)) {
            clearPersistedOutboundRoutes(account)
            params.account = account
            Log.i("$TAG call via emergency registrar [${hop.asStringUriOnly()}]")
            return true
        }
        val cloned = account.params.clone()
        cloned.setRoutesAddresses(arrayOf(hop))
        account.params = cloned
        params.account = account
        Log.i("$TAG call route → backup [${hop.asStringUriOnly()}] (registrar switch pending)")
        return true
    }

    /**
     * Callee domain differs from identity: send INVITE
     * to the callee exchange from catalog.
     * Transport/port = **account's** choice (TLS→5061+maddr, TCP→5060) — never force Tcp:5060
     * over a TLS account ([NO_HACKS.md](docs/NO_HACKS.md)).
     * When callee has `primary_then_backup` and primary is down, use a reachable backup hop.
     * Falls back to registrar route when callee domain is not in catalog.
     */
    @WorkerThread
    fun applyRegistrarRouteIfNeeded(account: Account, calleeDomain: String?) {
        val identityDomain = account.params.identityAddress?.domain ?: return
        val callee = calleeDomain?.trim().orEmpty()
        if (callee.isEmpty() || identityDomain.equals(callee, ignoreCase = true)) return

        val transport = account.params.serverAddress?.transport ?: TransportType.Tcp
        val entry = resolveCatalogEntry(callee)
        if (entry != null) {
            val routeHost = resolveCrossDomainRouteHost(entry)
            if (routeHost.isNotBlank()) {
                val route = SipRegistrarDefaults.createCatalogHopAddress(
                    entry.domain,
                    routeHost,
                    transport,
                    entry.sipPort
                ) ?: return
                val cloned = account.params.clone()
                cloned.setRoutesAddresses(arrayOf(route))
                catalogNatPolicy(identityDomain)?.let { (stunHost, turnEnabled) ->
                    val natPolicy = cloned.natPolicy ?: account.core.createNatPolicy()
                    NatPolicyDefaults.apply(account.core, natPolicy, stunHost, turnEnabled)
                    cloned.natPolicy = natPolicy
                }
                account.params = cloned
                Log.i(
                    "$TAG cross-domain SIP → callee exchange [${route.asStringUriOnly()}] " +
                        "callee=[$callee] transport=[$transport]"
                )
                return
            }
        }

        val server = account.params.serverAddress ?: return
        val cloned = account.params.clone()
        cloned.setRoutesAddresses(arrayOf(server))
        account.params = cloned
        Log.i(
            "$TAG cross-domain call → registrar route [${server.asStringUriOnly()}] callee=[$callee]"
        )
    }

    /**
     * Pick SIP hop for cross-domain INVITE: reachable primary, or backup when
     * `calls_prefer=primary_then_backup` and primary is down.
     */
    @WorkerThread
    private fun resolveCrossDomainRouteHost(entry: DomainCatalogEntry): String {
        if (entry.callsPrefer == "primary_then_backup" && entry.hasBackup && !primaryReachable(entry)) {
            val backupHost = DomainCatalogClient.firstReachableHost(entry.backupSipHosts(), entry.sipPort)
            if (backupHost != null) {
                Log.i(
                    "$TAG cross-domain callee [${entry.domain}] primary down → backup hop [$backupHost]"
                )
                return backupHost
            }
            Log.w(
                "$TAG cross-domain callee [${entry.domain}] primary+backup TCP down; try primary external"
            )
        }
        return DomainCatalogClient.firstReachableHost(entry.primarySipHosts(), entry.sipPort)
            ?: entry.primaryExternalIp
    }

    @WorkerThread
    private fun resolveCatalogEntry(domain: String): DomainCatalogEntry? {
        // В режиме fallback-only не вызываем каталог превентивно — он используется только
        // при реальной ошибке подключения к обычному домену.
        if (fallbackOnly) return null

        // Network first: ours:false must not keep a stale ours:true IP cache (wrong STUN host).
        return when (val result = DomainCatalogClient.resolve(domain)) {
            is DomainCatalogClient.ResolveResult.Ok -> {
                if (result.ours && result.active && result.entry != null) {
                    requireCache().save(result.entry)
                    result.entry
                } else {
                    cache?.remove(domain)
                    null
                }
            }
            is DomainCatalogClient.ResolveResult.Error -> {
                Log.w("$TAG catalog resolve failed for [$domain]: ${result.message}")
                cache?.load(domain)
            }
        }
    }

    /**
     * Явный вызов каталога при реальной ошибке подключения к обычному домену.
     * Используется как фоллбэк: если обычный домен не доступен — пробуем каталог.
     */
    @WorkerThread
    fun resolveAsFallback(domain: String): DomainCatalogEntry? {
        val result = DomainCatalogClient.resolve(domain)
        return when (result) {
            is DomainCatalogClient.ResolveResult.Ok -> {
                if (result.ours && result.active && result.entry != null) {
                    Log.i(
                        "$TAG resolveAsFallback OK: domain=[$domain] " +
                            "primary_external_ip=[${result.entry.primaryExternalIp}] " +
                            "active=[${result.active}] ours=[${result.ours}]"
                    )
                    requireCache().save(result.entry)
                    result.entry
                } else {
                    cache?.remove(domain)
                    null
                }
            }
            is DomainCatalogClient.ResolveResult.Error -> {
                Log.w("$TAG catalog fallback resolve failed for [$domain]: ${result.message}")
                cache?.load(domain)
            }
        }
    }

    /**
     * Delay until next catalog refresh (minutes).
     * While any catalog primary is TCP-unreachable → 1 minute (leave emergency ASAP).
     * Otherwise use the shortest TTL among cached entries.
     */
    fun nextCheckDelayMinutes(): Long {
        val c = cache ?: return 5L
        val entries = c.allDomains().mapNotNull { c.load(it) }
        if (entries.isEmpty()) return 5L
        if (entries.any { !primaryReachable(it) }) {
            return 1L
        }
        return entries.minOf { it.ttlMinutes.toLong().coerceAtLeast(1L) }
    }

    /**
     * App-managed NAT policy (STUN host + TURN availability) for media, or `null` for domains
     * outside the catalog (`ours:false` / unknown): no automatic STUN/ICE/TURN is applied.
     *
     * В режиме fallback-only не вызываем каталог превентивно — NAT policy применяется только
     * при реальной ошибке подключения к обычному домену.
     */
    @WorkerThread
    fun catalogNatPolicy(identityDomain: String): Pair<String, Boolean>? {
        if (fallbackOnly) return null
        val domain = identityDomain.trim()
        if (domain.isEmpty()) return null
        val entry = resolveCatalogEntry(domain) ?: return null
        return catalogStunHost(entry) to entry.turnEnabled
    }

    /** App-managed STUN/ICE/TURN: only catalog `ours:true`/active domains, never foreign SIP domains. */
    @WorkerThread
    fun isAppManagedNatDomain(domain: String): Boolean {
        if (fallbackOnly) return false
        return resolveCatalogEntry(domain.trim()) != null
    }

    /** STUN/TURN host of a catalog domain: operator override (`entry.stunServer`) if set, else the
     *  identity domain itself (resolved via catalog.hosts). */
    @WorkerThread
    fun catalogStunHost(entry: DomainCatalogEntry): String =
        entry.stunServer.trim().ifEmpty { entry.domain.trim() }

    fun hasCachedCatalogAccounts(): Boolean {
        return cache?.allDomains()?.isNotEmpty() == true
    }

    /**
     * STUN/ICE/TURN for all SIP accounts (see [NatPolicyDefaults]).
     * Linphone persists account rc on disk — without this, one phone can keep TURN off after an APK update.
     */
    @WorkerThread
    fun syncRegistrarForAllAccounts(core: Core) {
        for (account in core.accountList) {
            syncRegistrarForAccount(core, account)
        }
    }

    /**
     * Fix persisted registrar after APK/catalog semantics change (foreign DNS names must stay
     * domain-named). Preserves account transport chosen by the user (TCP/TLS).
     *
     * В режиме fallback-only каталог не вызывается превентивно — только при реальной ошибке.
     */
    @WorkerThread
    fun syncRegistrarForAccount(core: Core, account: Account) {
        val identityDomain = account.params.identityAddress?.domain?.trim().orEmpty()
        if (identityDomain.isEmpty()) return

        val cachedEntry = cache?.load(identityDomain)
        if (cachedEntry != null) {
            Log.i(
                "$TAG syncRegistrar account=[${account.params.identityAddress?.asStringUriOnly()}] " +
                    "domain=[$identityDomain] catalog_ip=[${cachedEntry.primaryExternalIp}] " +
                    "server=[${account.params.serverAddress?.asStringUriOnly()}] fallback_only=[$fallbackOnly]"
            )
        }

        // В режиме fallback-only пропускаем превентивный вызов каталога.
        if (fallbackOnly) return
        val server = account.params.serverAddress

        when (val result = DomainCatalogClient.resolve(identityDomain)) {
            is DomainCatalogClient.ResolveResult.Ok -> {
                val transport = server?.transport ?: TransportType.Tcp
                if (!result.ours) {
                    requireCache().remove(identityDomain)
                    val expected = transport
                    val ok =
                        server != null &&
                            !SipRegistrarDefaults.isIpSubstitutedRegistrar(identityDomain, server) &&
                            !SipRegistrarDefaults.hasTlsPortMismatch(server) &&
                            server.transport == expected
                    if (ok) {
                        return
                    }
                    val registrar = Factory.instance().createAddress("sip:$identityDomain") ?: return
                    SipRegistrarDefaults.applyTransport(registrar, expected)
                    val params = account.params.clone()
                    params.serverAddress = registrar
                    params.setRoutesAddresses(emptyArray())
                    account.params = params
                    account.refreshRegister()
                    Log.i(
                        "$TAG repaired foreign registrar [${registrar.asStringUriOnly()}] for [$identityDomain]"
                    )
                    return
                }
                if (!result.active || result.entry == null) return
                val entry = result.entry
                requireCache().save(entry)
                // Primary up → primary hop; primary down + backup → emergency REGISTER on backup.
                applyEntryToExistingAccount(core, account, entry)
            }
            is DomainCatalogClient.ResolveResult.Error -> {
                Log.w("$TAG registrar sync skipped for [$identityDomain]: ${result.message}")
            }
        }
    }

    @WorkerThread
    fun syncNatPolicyForAllAccounts(core: Core) {
        for (account in core.accountList) {
            syncNatPolicyForAccount(core, account)
        }
    }

    @WorkerThread
    fun syncNatPolicyForAccount(core: Core, account: Account) {
        val identityDomain = account.params.identityAddress?.domain ?: return
        val nat = catalogNatPolicy(identityDomain)
        if (nat == null) {
            // Not a catalog domain: the app never auto-fills STUN/ICE/TURN for foreign SIP domains
            // (see ThirdPartySipAccountLoginViewModel), but a stale TURN may be persisted (catalog
            // entry removed, manual toggle). TURN must stay OFF there: no Coturn on :3478 is
            // guaranteed and no-auth TURN would break calls on third-party domains.
            disableTurnOutsideCatalog(core, account, identityDomain)
            return
        }
        applyNatPolicyIfOutOfSync(core, account, nat.first, nat.second, identityDomain)
    }

    /**
     * Force `isTurnEnabled=false` for a domain outside the catalog: fixes both the inherited core
     * policy (accounts without their own policy use it) and the account-level policy when either
     * still carries TURN. STUN/ICE settings are left untouched — only TURN is catalog-only.
     */
    @WorkerThread
    fun disableTurnOutsideCatalog(core: Core, account: Account, identityDomain: String = "") {
        val where = "non-catalog domain [${identityDomain.ifEmpty { "?" }}]"
        val corePolicy = core.natPolicy
        if (corePolicy != null && corePolicy.isTurnEnabled) {
            // Accounts without their own NAT policy inherit this one, so a stale TURN here would
            // break the rule for every foreign account at once.
            corePolicy.isTurnEnabled = false
            corePolicy.stunServerUsername = ""
            Log.w("$TAG core NAT policy had TURN enabled, forced off ($where)")
        }
        val own = account.params.natPolicy ?: return
        if (!own.isTurnEnabled) return
        val params = account.params.clone()
        val natPolicy = params.natPolicy ?: return
        natPolicy.isTurnEnabled = false
        natPolicy.stunServerUsername = ""
        params.natPolicy = natPolicy
        account.params = params
        NatPolicyDefaults.clearTurnAuthInfo(core)
        Log.w("$TAG forced TURN off for $where (TURN is never enabled outside the catalog)")
    }

    @WorkerThread
    private fun applyNatPolicyIfOutOfSync(
        core: Core,
        account: Account,
        stunHost: String,
        turnEnabled: Boolean,
        identityDomain: String
    ) {
        val current = account.params.natPolicy
        if (current != null &&
            current.isIceEnabled &&
            current.isStunEnabled &&
            current.isTurnEnabled == turnEnabled &&
            current.stunServer == stunHost &&
            current.stunServerUsername.isNullOrEmpty()
        ) {
            return
        }
        val params = account.params.clone()
        val natPolicy = params.natPolicy ?: core.createNatPolicy()
        NatPolicyDefaults.apply(core, natPolicy, stunHost, turnEnabled)
        params.natPolicy = natPolicy
        account.params = params
        Log.i("$TAG synced NAT for [$identityDomain] STUN=[$stunHost] TURN=$turnEnabled")
    }
}
