/*
 * Flexisip lab/production: plain SIP on 5060, TLS (SIPS) on 5061.
 *
 * Catalog hops: leaf certs use DNS SAN for the pseudo-domain only (never IP).
 * TLS hop URI must be sip:<domain>;maddr=<ip> so CN/SAN check uses the name
 * while TCP connects to the catalog IP (RFC 3261). Same for primary registrar
 * and temporary backup call routes — any new domain/server reuses this helper.
 */
package org.linphone.core

import org.linphone.compatibility.Compatibility

object SipRegistrarDefaults {
    const val PLAIN_SIP_PORT = 5060
    const val TLS_SIP_PORT = 5061

    fun sipPortFor(transport: TransportType, catalogSipPort: Int = PLAIN_SIP_PORT): Int {
        return when (transport) {
            TransportType.Tls -> TLS_SIP_PORT
            else -> catalogSipPort.coerceAtLeast(1)
        }
    }

    fun applyTransport(server: Address, transport: TransportType, catalogSipPort: Int = PLAIN_SIP_PORT) {
        server.transport = transport
        server.port = sipPortFor(transport, catalogSipPort)
    }

    /**
     * Build a catalog SIP hop to [hopIp] for [catalogDomain].
     * TLS → host = domain + maddr=hopIp; TCP → host = hopIp (no maddr).
     */
    fun createCatalogHopAddress(
        catalogDomain: String,
        hopIp: String,
        transport: TransportType,
        catalogSipPort: Int = PLAIN_SIP_PORT
    ): Address? {
        val domain = catalogDomain.trim()
        val ip = hopIp.trim()
        if (domain.isEmpty() || ip.isEmpty()) return null
        val uriHost = if (transport == TransportType.Tls) domain else ip
        val addr = Factory.instance().createAddress("sip:$uriHost") ?: return null
        applyTransport(addr, transport, catalogSipPort)
        if (transport == TransportType.Tls) {
            addr.setUriParam("maddr", ip)
        } else if (addr.hasUriParam("maddr")) {
            addr.removeUriParam("maddr")
        }
        return addr
    }

    /** True when registrar was IP-substituted but identity domain is public DNS (ours:false). */
    fun isIpSubstitutedRegistrar(identityDomain: String, server: Address?): Boolean {
        if (server == null) return true
        val host = server.domain?.trim().orEmpty()
        if (host.isEmpty()) return true
        return Compatibility.isIpAddress(host)
    }

    /** TLS on plain SIP port never works (Flexisip listens TLS on 5061). */
    fun hasTlsPortMismatch(server: Address?): Boolean {
        if (server == null) return false
        return server.transport == TransportType.Tls && server.port == PLAIN_SIP_PORT
    }
}
