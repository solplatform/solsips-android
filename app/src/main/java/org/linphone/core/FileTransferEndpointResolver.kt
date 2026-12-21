/*
 * Catalog HTTP file transfer URL: logical URL from GET /v1/resolve only (no IP in URL).
 * TCP dial uses CatalogDnsHosts (belle-sip), same as LIME.
 */
package org.linphone.core

import org.linphone.core.dns.DomainCatalogEntry

object FileTransferEndpointResolver {
    fun logicalUrl(entry: DomainCatalogEntry): String? {
        return stripMaddr(entry.fileTransferServerUrl).takeIf { it.isNotEmpty() }
    }

    fun buildReachableUrl(entry: DomainCatalogEntry): String? {
        return logicalUrl(entry)
    }

    fun displayUrl(url: String?): String = stripMaddr(url.orEmpty())

    fun isReachableUrl(url: String, entry: DomainCatalogEntry): Boolean {
        val current = displayUrl(url)
        if (current.isEmpty()) return false
        val logical = logicalUrl(entry).orEmpty()
        return current.equals(logical, ignoreCase = true)
    }

    fun isCatalogManagedUrl(url: String, entry: DomainCatalogEntry): Boolean {
        val current = url.trim()
        if (current.isEmpty()) return true
        val logical = logicalUrl(entry) ?: return false
        val catalogRaw = stripMaddr(entry.fileTransferServerUrl)
        if (current.equals(logical, ignoreCase = true)) return true
        if (current.equals(catalogRaw, ignoreCase = true)) return true
        val stripped = stripMaddr(current)
        return stripped.equals(logical, ignoreCase = true) ||
            stripped.equals(catalogRaw, ignoreCase = true) ||
            current.equals(buildReachableUrl(entry).orEmpty(), ignoreCase = true)
    }

    fun isUpstreamLinphoneUrl(url: String?): Boolean {
        val u = url?.trim().orEmpty().lowercase()
        if (u.isEmpty()) return false
        return u.contains("files.linphone.org") ||
            u.contains("www.linphone.org:444/lft.php") ||
            u.contains("www.linphone.org:444/hft.php")
    }

    /** True when the URL points outside our catalog-owned identity domain
     *  (legacy Germany relay `/file-relay/<domain>`, Belledonne upstream). */
    fun isStaleNonCatalogUrl(url: String?): Boolean {
        val u = url?.trim().orEmpty().lowercase()
        if (u.isEmpty()) return false
        if (isUpstreamLinphoneUrl(u)) return true
        return u.contains("file-relay/") || u.contains("/file-relay/")
    }

    private fun stripMaddr(url: String): String {
        return url.trim()
            .replace(Regex("[?&]maddr=[^&]+", RegexOption.IGNORE_CASE), "")
            .replace(Regex(";maddr=[^/;?]+", RegexOption.IGNORE_CASE), "")
    }
}
