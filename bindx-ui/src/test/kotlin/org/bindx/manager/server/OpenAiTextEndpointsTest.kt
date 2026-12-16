package org.bindx.manager.server

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.bindx.client.InferenceEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiTextEndpointsTest {

    private class FakeBackend(
        private val models: List<LocalApiModelEntry> = listOf(
            LocalApiModelEntry("gemma-3-4b.gguf", "bindx-local", "TEXT_LLM", isCloud = false),
            LocalApiModelEntry("sd-1.5-qnn", "bindx-local", "TEXT_TO_IMAGE", isCloud = false),
            LocalApiModelEntry("webapi://openai/gpt-4o", "OpenAI", "TEXT_LLM", isCloud = true),
        ),
        private val tokenStream: List<InferenceEvent> = listOf(
            InferenceEvent.Token("<think>Let me think.</think>"),
            InferenceEvent.Token("Hello "),
            InferenceEvent.Token("world!"),
            InferenceEvent.Complete("stop", promptTokens = 12, completionTokens = 6),
        ),
    ) : LocalApiBackend {
        val lastRequests = mutableListOf<LocalApiTextRequest>()
        val cancelledIds = mutableListOf<String>()

        override suspend fun listModels(
            grantedModalities: Set<String>,
            allowUpstreamWebApiProxy: Boolean,
        ): List<LocalApiModelEntry> {
            val normalized = grantedModalities.map { LocalApiClientStore.normalizeModalityAlias(it) }.toSet()
            return models.filter {
                (allowUpstreamWebApiProxy || !it.isCloud) &&
                    LocalApiClientStore.normalizeModalityAlias(it.modality) in normalized
            }
        }

        override fun streamText(request: LocalApiTextRequest): Flow<InferenceEvent> {
            lastRequests.add(request)
            return flow {
                for (ev in tokenStream) emit(ev)
            }
        }

        override fun cancel(requestId: String) {
            cancelledIds.add(requestId)
        }
    }

    @Test
    fun `GET v1 models excludes external Web API models by default and includes when opt-in proxy enabled`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val key = store.createClient("Open WebUI", listOf("TEXT_LLM")).apiKey
        val backend = FakeBackend()
        var allowProxy = false

        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "inst-models",
            router = OpenAiRouter(store, backend, allowUpstreamWebApiProxyProvider = { allowProxy }),
        )
        server.start()
        try {
            val http = OkHttpClient()
            val req = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/models")
                .header("Authorization", "Bearer $key")
                .get()
                .build()

            // Default: proxy OFF -> only local model returned
            http.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
                val json = JSONObject(resp.body!!.string())
                assertEquals("list", json.getString("object"))
                assertEquals(1, json.getJSONArray("data").length())
                assertEquals("gemma-3-4b.gguf", json.getJSONArray("data").getJSONObject(0).getString("id"))
            }

            // Opt-in proxy ON -> both local and cloud returned
            allowProxy = true
            http.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
                val json = JSONObject(resp.body!!.string())
                assertEquals(2, json.getJSONArray("data").length())
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `POST v1 chat completions supports non-streaming JSON and streaming SSE with reasoning`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val key = store.createClient("Continue", listOf("TEXT_LLM")).apiKey
        val backend = FakeBackend()

        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "inst-chat",
            router = OpenAiRouter(store, backend, allowUpstreamWebApiProxyProvider = { false }),
        )
        server.start()
        try {
            val http = OkHttpClient()
            val jsonMedia = "application/json".toMediaType()

            // Non-streaming
            val nonStreamBody = """
                {
                  "model": "gemma-3-4b.gguf",
                  "messages": [{"role": "user", "content": "Hi"}],
                  "temperature": 0.4,
                  "max_tokens": 128,
                  "stream": false
                }
            """.trimIndent()
            val req1 = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/chat/completions")
                .header("Authorization", "Bearer $key")
                .post(nonStreamBody.toRequestBody(jsonMedia))
                .build()
            http.newCall(req1).execute().use { resp ->
                assertEquals(200, resp.code)
                val obj = JSONObject(resp.body!!.string())
                assertEquals("chat.completion", obj.getString("object"))
                val msg = obj.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                assertEquals("Hello world!", msg.getString("content"))
                assertEquals("Let me think.", msg.getString("reasoning_content"))
                assertEquals(18, obj.getJSONObject("usage").getInt("total_tokens"))
            }

            // Streaming SSE
            val streamBody = """
                {
                  "model": "gemma-3-4b.gguf",
                  "messages": [{"role": "user", "content": "Hi"}],
                  "stream": true
                }
            """.trimIndent()
            val req2 = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/chat/completions")
                .header("Authorization", "Bearer $key")
                .post(streamBody.toRequestBody(jsonMedia))
                .build()
            http.newCall(req2).execute().use { resp ->
                assertEquals(200, resp.code)
                assertTrue(resp.header("Content-Type").orEmpty().startsWith("text/event-stream"))
                val sse = resp.body!!.string()
                assertTrue(sse.contains(""""reasoning_content":"Let me think.""""))
                assertTrue(sse.contains(""""content":"Hello """"))
                assertTrue(sse.contains(""""content":"world!""""))
                assertTrue(sse.contains("data: [DONE]"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `POST v1 responses supports non-streaming JSON and streaming SSE`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val key = store.createClient("ResponsesApp", listOf("TEXT_LLM")).apiKey
        val backend = FakeBackend()

        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "inst-resp",
            router = OpenAiRouter(store, backend, allowUpstreamWebApiProxyProvider = { false }),
        )
        server.start()
        try {
            val http = OkHttpClient()
            val jsonMedia = "application/json".toMediaType()

            // Non-streaming
            val body = """
                {
                  "model": "gemma-3-4b.gguf",
                  "instructions": "Be brief.",
                  "input": "Say hello",
                  "max_output_tokens": 64,
                  "reasoning": {"effort": "low"},
                  "stream": false
                }
            """.trimIndent()
            val req = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/responses")
                .header("Authorization", "Bearer $key")
                .post(body.toRequestBody(jsonMedia))
                .build()
            http.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
                val obj = JSONObject(resp.body!!.string())
                assertEquals("response", obj.getString("object"))
                assertEquals("Hello world!", obj.getString("output_text"))
                assertEquals(12, obj.getJSONObject("usage").getInt("input_tokens"))
            }

            // Streaming SSE
            val streamBody = """
                {
                  "model": "gemma-3-4b.gguf",
                  "input": "Say hello",
                  "stream": true
                }
            """.trimIndent()
            val streamReq = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/responses")
                .header("Authorization", "Bearer $key")
                .post(streamBody.toRequestBody(jsonMedia))
                .build()
            http.newCall(streamReq).execute().use { resp ->
                assertEquals(200, resp.code)
                val sse = resp.body!!.string()
                assertTrue(sse.contains("event: response.output_text.delta"))
                assertTrue(sse.contains("event: response.completed"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `returns 400 context_length_exceeded when prompt exceeds model contextWindow`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val key = store.createClient("Hermes", listOf("TEXT_LLM")).apiKey
        val backend = FakeBackend(
            models = listOf(
                LocalApiModelEntry("small-ctx-model.gguf", "bindx-local", "TEXT_LLM", isCloud = false, contextWindow = 100),
            ),
        )

        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "inst-ctx",
            router = OpenAiRouter(store, backend, allowUpstreamWebApiProxyProvider = { false }),
        )
        server.start()
        try {
            val http = OkHttpClient()
            val hugePrompt = "word ".repeat(300) // ~1500 chars (~428 est tokens > 100 n_ctx)
            val body = """
                {
                  "model": "small-ctx-model.gguf",
                  "messages": [{"role": "user", "content": "$hugePrompt"}]
                }
            """.trimIndent()
            val req = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/chat/completions")
                .header("Authorization", "Bearer $key")
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                assertEquals(400, resp.code)
                val errBody = resp.body!!.string()
                assertTrue(errBody.contains("context_length_exceeded"))
                assertTrue(errBody.contains("100 tokens"))
                assertTrue(errBody.contains("BindX -> Models -> Tuning"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `normalizes paths with or without v1 prefix and double v1`() {
        assertEquals("/v1/models", OpenAiRouter.normalizeApiPath("/models"))
        assertEquals("/v1/models", OpenAiRouter.normalizeApiPath("/v1/models/"))
        assertEquals("/v1/props", OpenAiRouter.normalizeApiPath("/props"))
        assertEquals("/v1/props", OpenAiRouter.normalizeApiPath("/v1/props"))
        assertEquals("/v1/chat/completions", OpenAiRouter.normalizeApiPath("/chat/completions"))
        assertEquals("/v1/chat/completions", OpenAiRouter.normalizeApiPath("/v1/v1/chat/completions"))
        assertEquals("/v1/responses", OpenAiRouter.normalizeApiPath("/responses"))
        assertEquals("/v1/audio/transcriptions", OpenAiRouter.normalizeApiPath("/audio/transcriptions"))
        assertEquals("/v1/audio/speech", OpenAiRouter.normalizeApiPath("/audio/speech"))
        assertEquals("/v1/images/generations", OpenAiRouter.normalizeApiPath("/images/generations"))
    }
}
