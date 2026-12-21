package org.linphone.core.admin

import java.io.FileInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.core.tools.Log

/**
 * HTTPS for Admin API using the same catalog root CA as SIP ([Core.rootCa]).
 * Leaf certs are DNS-only (SAN=domain); TCP goes to catalog IP with SNI=domain.
 */
object CatalogHttps {
    private const val TAG = "[Catalog HTTPS]"

    @Volatile
    private var cachedFactory: SSLSocketFactory? = null

    @Volatile
    private var cachedPath: String? = null

    fun socketFactoryForServerName(serverName: String): SSLSocketFactory {
        val base = systemOrCatalogFactory()
        return SniSslSocketFactory(base, serverName)
    }

    fun hostnameVerifier(expectedHost: String): HostnameVerifier {
        val default = HttpsURLConnection.getDefaultHostnameVerifier()
        return HostnameVerifier { _, session -> default.verify(expectedHost, session) }
    }

    @Synchronized
    private fun systemOrCatalogFactory(): SSLSocketFactory {
        val path = try {
            coreContext.core.rootCa?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
        if (path.isNotBlank() && path == cachedPath && cachedFactory != null) {
            return cachedFactory!!
        }
        val factory = buildFactory(path)
        cachedPath = path
        cachedFactory = factory
        return factory
    }

    private fun buildFactory(caPath: String): SSLSocketFactory {
        if (caPath.isBlank()) {
            Log.w("$TAG Core.rootCa empty — using default SSL trust store")
            return SSLContext.getDefault().socketFactory
        }
        return try {
            FileInputStream(caPath).use { input ->
                val cf = CertificateFactory.getInstance("X.509")
                val certs = cf.generateCertificates(input)
                val ks = KeyStore.getInstance(KeyStore.getDefaultType())
                ks.load(null, null)
                var i = 0
                for (c in certs) {
                    ks.setCertificateEntry("catalog-ca-${i++}", c as X509Certificate)
                }
                val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                tmf.init(ks)
                // Merge with system trust so public HTTPS (if any) still works on same client.
                val catalogTms = tmf.trustManagers.filterIsInstance<X509TrustManager>()
                val systemTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                systemTmf.init(null as KeyStore?)
                val systemTms = systemTmf.trustManagers.filterIsInstance<X509TrustManager>()
                val merged = arrayOf(MergingTrustManager(catalogTms + systemTms))
                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, merged, null)
                Log.i("$TAG SSL trust loaded from Core.rootCa [$caPath] (+ system CAs)")
                ctx.socketFactory
            }
        } catch (e: Exception) {
            Log.e("$TAG Failed to load Core.rootCa [$caPath]: $e — default trust")
            SSLContext.getDefault().socketFactory
        }
    }

    private class MergingTrustManager(
        private val delegates: List<X509TrustManager>
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            var last: Exception? = null
            for (tm in delegates) {
                try {
                    tm.checkClientTrusted(chain, authType)
                    return
                } catch (e: Exception) {
                    last = e
                }
            }
            throw last ?: SecurityException("no trust managers")
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            var last: Exception? = null
            for (tm in delegates) {
                try {
                    tm.checkServerTrusted(chain, authType)
                    return
                } catch (e: Exception) {
                    last = e
                }
            }
            throw last ?: SecurityException("no trust managers")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> =
            delegates.flatMap { it.acceptedIssuers.toList() }.toTypedArray()
    }

    private class SniSslSocketFactory(
        private val delegate: SSLSocketFactory,
        private val serverName: String
    ) : SSLSocketFactory() {
        private fun applySni(socket: java.net.Socket): java.net.Socket {
            if (socket is SSLSocket) {
                try {
                    val params = socket.sslParameters
                    params.serverNames = listOf(javax.net.ssl.SNIHostName(serverName))
                    socket.sslParameters = params
                } catch (e: Exception) {
                    Log.w("$TAG SNI set failed for $serverName: $e")
                }
            }
            return socket
        }

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(s: java.net.Socket, host: String, port: Int, autoClose: Boolean) =
            applySni(delegate.createSocket(s, serverName, port, autoClose))

        override fun createSocket(host: String, port: Int) =
            applySni(delegate.createSocket(host, port))

        override fun createSocket(host: String, port: Int, localHost: java.net.InetAddress, localPort: Int) =
            applySni(delegate.createSocket(host, port, localHost, localPort))

        override fun createSocket(address: java.net.InetAddress, port: Int) =
            applySni(delegate.createSocket(address, port))

        override fun createSocket(
            address: java.net.InetAddress,
            port: Int,
            localAddress: java.net.InetAddress,
            localPort: Int
        ) = applySni(delegate.createSocket(address, port, localAddress, localPort))
    }
}
