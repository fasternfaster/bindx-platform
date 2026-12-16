package org.bindx.manager.server

import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalHttpServerTest {

    @Test
    fun `health endpoint returns 200 with instance id and echoed probe nonce`() {
        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "instance-uuid-42",
        )
        server.start()
        try {
            val conn = URL("http://127.0.0.1:${server.actualPort}/health").openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty(LocalHttpServer.HEADER_PROBE_NONCE, "nonce-xyz")
            assertEquals(200, conn.responseCode)
            assertEquals("instance-uuid-42", conn.getHeaderField(LocalHttpServer.HEADER_INSTANCE_ID))
            assertEquals("nonce-xyz", conn.getHeaderField(LocalHttpServer.HEADER_PROBE_NONCE))
            val body = conn.inputStream.bufferedReader().readText()
            assertTrue(body.contains(""""status":"ok""""))
            conn.disconnect()
        } finally {
            server.stop()
        }
    }

    @Test
    fun `streaming response delivers SSE chunks cleanly`() {
        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "instance-sse",
            router = HttpRouter { req ->
                if (req.path == "/v1/stream-test") {
                    HttpResult.Streaming(contentType = "text/event-stream; charset=utf-8") { writer ->
                        writer.writeSseData("""{"delta":"hello"}""")
                        writer.writeSseData("[DONE]")
                    }
                } else {
                    HttpResult.Buffered.openAiError(404, "Not found")
                }
            },
        )
        server.start()
        try {
            val conn = URL("http://127.0.0.1:${server.actualPort}/v1/stream-test").openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            assertEquals(200, conn.responseCode)
            assertTrue(conn.contentType.startsWith("text/event-stream"))
            val body = conn.inputStream.bufferedReader().readText()
            assertTrue(body.contains("""data: {"delta":"hello"}"""))
            assertTrue(body.contains("data: [DONE]"))
            conn.disconnect()
        } finally {
            server.stop()
        }
    }

    @Test
    fun `unknown route returns 404 OpenAI error envelope`() {
        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "instance-404",
        )
        server.start()
        try {
            val conn = URL("http://127.0.0.1:${server.actualPort}/v1/nonexistent").openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            assertEquals(404, conn.responseCode)
            val err = conn.errorStream.bufferedReader().readText()
            assertTrue(err.contains(""""error""""))
            assertTrue(err.contains("not_found_error"))
            conn.disconnect()
        } finally {
            server.stop()
        }
    }
}
