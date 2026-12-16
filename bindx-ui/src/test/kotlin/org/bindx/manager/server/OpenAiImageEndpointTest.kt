package org.bindx.manager.server

import java.util.Base64
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.bindx.client.InferenceEvent
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiImageEndpointTest {

    private val fakePngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    )

    private class FakeImageBackend(
        private val png: ByteArray,
    ) : LocalApiBackend {
        var lastRequest: LocalApiImageRequest? = null

        override suspend fun listModels(
            grantedModalities: Set<String>,
            allowUpstreamWebApiProxy: Boolean,
        ): List<LocalApiModelEntry> = emptyList()

        override fun streamText(request: LocalApiTextRequest): Flow<InferenceEvent> = emptyFlow()

        override suspend fun generateImages(request: LocalApiImageRequest): LocalApiImageResult {
            lastRequest = request
            return LocalApiImageResult(List(request.count) { png })
        }

        override fun cancel(requestId: String) = Unit
    }

    @Test
    fun `POST v1 images generations gates on TEXT_TO_IMAGE and returns b64_json envelope`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val noImgKey = store.createClient("TextOnly", listOf("TEXT_LLM")).apiKey
        val imgKey = store.createClient("ImageClient", listOf("TEXT_TO_IMAGE")).apiKey
        val backend = FakeImageBackend(fakePngBytes)

        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "inst-img",
            router = OpenAiRouter(store, backend, allowUpstreamWebApiProxyProvider = { false }),
        )
        server.start()
        try {
            val http = OkHttpClient()
            val jsonMedia = "application/json".toMediaType()
            val body = """
                {
                  "model": "sd-1.5-qnn",
                  "prompt": "A neon mountain sunrise",
                  "negative_prompt": "blurry, watermark",
                  "steps": 24,
                  "cfg_scale": 7.5,
                  "seed": 4242,
                  "size": "512x512",
                  "n": 2,
                  "response_format": "b64_json"
                }
            """.trimIndent()

            // Ungranted client -> 403
            val reqDenied = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/images/generations")
                .header("Authorization", "Bearer $noImgKey")
                .post(body.toRequestBody(jsonMedia))
                .build()
            http.newCall(reqDenied).execute().use { resp ->
                assertEquals(403, resp.code)
            }

            // Authorized client -> 200 with 2 b64_json entries
            val reqOk = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/images/generations")
                .header("Authorization", "Bearer $imgKey")
                .post(body.toRequestBody(jsonMedia))
                .build()
            http.newCall(reqOk).execute().use { resp ->
                assertEquals(200, resp.code)
                val obj = JSONObject(resp.body!!.string())
                assertTrue(obj.getLong("created") > 0L)
                val data = obj.getJSONArray("data")
                assertEquals(2, data.length())
                val decoded = Base64.getDecoder().decode(data.getJSONObject(0).getString("b64_json"))
                assertArrayEquals(fakePngBytes, decoded)
                assertEquals("A neon mountain sunrise", backend.lastRequest!!.prompt)
                assertEquals("blurry, watermark", backend.lastRequest!!.negativePrompt)
                assertEquals(24, backend.lastRequest!!.steps)
                assertEquals(7.5f, backend.lastRequest!!.cfgScale, 0.001f)
                assertEquals(4242L, backend.lastRequest!!.seed)
                assertEquals("512x512", backend.lastRequest!!.size)
            }
        } finally {
            server.stop()
        }
    }
}
