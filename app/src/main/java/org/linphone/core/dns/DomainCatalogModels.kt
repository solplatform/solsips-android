/*
 * XMobile domain catalog (dns.xdexboard.com). See sibling repo xmobile-dns/docs/CLIENT.md.
 */
package org.linphone.core.dns

data class DomainCatalogEntry(
    val domain: String,
    val primaryExternalIp: String,
    val primaryInternalIp: String = "",
    val backupExternalIp: String = "",
    val backupInternalIp: String = "",
    /** HTTPS base URL for xmobile-admin (from catalog). Empty = no admin menu. */
    val adminApiUrl: String = "",
    /** LIME X3DH keys server (from catalog). Empty = E2E IM unavailable until resolve. */
    val limeServerUrl: String = "",
    /** HTTP file transfer upload (from catalog). Empty = no media upload until resolve. */
    val fileTransferServerUrl: String = "",
    /** STUN/TURN host override from catalog (host[:port]); empty = client uses identity domain (Coturn on SIP node). */
    val stunServer: String = "",
    /**
     * Catalog says the node provides a TURN relay (media fallback). Default **false**: catalog
     * nodes with a public IP (e.g. solsip.com on the German host) need no relay, so TURN is used
     * only when the catalog explicitly enables it.
     */
    val turnEnabled: Boolean = false,
    val ttlMinutes: Int = 5,
    val sipPort: Int = 5060,
    val callsPrefer: String = "primary",
    /** Epoch millis UTC when this entry was obtained. */
    val resolvedAtEpochMs: Long = System.currentTimeMillis()
) {
    val hasBackup: Boolean
        get() = backupExternalIp.isNotBlank() || backupInternalIp.isNotBlank()

    /** SIP hosts to probe for primary (internal first — lab LAN vs shared WAN DNAT). */
    fun primarySipHosts(): List<String> =
        listOf(primaryInternalIp, primaryExternalIp).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** SIP hosts to probe / route for backup. */
    fun backupSipHosts(): List<String> =
        listOf(backupInternalIp, backupExternalIp).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun isTtlExpired(nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        val ttlMs = ttlMinutes.coerceAtLeast(1).toLong() * 60_000L
        return nowEpochMs - resolvedAtEpochMs >= ttlMs
    }
}

sealed class DomainCatalogLoginDecision {
    /** Typed Domain is a literal IP — skip catalog. */
    data object UseAsTyped : DomainCatalogLoginDecision()

    /** Catalog says not ours — system DNS / normal SIP domain. */
    data object ForeignDomain : DomainCatalogLoginDecision()

    /** Ours but disabled / expired — must not connect. */
    data object OursInactive : DomainCatalogLoginDecision()

    /** Ours and active — use primary (and optional backup) IPs. */
    data class OursActive(val entry: DomainCatalogEntry) : DomainCatalogLoginDecision()

    /** Catalog is unreachable (network error, timeout, etc.) — allow registration without catalog config. */
    data object CatalogUnreachable : DomainCatalogLoginDecision()

    data class Failed(val message: String) : DomainCatalogLoginDecision()
}
