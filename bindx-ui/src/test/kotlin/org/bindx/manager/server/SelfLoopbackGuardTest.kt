package org.bindx.manager.server

import java.net.InetAddress
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfLoopbackGuardTest {

    @Test
    fun `static check blocks loopback, LAN, and Tailscale IPs on active port but allows other ports`() {
        val localAddrs = listOf(
            InetAddress.getByName("127.0.0.1"),
            InetAddress.getByName("192.168.1.42"),
            InetAddress.getByName("100.80.12.34"), // Tailscale CGNAT
        )

        assertTrue(SelfLoopbackGuard.checkStatic("http://127.0.0.1:8080/v1", 8080, localAddrs) is LoopbackCheckResult.Blocked)
        assertTrue(SelfLoopbackGuard.checkStatic("https://localhost:8080/v1", 8080, localAddrs) is LoopbackCheckResult.Blocked)
        assertTrue(SelfLoopbackGuard.checkStatic("https://192.168.1.42:8080/v1", 8080, localAddrs) is LoopbackCheckResult.Blocked)
        assertTrue(SelfLoopbackGuard.checkStatic("https://100.80.12.34:8080/v1", 8080, localAddrs) is LoopbackCheckResult.Blocked)

        // Different port on same LAN/loopback (e.g., local Ollama on 11434) is allowed statically
        assertTrue(SelfLoopbackGuard.checkStatic("http://127.0.0.1:11434/v1", 8080, localAddrs) is LoopbackCheckResult.Allowed)
        // Remote host on same port is allowed statically
        assertTrue(SelfLoopbackGuard.checkStatic("https://192.168.1.99:8080/v1", 8080, localAddrs) is LoopbackCheckResult.Allowed)
    }

    @Test
    fun `active probe blocks matching instance id across proxy or Tailnet and allows other instances`() {
        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "my-device-instance-id",
        )
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.actualPort}/v1"

            // Same instance ID -> Blocked
            val selfProbe = SelfLoopbackGuard.probeActiveEndpoint(baseUrl, "my-device-instance-id")
            assertTrue(selfProbe is LoopbackCheckResult.Blocked)

            // Different device's BindX instance ID -> Allowed
            val peerProbe = SelfLoopbackGuard.probeActiveEndpoint(baseUrl, "another-device-instance-id")
            assertTrue(peerProbe is LoopbackCheckResult.Allowed)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `outbound interceptor and server hop header block recursive self-loopback calls`() {
        val instanceId = "recursive-instance-99"
        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = instanceId,
            router = HttpRouter { HttpResult.Buffered.json(200, """{"ok":true}""") },
        )
        server.start()
        try {
            // Bypass static port check (simulate proxy forwarding from port 9999 to our server)
            val client = OkHttpClient.Builder()
                .addInterceptor(
                    SelfLoopbackGuard.createOutboundLoopbackInterceptor(
                        localInstanceIdProvider = { instanceId },
                        activePortProvider = { 9999 },
                        localAddressesProvider = { emptyList() },
                    ),
                )
                .build()

            val req = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/models")
                .get()
                .build()

            var caughtLoopback = false
            try {
                client.newCall(req).execute().close()
            } catch (e: SelfLoopbackException) {
                caughtLoopback = true
            }
            assertTrue("Expected SelfLoopbackException on matching X-BindX-Instance-Id", caughtLoopback)

            // Direct call with X-BindX-Origin-Instance matching serverInstanceId is rejected by server with 400
            val plainClient = OkHttpClient()
            val hopReq = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/models")
                .header(LocalHttpServer.HEADER_ORIGIN_INSTANCE, instanceId)
                .get()
                .build()
            plainClient.newCall(hopReq).execute().use { resp ->
                assertEquals(400, resp.code)
                assertTrue(resp.body?.string().orEmpty().contains("self_loopback_detected"))
            }
        } finally {
            server.stop()
        }
    }
}
