package org.bindx.manager.server

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Resolves local interface IP addresses for LAN display, TLS SubjectAltName generation,
 * and static self-loopback detection (SEC-08.1, SEC-08.3).
 */
object NetworkAddressResolver {

    /**
     * Returns all active non-link-local IP addresses assigned to up interfaces on this device,
     * plus loopback addresses.
     */
    fun getAllLocalIpAddresses(): List<InetAddress> {
        val result = linkedSetOf<InetAddress>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLinkLocalAddress && !addr.isMulticastAddress) {
                        result.add(addr)
                    }
                }
            }
        }
        return result.toList()
    }

    /**
     * Returns the best LAN/Tailnet IPv4 address for display in URLs, preferring RFC1918 LAN
     * addresses first, then Tailscale CGNAT (100.64.0.0/10), then any other non-loopback IPv4,
     * falling back to 127.0.0.1.
     */
    fun getPreferredLanDisplayHost(): String {
        val nonLoopbackV4 = getAllLocalIpAddresses()
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress }

        val rfc1918 = nonLoopbackV4.firstOrNull { it.isSiteLocalAddress }
        if (rfc1918 != null) return rfc1918.hostAddress ?: "127.0.0.1"

        val tailscale = nonLoopbackV4.firstOrNull { addr ->
            val b = addr.address
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            b0 == 100 && (b1 and 0xC0) == 64
        }
        if (tailscale != null) return tailscale.hostAddress ?: "127.0.0.1"

        val anyV4 = nonLoopbackV4.firstOrNull()
        if (anyV4 != null) return anyV4.hostAddress ?: "127.0.0.1"

        val anyV6 = getAllLocalIpAddresses()
            .filterIsInstance<Inet6Address>()
            .firstOrNull { !it.isLoopbackAddress }
        if (anyV6 != null) {
            val host = anyV6.hostAddress?.substringBefore('%') ?: "127.0.0.1"
            return "[$host]"
        }
        return "127.0.0.1"
    }

    fun getDisplayHostForScope(scope: BindScope): String = when (scope) {
        BindScope.LOOPBACK -> "127.0.0.1"
        BindScope.LAN -> getPreferredLanDisplayHost()
    }
}
