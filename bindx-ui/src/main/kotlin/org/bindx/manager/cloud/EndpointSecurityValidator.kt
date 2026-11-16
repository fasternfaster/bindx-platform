package org.bindx.manager.cloud

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale

/**
 * Validates whether an endpoint target URL complies with SEC-04.8:
 * - Public remote endpoints MUST use https://.
 * - Cleartext http:// is permitted ONLY for local LAN, loopback, or Tailscale tailnet hosts.
 *
 * Tailnet & LAN support includes:
 * - IPv4 Loopback (127.0.0.0/8)
 * - IPv4 RFC 1918 Private (10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16)
 * - IPv4 Link-Local (169.254.0.0/16)
 * - Tailscale IPv4 CGNAT (100.64.0.0/10: 100.64.0.0 - 100.127.255.255)
 * - IPv6 Loopback (::1)
 * - IPv6 Unique Local Addresses (fc00::/7, covering Tailscale ULA fd7a:115c:a1e0::/48)
 * - IPv6 Link-Local (fe80::/10)
 * - Named local hosts: "localhost", *.local, and Tailscale MagicDNS (*.ts.net)
 * - Single-label hostnames (e.g. "ollama-box", "desktop") resolving via local/Tailscale DNS
 */
object EndpointSecurityValidator {

    sealed class ValidationResult {
        object Valid : ValidationResult()
        data class Invalid(val reason: String) : ValidationResult()
    }

    /**
     * Validates a Base URL string.
     */
    fun validateBaseUrl(url: String): ValidationResult {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            return ValidationResult.Invalid("Base URL cannot be empty")
        }

        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return ValidationResult.Invalid("Malformed URL: ${e.message}")
        }

        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") {
            return ValidationResult.Invalid("URL scheme must be http:// or https://")
        }

        val host = uri.host ?: return ValidationResult.Invalid("URL missing valid host")

        if (scheme == "http") {
            if (!isLocalOrTailnetHost(host)) {
                return ValidationResult.Invalid(
                    "Cleartext http:// is only allowed for local LAN, loopback, or Tailscale (*.ts.net, 100.64.0.0/10) endpoints. Non-LAN endpoints must use https://.",
                )
            }
        }

        return ValidationResult.Valid
    }

    /**
     * Checks if a host string matches local, LAN, or Tailnet criteria.
     * Host can be an IP address literal, hostname, or single-label name.
     */
    fun isLocalOrTailnetHost(host: String): Boolean {
        val cleanHost = host.trim().lowercase(Locale.US).removePrefix("[").removeSuffix("]")

        // Loopback / mDNS / Tailscale MagicDNS domain checks
        if (cleanHost == "localhost" || cleanHost.endsWith(".local") || cleanHost.endsWith(".ts.net")) {
            return true
        }

        // Single-label hostname (no dots, e.g. "ollama-box", "my-pc") typically resolved via MagicDNS or local search domain
        if (!cleanHost.contains(".")) {
            // Check if it's not an IPv6 literal (which contains colons)
            if (!cleanHost.contains(":")) {
                return true
            }
        }

        // Check if host is an IP address literal
        val inetAddress = try {
            InetAddress.getByName(cleanHost)
        } catch (_: Exception) {
            null
        }

        return if (inetAddress != null) {
            isLocalOrTailnetAddress(inetAddress)
        } else {
            false
        }
    }

    /**
     * Inspects an InetAddress for Loopback, Private LAN, IPv6 ULA, Link-Local, or Tailscale CGNAT range.
     */
    fun isLocalOrTailnetAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) {
            return true
        }

        when (address) {
            is Inet4Address -> {
                val bytes = address.address
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF

                // Tailscale CGNAT: 100.64.0.0/10 (100.64.0.0 to 100.127.255.255)
                // b0 == 100 and (b1 & 0xC0) == 64
                if (b0 == 100 && (b1 and 0xC0) == 64) {
                    return true
                }
            }

            is Inet6Address -> {
                val bytes = address.address
                val b0 = bytes[0].toInt() and 0xFF

                // IPv6 Unique Local Address: fc00::/7 (covers fc.. and fd..)
                // Covers Tailscale ULA fd7a:115c:a1e0::/48
                if ((b0 and 0xFE) == 0xFC) {
                    return true
                }
            }
        }

        return false
    }
}
