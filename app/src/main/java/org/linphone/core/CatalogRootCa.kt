/*
 * Copyright (c) 2010-2026 Belledonne Communications SARL.
 * Copyright (c) 2026 XMobile — catalog pseudo-domain root CA install.
 */
package org.linphone.core

import android.content.Context
import android.util.Base64
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import org.linphone.core.tools.Log

/**
 * Builds a combined CA bundle: embedded XMobile catalog root CA + Android system roots.
 *
 * SIP TLS must trust both catalog pseudo-domains (custom root CA) and ordinary domains
 * with public CA certificates (e.g. Let's Encrypt / ISRG Root X1). Setting [Core.rootCa]
 * to the catalog root alone replaces the system trust store and breaks public TLS.
 * MDM [ManagedConfiguration] may override [Core.rootCa] after this runs.
 */
object CatalogRootCa {
    private const val TAG = "[Catalog Root CA]"
    private const val BUNDLE_FILE_NAME = "xmobile_root_ca_bundle.pem"

    private val assetName: String get() = BrandConfig.catalogRootCaAsset

    @JvmStatic
    fun installAndApply(context: Context, core: Core) {
        val dest = File(context.filesDir, BUNDLE_FILE_NAME)
        try {
            val bundle = buildBundle(context)
            if (bundle.isBlank()) {
                Log.e("$TAG Empty CA bundle — keeping existing Core.rootCa")
                return
            }
            if (!dest.exists() || dest.readText() != bundle) {
                dest.writeText(bundle)
                Log.i("$TAG Wrote CA bundle with system roots to [$dest]")
            }
        } catch (e: Exception) {
            Log.e("$TAG Failed to build CA bundle: $e")
            return
        }
        val path = dest.absolutePath
        if (core.rootCa != path) {
            Log.i("$TAG Setting Core.rootCa to [$path]")
            core.rootCa = path
        } else {
            Log.i("$TAG Core.rootCa already [$path]")
        }
    }

    private fun buildBundle(context: Context): String {
        val bundle = StringBuilder()
        val seen = HashSet<String>()
        val catalogPem = context.assets.open(assetName).bufferedReader().use { it.readText() }
        appendPemBlocks(bundle, seen, catalogPem)
        appendSystemRoots(bundle, seen)
        return bundle.toString()
    }

    private fun appendSystemRoots(bundle: StringBuilder, seen: HashSet<String>) {
        try {
            val ks = KeyStore.getInstance("AndroidCAStore")
            ks.load(null, null)
            var count = 0
            for (alias in ks.aliases()) {
                val cert = ks.getCertificate(alias) as? X509Certificate ?: continue
                if (appendDerCertificate(bundle, seen, cert.encoded)) count++
            }
            Log.i("$TAG Added [$count] system root CA(s) to SIP TLS bundle")
            return
        } catch (e: Exception) {
            Log.w("$TAG AndroidCAStore unavailable: $e — falling back to cacerts dirs")
        }

        // Fallback for platforms where AndroidCAStore isn't available.
        val dirs = listOf(
            File("/system/etc/security/cacerts"),
            File("/apex/com.android.conscrypt/cacerts")
        )
        for (dir in dirs) {
            val files = dir.listFiles() ?: continue
            for (file in files) {
                if (!file.isFile) continue
                try {
                    appendPemBlocks(bundle, seen, file.readText())
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun appendPemBlocks(target: StringBuilder, seen: HashSet<String>, pem: String) {
        val pattern = Regex(
            "-----BEGIN CERTIFICATE-----\\s*([A-Za-z0-9+/=\\s]+?)\\s*-----END CERTIFICATE-----"
        )
        for (match in pattern.findAll(pem)) {
            val normalized = match.groupValues[1].replace(Regex("\\s+"), "")
            if (!seen.add(normalized)) continue
            target.append("-----BEGIN CERTIFICATE-----\n")
            target.append(Base64.encodeToString(Base64.decode(normalized, Base64.DEFAULT), Base64.DEFAULT))
            if (!target.endsWith("\n")) target.append('\n')
            target.append("-----END CERTIFICATE-----\n")
        }
    }

    private fun appendDerCertificate(
        target: StringBuilder,
        seen: HashSet<String>,
        encoded: ByteArray
    ): Boolean {
        val normalized = Base64.encodeToString(encoded, Base64.NO_WRAP)
        if (!seen.add(normalized)) return false
        target.append("-----BEGIN CERTIFICATE-----\n")
        target.append(Base64.encodeToString(encoded, Base64.DEFAULT))
        if (!target.endsWith("\n")) target.append('\n')
        target.append("-----END CERTIFICATE-----\n")
        return true
    }
}
