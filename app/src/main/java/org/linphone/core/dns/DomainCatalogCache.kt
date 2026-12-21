/*
 * Persist last successful catalog resolve per SIP domain name.
 */
package org.linphone.core.dns

import android.content.Context
import org.json.JSONObject
import org.linphone.core.tools.Log

class DomainCatalogCache(context: Context) {
    companion object {
        private const val TAG = "[Domain Catalog Cache]"
        private const val PREFS = "xmobile_domain_catalog"
        private const val KEY_PREFIX = "entry:"
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(entry: DomainCatalogEntry) {
        val key = keyFor(entry.domain)
        val json = JSONObject()
            .put("domain", entry.domain)
            .put("primary_external_ip", entry.primaryExternalIp)
            .put("primary_internal_ip", entry.primaryInternalIp)
            .put("backup_external_ip", entry.backupExternalIp)
            .put("backup_internal_ip", entry.backupInternalIp)
            .put("admin_api_url", entry.adminApiUrl)
            .put("lime_server_url", entry.limeServerUrl)
            .put("file_transfer_server_url", entry.fileTransferServerUrl)
            .put("stun_server", entry.stunServer)
            .put("turn_enabled", entry.turnEnabled)
            .put("ttl_minutes", entry.ttlMinutes)
            .put("sip_port", entry.sipPort)
            .put("calls_prefer", entry.callsPrefer)
            .put("resolved_at_epoch_ms", entry.resolvedAtEpochMs)
        prefs.edit().putString(key, json.toString()).apply()
        Log.i("$TAG saved [${entry.domain}] primary=[${entry.primaryExternalIp}]")
    }

    fun load(domain: String): DomainCatalogEntry? {
        val raw = prefs.getString(keyFor(domain), null) ?: return null
        return try {
            val json = JSONObject(raw)
            DomainCatalogEntry(
                domain = json.optString("domain", domain).trim(),
                primaryExternalIp = json.optString("primary_external_ip", "").trim(),
                primaryInternalIp = json.optString("primary_internal_ip", "").trim(),
                backupExternalIp = json.optString("backup_external_ip", "").trim(),
                backupInternalIp = json.optString("backup_internal_ip", "").trim(),
                adminApiUrl = json.optString("admin_api_url", "").trim(),
                limeServerUrl = json.optString("lime_server_url", "").trim(),
                fileTransferServerUrl = json.optString("file_transfer_server_url", "").trim(),
                stunServer = json.optString("stun_server", "").trim(),
                // Same default as DomainCatalogClient: no `turn_enabled` in the cached JSON means TURN off.
                turnEnabled = json.optBoolean("turn_enabled", false),
                ttlMinutes = json.optInt("ttl_minutes", 5),
                sipPort = json.optInt("sip_port", 5060),
                callsPrefer = json.optString("calls_prefer", "primary"),
                resolvedAtEpochMs = json.optLong("resolved_at_epoch_ms", 0L)
            ).takeIf { it.primaryExternalIp.isNotBlank() }
        } catch (e: Exception) {
            Log.e("$TAG load failed for [$domain]: $e")
            null
        }
    }

    fun remove(domain: String) {
        prefs.edit().remove(keyFor(domain)).apply()
    }

    fun allDomains(): List<String> {
        return prefs.all.keys.mapNotNull { key ->
            if (key.startsWith(KEY_PREFIX)) key.removePrefix(KEY_PREFIX) else null
        }
    }

    private fun keyFor(domain: String): String = KEY_PREFIX + domain.trim().lowercase()
}
