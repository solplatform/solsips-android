/*
 * Catalog LIME HTTPS: logical URL from GET /v1/resolve only.
 *
 * TCP dial for catalog domains uses belle-sip dns_user_hosts (CatalogDnsHosts) —
 * same idea as Docker catalog.hosts. Do not put IP or host`;maddr=` in account URL.
 * SDK may persist path `…php;maddr=<ip>` after dial — keep that suffix; strip only for UI.
 */
package org.linphone.core

import org.linphone.core.dns.DomainCatalogEntry

object LimeEndpointResolver {
    fun logicalUrl(entry: DomainCatalogEntry): String? {
        return displayUrl(entry.limeServerUrl).takeIf { it.isNotEmpty() }
    }

    /** Initial fill from catalog when account field is empty / catalog-managed. */
    fun buildReachableUrl(entry: DomainCatalogEntry): String? {
        return logicalUrl(entry)
    }

    /** Advanced settings: logical URL without SDK path `;maddr=` suffix. */
    fun displayUrl(url: String?): String {
        return stripPathMaddr(stripQueryMaddr(sanitizeBrokenHostMaddr(url.orEmpty())))
    }

    fun isReachableUrl(url: String, entry: DomainCatalogEntry): Boolean {
        val current = displayUrl(url)
        if (current.isEmpty()) return false
        val logical = logicalUrl(entry).orEmpty()
        return current.equals(logical, ignoreCase = true)
    }

    fun sameLogicalUrl(a: String?, b: String?): Boolean {
        return displayUrl(a).equals(displayUrl(b), ignoreCase = true)
    }

    fun isCatalogManagedUrl(url: String, entry: DomainCatalogEntry): Boolean {
        val current = url.trim()
        if (current.isEmpty()) return true
        if (isReachableUrl(current, entry)) return true
        val catalogRaw = displayUrl(entry.limeServerUrl)
        return displayUrl(current).equals(catalogRaw, ignoreCase = true)
    }

    /**
     * Fix invalid belle-sip host transport only. Do not strip SDK path `;maddr=` after `.php`.
     */
    fun sanitizeBrokenHostMaddr(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return trimmed
        return trimmed.replace(
            Regex("^(https?://[^/;]+);maddr=[^/]+", RegexOption.IGNORE_CASE),
            "$1"
        )
    }

    private fun stripQueryMaddr(url: String): String {
        return url.replace(Regex("[?&]maddr=[^&]+", RegexOption.IGNORE_CASE), "")
    }

    private fun stripPathMaddr(url: String): String {
        return url.replace(Regex(";maddr=[^/;?]+$", RegexOption.IGNORE_CASE), "")
    }
}
