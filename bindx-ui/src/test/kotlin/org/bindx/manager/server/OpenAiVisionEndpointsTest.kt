package org.bindx.manager.server

import java.util.Base64
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.bindx.client.InferenceEvent
import org.bindx.core.FrameMemoryHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiVisionEndpointsTest {

    // Minimal valid 1x1 PNG bytes
    private val tinyPngBase64: String = Base64.getEncoder().encodeToString(
        byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, // PNG sig
            0x00, 0x00, 0x00, 0x0D, // IHDR length
            0x49, 0x48, 0x44, 0x52, // IHDR
            0x00, 0x00, 0x00, 0x01, // width = 1
            0x00, 0x00, 0x00, 0x01, // height = 1
            0x08, 0x02, 0x00, 0x00, 0x00, // bit depth, color type, etc.
        ),
    )

    private class CapturingVisionBackend : LocalApiBackend {
        var lastRequest: LocalApiTextRequest? = null

        override suspend fun listModels(
            grantedModalities: Set<String>,
            allowUpstreamWebApiProxy: Boolean,
        ): List<LocalApiModelEntry> = emptyList()

        override fun streamText(request: LocalApiTextRequest): Flow<InferenceEvent> {
            lastRequest = request
            return flow {
                emit(InferenceEvent.Token("A 1x1 pixel image."))
                emit(InferenceEvent.Complete("stop", 20, 5))
            }
        }

        override fun cancel(requestId: String) = Unit
    }

    @Test
    fun `gates image_url and input_image on VISION modality grant and decodes base64 PNG`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val textOnlyKey = store.createClient("TextOnly", listOf("TEXT_LLM")).apiKey
        val visionKey = store.createClient("VisionApp", listOf("TEXT_LLM", "VISION")).apiKey
        val backend = CapturingVisionBackend()

        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "inst-vision",
            router = OpenAiRouter(store, backend, allowUpstreamWebApiProxyProvider = { false }),
        )
        server.start()
        try {
            val http = OkHttpClient()
            val jsonMedia = "application/json".toMediaType()
            val dataUri = "data:image/png;base64,$tinyPngBase64"

            val chatBody = """
                {
                  "model": "gemma-3-vision.gguf",
                  "messages": [{
                    "role": "user",
                    "content": [
                      {"type": "text", "text": "What is this?"},
                      {"type": "image_url", "image_url": {"url": "$dataUri"}}
                    ]
                  }]
                }
            """.trimIndent()

            // Text-only client -> 403 Forbidden
            val reqDenied = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/chat/completions")
                .header("Authorization", "Bearer $textOnlyKey")
                .post(chatBody.toRequestBody(jsonMedia))
                .build()
            http.newCall(reqDenied).execute().use { resp ->
                assertEquals(403, resp.code)
                assertTrue(resp.body!!.string().contains("modality_not_granted"))
            }

            // Vision-enabled client -> 200 and decoded PNG passed to backend
            val reqOk = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/chat/completions")
                .header("Authorization", "Bearer $visionKey")
                .post(chatBody.toRequestBody(jsonMedia))
                .build()
            http.newCall(reqOk).execute().use { resp ->
                assertEquals(200, resp.code)
                val captured = backend.lastRequest!!
                assertEquals(1, captured.visionImages.size)
                assertEquals(1, captured.visionImages[0].width)
                assertEquals(1, captured.visionImages[0].height)
                assertEquals(FrameMemoryHelper.FORMAT_PNG, captured.visionImages[0].format)
            }

            // Responses API input_image also gated & decoded
            val responsesBody = """
                {
                  "model": "gemma-3-vision.gguf",
                  "input": [{
                    "role": "user",
                    "content": [
                      {"type": "input_text", "text": "Describe"},
                      {"type": "input_image", "image_url": "$dataUri"}
                    ]
                  }]
                }
            """.trimIndent()
            val respReqDenied = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/responses")
                .header("Authorization", "Bearer $textOnlyKey")
                .post(responsesBody.toRequestBody(jsonMedia))
                .build()
            http.newCall(respReqDenied).execute().use { resp ->
                assertEquals(403, resp.code)
            }

            val respReqOk = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/responses")
                .header("Authorization", "Bearer $visionKey")
                .post(responsesBody.toRequestBody(jsonMedia))
                .build()
            http.newCall(respReqOk).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals(1, backend.lastRequest!!.visionImages.size)
            }
        } finally {
            server.stop()
        }
    }
}
