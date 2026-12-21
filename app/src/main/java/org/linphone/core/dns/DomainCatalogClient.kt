/*
 * XMobile domain catalog HTTP + TCP health. See xmobile-dns/docs/CLIENT.md.
 */
package org.linphone.core.dns

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject
import org.linphone.compatibility.Compatibility
import org.linphone.core.BrandConfig
import org.linphone.core.tools.Log

object DomainCatalogClient {
    private const val TAG = "[Domain Catalog]"
    val BASE_URL: String get() = BrandConfig.catalogBaseUrl
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val TCP_TIMEOUT_MS = 1_500

    fun isBareIp(host: String): Boolean {
        val h = host.trim().removePrefix("[").removeSuffix("]")
        if (h.isEmpty()) return false
        return Compatibility.isIpAddress(h)
    }

    /**
     * Decide how login should treat [domainHost] (no sip: prefix, may include port in Address parsing upstream).
     */
    fun decideForLogin(domainHost: String): DomainCatalogLoginDecision {
        val host = domainHost.trim()
        if (host.isEmpty()) {
            return DomainCatalogLoginDecision.Failed("empty domain")
        }
        if (isBareIp(host)) {
            return DomainCatalogLoginDecision.UseAsTyped
        }
        return when (val result = resolve(host)) {
            is ResolveResult.Ok -> {
                if (!result.ours) {
                    DomainCatalogLoginDecision.ForeignDomain
                } else if (!result.active || result.entry == null) {
                    DomainCatalogLoginDecision.OursInactive
                } else {
                    DomainCatalogLoginDecision.OursActive(result.entry)
                }
            }
            is ResolveResult.Error -> {
                // Catalog unreachable — check cache. If cached entry exists, use it (known catalog domain).
                // If no cache — block registration (cannot determine if domain is catalog-managed).
                DomainCatalogLoginDecision.CatalogUnreachable
            }
        }
    }

    sealed class ResolveResult {
        data class Ok(
            val ours: Boolean,
            val active: Boolean,
            val entry: DomainCatalogEntry?
        ) : ResolveResult()

        data class Error(val message: String) : ResolveResult()
    }

    fun resolve(domain: String): ResolveResult {
        val encoded = URLEncoder.encode(domain.trim(), StandardCharsets.UTF_8.name())
        val url = URL("$BASE_URL/v1/resolve?domain=$encoded")
        var conn: HttpURLConnection? = null
        try {
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText() }.orEmpty()
            if (code !in 200..299) {
                Log.e("$TAG resolve HTTP $code for [$domain]: $body")
                return ResolveResult.Error("catalog HTTP $code")
            }
            val json = JSONObject(body)
            val ours = json.optBoolean("ours", false)
            if (!ours) {
                return ResolveResult.Ok(ours = false, active = false, entry = null)
            }
            val active = json.optBoolean("active", false)
            if (!active) {
                return ResolveResult.Ok(ours = true, active = false, entry = null)
            }
            val entry = DomainCatalogEntry(
                domain = json.optString("domain", domain).ifBlank { domain },
                primaryExternalIp = json.optString("primary_external_ip", "").trim(),
                primaryInternalIp = json.optString("primary_internal_ip", "").trim(),
                backupExternalIp = json.optString("backup_external_ip", "").trim(),
                backupInternalIp = json.optString("backup_internal_ip", "").trim(),
                adminApiUrl = json.optString("admin_api_url", "").trim(),
                limeServerUrl = json.optString("lime_server_url", "").trim(),
                fileTransferServerUrl = json.optString("file_transfer_server_url", "").trim(),
                stunServer = json.optString("stun_server", "").trim(),
                // TURN only when the catalog explicitly enables it: our nodes have a public IP and
                // need no relay, a missing field must not switch TURN on.
                turnEnabled = json.optBoolean("turn_enabled", false),
                ttlMinutes = json.optInt("ttl_minutes", 5).coerceAtLeast(1),
                sipPort = json.optInt("sip_port", 5060).let { if (it > 0) it else 5060 },
                callsPrefer = json.optString("calls_prefer", "primary").ifBlank { "primary" },
                resolvedAtEpochMs = System.currentTimeMillis()
            )
            if (entry.primaryExternalIp.isBlank()) {
                Log.e("$TAG ours/active but empty primary_external_ip for [$domain]")
                return ResolveResult.Error("catalog returned empty primary IP")
            }
            Log.i(
                "$TAG resolve ours active domain=[${entry.domain}] primary=[${entry.primaryExternalIp}]" +
                    " primary_int=[${entry.primaryInternalIp}] backup=[${entry.backupExternalIp}]" +
                    " backup_int=[${entry.backupInternalIp}] admin_api=[${entry.adminApiUrl}]" +
                    " lime=[${entry.limeServerUrl}]" +
                    " file_transfer=[${entry.fileTransferServerUrl}]" +
                    " prefer=${entry.callsPrefer} ttl=${entry.ttlMinutes}m"
            )
            return ResolveResult.Ok(ours = true, active = true, entry = entry)
        } catch (e: Exception) {
            Log.e("$TAG resolve failed for [$domain]: $e")
            return ResolveResult.Error(e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    fun publishChatInterests(localDomain: String, peerDomains: Collection<String>) {
        val local = localDomain.trim()
        val peers = peerDomains
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(local, ignoreCase = true) }
            .distinctBy { it.lowercase() }
        if (local.isEmpty() || peers.isEmpty()) return

        val url = URL("$BASE_URL/v1/chat/interests")
        var conn: HttpURLConnection? = null
        try {
            val body = JSONObject()
                .put("local_domain", local)
                .put("peer_domains", JSONArray(peers))
                .toString()
                .toByteArray(StandardCharsets.UTF_8)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val response = stream?.use {
                BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText()
            }.orEmpty()
            if (code !in 200..299) {
                Log.w("$TAG chat interests HTTP $code local=[$local] peers=[$peers]: $response")
                return
            }
            Log.i("$TAG chat interests local=[$local] peers=[$peers]: $response")
        } catch (e: Exception) {
            Log.w("$TAG chat interests failed local=[$local] peers=[$peers]: $e")
        } finally {
            conn?.disconnect()
        }
    }

    /** TCP connect check to SIP port (CLIENT.md). */
    fun tcpReachable(ip: String, port: Int = 5060, timeoutMs: Int = TCP_TIMEOUT_MS): Boolean {
        val host = ip.trim()
        if (host.isEmpty()) return false
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    /** First reachable host in [hosts], or null. Prefers list order (internal before external). */
    fun firstReachableHost(hosts: List<String>, port: Int = 5060, timeoutMs: Int = TCP_TIMEOUT_MS): String? {
        for (host in hosts) {
            if (tcpReachable(host, port, timeoutMs)) return host
        }
        return null
    }
}
