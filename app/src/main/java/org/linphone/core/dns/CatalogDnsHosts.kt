/*
 * Catalog ours:true domains → primary_external_ip for belle-sip DNS (LIME/HTTPS/SIP name).
 * Logical HTTPS URL stays https://{domain}/…; TLS SNI/Host remain the domain.
 * Does not fill Proxy / Outbound (NO_HACKS).
 */
package org.linphone.core.dns

import android.content.Context
import java.io.File
import org.linphone.compatibility.Compatibility
import org.linphone.core.Core
import org.linphone.core.tools.Log

object CatalogDnsHosts {
    private const val TAG = "[Catalog DNS Hosts]"
    private const val FILE_NAME = "catalog.hosts"

    fun hostsFile(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    /**
     * Rewrite hosts from cache and apply to [core]'s belle-sip stack.
     * Mapping: [DomainCatalogEntry.primaryExternalIp] only (never internal).
     */
    fun syncFromCache(context: Context, core: Core, cache: DomainCatalogCache): Boolean {
        val mappings = LinkedHashMap<String, String>()
        for (domain in cache.allDomains()) {
            val entry = cache.load(domain) ?: continue
            val ip = entry.primaryExternalIp.trim()
            val name = entry.domain.trim().lowercase()
            if (name.isEmpty() || ip.isEmpty()) continue
            if (!Compatibility.isIpAddress(ip)) {
                Log.w("$TAG skip non-IP primary for [$name]: [$ip]")
                continue
            }
            mappings[name] = ip
        }
        val file = hostsFile(context)
        val body = buildString {
            append("# XMobile catalog hosts — primary_external_ip only\n")
            // Group by IP like /etc/hosts (one IP, many names).
            val byIp = linkedMapOf<String, MutableList<String>>()
            for ((name, ip) in mappings) {
                byIp.getOrPut(ip) { mutableListOf() }.add(name)
            }
            for ((ip, names) in byIp) {
                append(ip)
                append(' ')
                append(names.joinToString(" "))
                append('\n')
            }
        }
        file.writeText(body)
        val ok = CatalogDnsHostsNative.nativeSetUserHostsFile(core.nativePointer, file.absolutePath)
        if (ok) {
            Log.i(
                "$TAG applied ${mappings.size} catalog host(s) → [${file.absolutePath}] " +
                    mappings.entries.joinToString { "${it.key}=${it.value}" }
            )
        } else {
            Log.e("$TAG failed to apply hosts file [${file.absolutePath}]")
        }
        return ok
    }
}
