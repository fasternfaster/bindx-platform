package org.bindx.manager.server

import java.io.File
import java.net.InetAddress
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TlsCertificateManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `generates valid self-signed X509 v3 cert with DNS and IP SANs and persists to PKCS12`() {
        val ksFile = File(tempFolder.root, "test_tls.p12")
        val password = "test-keystore-password-123".toCharArray()
        val mgr = TlsCertificateManager(ksFile) { password }

        val lanIp = InetAddress.getByName("192.168.1.42")
        val loopbackIp = InetAddress.getByName("127.0.0.1")
        val material = mgr.loadOrGenerate(
            sanDnsNames = listOf("localhost"),
            sanIpAddresses = listOf(loopbackIp, lanIp),
        )

        assertTrue(ksFile.exists())
        val cert: X509Certificate = material.certificate
        assertEquals(3, cert.version)
        cert.checkValidity()

        val sans = cert.subjectAlternativeNames
        assertNotNull(sans)
        val dnsNames = sans.filter { it[0] == 2 }.map { it[1] as String }
        val ips = sans.filter { it[0] == 7 }.map { it[1] as String }
        assertTrue("localhost" in dnsNames)
        assertTrue("127.0.0.1" in ips)
        assertTrue("192.168.1.42" in ips)

        // Fingerprint format: 32 hex pairs separated by ':'
        assertEquals(32 * 3 - 1, material.fingerprintSha256.length)

        // PEM export
        val pem = mgr.exportPem(cert)
        assertTrue(pem.startsWith("-----BEGIN CERTIFICATE-----\n"))
        assertTrue(pem.endsWith("-----END CERTIFICATE-----\n"))

        // Reload from disk returns the exact same certificate
        val reloaded = mgr.loadOrGenerate(
            sanDnsNames = listOf("localhost"),
            sanIpAddresses = listOf(loopbackIp, lanIp),
        )
        assertEquals(material.fingerprintSha256, reloaded.fingerprintSha256)
    }

    @Test
    fun `generated SSLContext completes TLS handshake with trusting client`() {
        val ksFile = File(tempFolder.root, "handshake_tls.p12")
        val mgr = TlsCertificateManager(ksFile) { "pw123456".toCharArray() }
        val material = mgr.loadOrGenerate(
            sanDnsNames = listOf("localhost"),
            sanIpAddresses = listOf(InetAddress.getByName("127.0.0.1")),
        )

        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = material.sslContext,
            serverInstanceId = "test-instance-tls",
        )
        server.start()
        try {
            val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("bindx", material.certificate)
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(trustStore)
            }
            val clientSsl = SSLContext.getInstance("TLS").apply {
                init(null, tmf.trustManagers, null)
            }

            clientSsl.socketFactory.createSocket("127.0.0.1", server.actualPort).use { sock ->
                val out = sock.getOutputStream()
                out.write("GET /health HTTP/1.1\r\nHost: localhost\r\nX-BindX-Probe-Nonce: abc123\r\n\r\n".toByteArray())
                out.flush()
                val response = sock.getInputStream().bufferedReader().readText()
                assertTrue(response.startsWith("HTTP/1.1 200 OK"))
                assertTrue(response.contains("X-BindX-Instance-Id: test-instance-tls"))
                assertTrue(response.contains("X-BindX-Probe-Nonce: abc123"))
                assertTrue(response.contains(""""status":"ok""""))
            }
        } finally {
            server.stop()
        }
    }
}
