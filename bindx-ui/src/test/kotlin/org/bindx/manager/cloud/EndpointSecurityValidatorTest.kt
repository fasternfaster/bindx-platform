package org.bindx.manager.cloud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class EndpointSecurityValidatorTest {

    @Test
    fun testValidHttpsEndpoints() {
        assertTrue(EndpointSecurityValidator.validateBaseUrl("https://api.openai.com") is EndpointSecurityValidator.ValidationResult.Valid)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("https://api.anthropic.com/v1") is EndpointSecurityValidator.ValidationResult.Valid)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("https://generativelanguage.googleapis.com") is EndpointSecurityValidator.ValidationResult.Valid)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("https://openrouter.ai/api") is EndpointSecurityValidator.ValidationResult.Valid)
    }

    @Test
    fun testForbiddenPublicHttpEndpoints() {
        val res1 = EndpointSecurityValidator.validateBaseUrl("http://api.openai.com")
        assertTrue(res1 is EndpointSecurityValidator.ValidationResult.Invalid)

        val res2 = EndpointSecurityValidator.validateBaseUrl("http://8.8.8.8:8080")
        assertTrue(res2 is EndpointSecurityValidator.ValidationResult.Invalid)

        val res3 = EndpointSecurityValidator.validateBaseUrl("http://my-public-domain.com")
        assertTrue(res3 is EndpointSecurityValidator.ValidationResult.Invalid)
    }

    @Test
    fun testValidLanHttpEndpoints() {
        // Loopback
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://localhost:11434") is EndpointSecurityValidator.ValidationResult.Valid)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://127.0.0.1:8000") is EndpointSecurityValidator.ValidationResult.Valid)

        // RFC 1918 Private
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://192.168.1.50:11434") is EndpointSecurityValidator.ValidationResult.Valid)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://10.0.0.5:8080") is EndpointSecurityValidator.ValidationResult.Valid)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://172.16.0.10:5000") is EndpointSecurityValidator.ValidationResult.Valid)

        // Link-local & mDNS
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://macbook.local:11434") is EndpointSecurityValidator.ValidationResult.Valid)
    }

    @Test
    fun testTailscaleEndpoints() {
        // Tailscale MagicDNS (*.ts.net)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://desktop.tailnet-name.ts.net:11434") is EndpointSecurityValidator.ValidationResult.Valid)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://ollama-box.ts.net") is EndpointSecurityValidator.ValidationResult.Valid)

        // Tailscale Single-label hostname
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://ollama-box:11434") is EndpointSecurityValidator.ValidationResult.Valid)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://my-pc:8000") is EndpointSecurityValidator.ValidationResult.Valid)

        // Tailscale IPv4 CGNAT (100.64.0.0/10)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://100.64.0.1:11434") is EndpointSecurityValidator.ValidationResult.Valid)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://100.100.50.25:8000") is EndpointSecurityValidator.ValidationResult.Valid)
        assertTrue(EndpointSecurityValidator.validateBaseUrl("http://100.127.255.254:11434") is EndpointSecurityValidator.ValidationResult.Valid)

        // Non-Tailscale 100.x IPs (outside 100.64.0.0/10)
        val outsideRange1 = EndpointSecurityValidator.validateBaseUrl("http://100.63.255.255:11434")
        assertTrue(outsideRange1 is EndpointSecurityValidator.ValidationResult.Invalid)

        val outsideRange2 = EndpointSecurityValidator.validateBaseUrl("http://100.128.0.1:11434")
        assertTrue(outsideRange2 is EndpointSecurityValidator.ValidationResult.Invalid)
    }

    @Test
    fun testTailscaleIPv6Ula() {
        val tailscaleUla = InetAddress.getByName("fd7a:115c:a1e0::1")
        assertTrue(EndpointSecurityValidator.isLocalOrTailnetAddress(tailscaleUla))

        val genericUla = InetAddress.getByName("fc00::1234")
        assertTrue(EndpointSecurityValidator.isLocalOrTailnetAddress(genericUla))

        val globalIpv6 = InetAddress.getByName("2001:db8::1")
        assertFalse(EndpointSecurityValidator.isLocalOrTailnetAddress(globalIpv6))
    }
}
