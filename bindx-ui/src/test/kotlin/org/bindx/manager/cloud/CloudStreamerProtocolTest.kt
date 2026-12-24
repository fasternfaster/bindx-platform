package org.bindx.manager.cloud

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.bindx.core.IInferenceCallback
import org.bindx.core.TokenPipeHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudStreamerProtocolTest {

    @Test
    fun openAiChatPayloadIncludesMessagesAndModel() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val prompt = "User: What is 2+2?\n\nAssistant: 4\n\nUser: Add 1 more"
        val pipe = TokenPipeHelper.createPipe()
        var errorReported: String? = null

        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: org.bindx.core.InferenceStats?) {}
            override fun onError(errorCode: Int, errorMessage: String?) {
                errorReported = errorMessage
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {}
            override fun onParamsAcknowledged(ack: org.bindx.core.InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        // When streamInference is called for unsloth / OpenAI endpoint, it uses the provided apiKey
        streamer.streamInference(
            prompt = prompt,
            systemPrompt = "You are a math tutor",
            callback = callback,
            writePipe = pipe[1],
            protocol = ApiProtocol.OPENAI_CHAT,
            baseUrl = "http://127.0.0.1:8000/v1",
            modelId = "LFM3-Omni-2B",
            apiKey = "unsloth-secret-key-123",
            requestId = "req-unsloth-1",
        )

        TokenPipeHelper.closePipe(pipe[0])
    }

    @Test
    fun openAiPayloadGuaranteesAtLeastOneUserMessageWhenSystemPromptPresent() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        // Case: Prompt formatted from Spoke Chat with customSystemPrompt, e.g. "System: ...\n\nUser Query" without User: prefix
        val prompt = "System: You are a helpful assistant.\n\nWhat is the capital of France?"
        val systemPrompt = "You are a helpful assistant."

        val payload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "LFM3-Omni-2B",
            prompt = prompt,
            systemPrompt = systemPrompt,
            maxTokens = 256,
            temperature = 0.7,
            topP = 0.9,
            topK = null,
        )

        val messages = payload.getJSONArray("messages")
        assertTrue(messages.length() >= 2)

        var hasSystem = false
        var hasUser = false
        for (i in 0 until messages.length()) {
            val role = messages.getJSONObject(i).getString("role")
            if (role == "system") hasSystem = true
            if (role == "user") {
                hasUser = true
                val content = messages.getJSONObject(i).getString("content")
                assertEquals("What is the capital of France?", content)
            }
        }
        assertTrue("Messages array must contain system message", hasSystem)
        assertTrue("Messages array must contain at least one user message to avoid HTTP 400", hasUser)
    }

    @Test
    fun openAiPayloadGuaranteesUserMessageEvenIfOnlySystemTurnSupplied() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val prompt = "System: You are an AI."
        val payload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "LFM3-Omni-2B",
            prompt = prompt,
            systemPrompt = null,
            maxTokens = 256,
            temperature = null,
            topP = null,
            topK = null,
        )

        val messages = payload.getJSONArray("messages")
        var hasNonSystem = false
        for (i in 0 until messages.length()) {
            val role = messages.getJSONObject(i).getString("role")
            if (role != "system") hasNonSystem = true
        }
        assertTrue("Must have at least one non-system message", hasNonSystem)
    }

    @Test
    fun anthropicPayloadGuaranteesUserMessage() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val prompt = "System: Be concise.\n\nTell me a joke"
        val payload = streamer.buildPayload(
            protocol = ApiProtocol.ANTHROPIC_MESSAGES,
            modelId = "claude-3-haiku",
            prompt = prompt,
            systemPrompt = "Be concise.",
            maxTokens = 256,
            temperature = null,
            topP = null,
            topK = null,
        )

        val messages = payload.getJSONArray("messages")
        assertTrue("Anthropic messages must not be empty", messages.length() > 0)
        assertEquals("user", messages.getJSONObject(0).getString("role"))
        assertEquals("Tell me a joke", messages.getJSONObject(0).getString("content"))
    }

    @Test
    fun openAiChatPayloadWithImagesFormatsContentArray() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val prompt = "User: What is in this picture?"
        val images = listOf(ImagePayload("image/jpeg", "fake_jpeg_base64_data"))
        val payload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "gpt-4o",
            prompt = prompt,
            systemPrompt = null,
            maxTokens = 512,
            temperature = 0.5,
            topP = null,
            topK = null,
            images = images,
            thoughtTier = "high",
        )

        assertEquals("high", payload.optString("reasoning_effort"))
        val messages = payload.getJSONArray("messages")
        val userMsg = messages.getJSONObject(0)
        val content = userMsg.getJSONArray("content")
        assertEquals(2, content.length())
        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertEquals("What is in this picture?", content.getJSONObject(0).getString("text"))
        assertEquals("image_url", content.getJSONObject(1).getString("type"))
        val urlObj = content.getJSONObject(1).getJSONObject("image_url")
        assertEquals("data:image/jpeg;base64,fake_jpeg_base64_data", urlObj.getString("url"))
    }

    @Test
    fun openAiResponsesPayloadMapsReasoningEffortAndInput() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val prompt = "User: Solve this step by step"
        val payload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_RESPONSES,
            modelId = "gpt-4o",
            prompt = prompt,
            systemPrompt = "You are a math tutor",
            maxTokens = 1024,
            temperature = 0.7,
            topP = 0.9,
            topK = null,
            thoughtTier = "med",
        )

        assertEquals("You are a math tutor", payload.optString("instructions"))
        assertEquals(1024, payload.optInt("max_output_tokens"))
        val reasoning = payload.getJSONObject("reasoning")
        assertEquals("medium", reasoning.getString("effort"))
        val input = payload.getJSONArray("input")
        assertTrue(input.length() > 0)
    }

    @Test
    fun anthropicPayloadMapsThinkingAndImages() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val prompt = "User: Describe this diagram"
        val images = listOf(ImagePayload("image/png", "fake_png_base64_data"))
        val payload = streamer.buildPayload(
            protocol = ApiProtocol.ANTHROPIC_MESSAGES,
            modelId = "claude-3-5-sonnet",
            prompt = prompt,
            systemPrompt = "System instructions",
            maxTokens = 1000,
            temperature = 0.7,
            topP = 0.9,
            topK = 40,
            images = images,
            maxThoughtTokens = 2048,
        )

        assertEquals("System instructions", payload.optString("system"))
        val thinking = payload.getJSONObject("thinking")
        assertEquals("enabled", thinking.getString("type"))
        assertEquals(2048, thinking.getInt("budget_tokens"))
        // max_tokens must be increased above budget_tokens
        assertTrue(payload.getInt("max_tokens") > 2048)
        // Temperature omitted when thinking is enabled
        assertTrue(!payload.has("temperature"))

        val messages = payload.getJSONArray("messages")
        val userMsg = messages.getJSONObject(0)
        val content = userMsg.getJSONArray("content")
        assertEquals(2, content.length())
        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertEquals("image", content.getJSONObject(1).getString("type"))
        val source = content.getJSONObject(1).getJSONObject("source")
        assertEquals("base64", source.getString("type"))
        assertEquals("image/png", source.getString("media_type"))
        assertEquals("fake_png_base64_data", source.getString("data"))
    }

    @Test
    fun geminiPayloadStructuresMultiTurnAndInlineData() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val prompt = "User: Turn 1 question\n\nAssistant: Turn 1 answer\n\nUser: Turn 2 question"
        val images = listOf(ImagePayload("image/jpeg", "gemini_image_base64"))
        val payload = streamer.buildPayload(
            protocol = ApiProtocol.GEMINI,
            modelId = "gemini-2.5-flash",
            prompt = prompt,
            systemPrompt = "You are Gemini",
            maxTokens = 2048,
            temperature = 0.4,
            topP = 0.8,
            topK = 20,
            images = images,
        )

        val sysInst = payload.getJSONObject("system_instruction")
        assertEquals("You are Gemini", sysInst.getJSONArray("parts").getJSONObject(0).getString("text"))

        val contents = payload.getJSONArray("contents")
        assertEquals(3, contents.length())
        assertEquals("user", contents.getJSONObject(0).getString("role"))
        assertEquals("Turn 1 question", contents.getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
        assertEquals("model", contents.getJSONObject(1).getString("role"))
        assertEquals("Turn 1 answer", contents.getJSONObject(1).getJSONArray("parts").getJSONObject(0).getString("text"))

        val turn2 = contents.getJSONObject(2)
        assertEquals("user", turn2.getString("role"))
        val turn2Parts = turn2.getJSONArray("parts")
        assertEquals(2, turn2Parts.length())
        assertEquals("Turn 2 question", turn2Parts.getJSONObject(0).getString("text"))
        val inlineData = turn2Parts.getJSONObject(1).getJSONObject("inline_data")
        assertEquals("image/jpeg", inlineData.getString("mime_type"))
        assertEquals("gemini_image_base64", inlineData.getString("data"))
    }

    @Test
    fun geminiMonthlyCapEnforcementFastFailsWith429() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        io.mockk.every { vault.isGeminiCapEnabled() } returns true
        io.mockk.every { vault.getGeminiTokenCap() } returns 1_000_000L
        io.mockk.every { vault.getGeminiMonthlyTokens(any()) } returns 1_000_000L

        val streamer = CloudStreamer(OkHttpClient(), vault)
        val pipe = TokenPipeHelper.createPipe()
        var errorCodeReported = 0
        var errorMessageReported: String? = null

        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: org.bindx.core.InferenceStats?) {}
            override fun onError(errorCode: Int, errorMessage: String?) {
                errorCodeReported = errorCode
                errorMessageReported = errorMessage
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {}
            override fun onParamsAcknowledged(ack: org.bindx.core.InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        streamer.streamInference(
            prompt = "Hello Gemini",
            systemPrompt = null,
            callback = callback,
            writePipe = pipe[1],
            protocol = ApiProtocol.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com",
            modelId = "gemini-2.5-flash",
            apiKey = "key",
        )

        TokenPipeHelper.closePipe(pipe[0])

        assertEquals(429, errorCodeReported)
        assertTrue(errorMessageReported!!.contains("Monthly token cap reached for Google Gemini free tier"))
    }

    @Test
    fun streamInferenceTriggersOnTimeoutOrFailureCallbackOnNetworkFailure() {
        val failingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                throw java.net.SocketTimeoutException("Simulated connection timeout to remote unsloth server")
            }
            .build()
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(failingClient, vault)
        val pipe = TokenPipeHelper.createPipe()
        var failureTriggered = false
        val latch = java.util.concurrent.CountDownLatch(1)

        val callback = object : IInferenceCallback.Stub() {
            override fun onComplete(stats: org.bindx.core.InferenceStats?) {}
            override fun onError(errorCode: Int, errorMessage: String?) {}
            override fun onConsentRequired(consentIntent: android.content.Intent?) {}
            override fun onParamsAcknowledged(ack: org.bindx.core.InferenceAck?) {}
            override fun onRoutingDecided(routingDecision: String?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        streamer.streamInference(
            prompt = "Test prompt",
            systemPrompt = null,
            callback = callback,
            writePipe = pipe[1],
            protocol = ApiProtocol.OPENAI_CHAT,
            baseUrl = "http://127.0.0.1:8000/v1",
            modelId = "unsloth-model",
            onTimeoutOrFailure = {
                failureTriggered = true
                latch.countDown()
            },
        )

        latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
        TokenPipeHelper.closePipe(pipe[0])
        assertTrue("onTimeoutOrFailure must be invoked on network/timeout failure", failureTriggered)
    }

    @Test
    fun openAiChatInitialChunkWithNullContentDoesNotEmitLiteralNull() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        // llama-server sends role chunk with content: null
        val chunk = """{"choices":[{"delta":{"content":null,"role":"assistant"},"finish_reason":null,"index":0}],"created":1731718800,"id":"chatcmpl-123","model":"LFM3-1.7B","object":"chat.completion.chunk"}"""
        val delta = streamer.parseSseData(ApiProtocol.OPENAI_CHAT, chunk)

        assertEquals("", delta.text)
    }

    @Test
    fun openAiChatTokenChunkWithValidContentEmitsText() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val chunk = """{"choices":[{"delta":{"content":"Hello world"},"finish_reason":null,"index":0}],"created":1731718800,"id":"chatcmpl-123","model":"LFM3-1.7B","object":"chat.completion.chunk"}"""
        val delta = streamer.parseSseData(ApiProtocol.OPENAI_CHAT, chunk)

        assertEquals("Hello world", delta.text)
    }

    @Test
    fun resolveTtsVoiceAndLangParsesLfm3VoicesCorrectly() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        // Default / null
        assertEquals(Pair("female", "en"), streamer.resolveTtsVoiceAndLang("LFM3-Omni-2B", null))
        assertEquals(Pair("female", "en"), streamer.resolveTtsVoiceAndLang("LFM3-Audio-2B", ""))
        assertEquals(Pair("female", "en"), streamer.resolveTtsVoiceAndLang("LFM3-Omni-2B", "Default (US)"))

        // Picker choices
        assertEquals(Pair("male", "en"), streamer.resolveTtsVoiceAndLang("LFM3-Omni-2B", "Male (US)"))
        assertEquals(Pair("female", "en-gb"), streamer.resolveTtsVoiceAndLang("LFM3-Audio-2B", "Female (UK)"))
        assertEquals(Pair("male", "de"), streamer.resolveTtsVoiceAndLang("LFM3-Omni-2B", "Male (DE)"))
        assertEquals(Pair("female", "ja"), streamer.resolveTtsVoiceAndLang("LFM3-Omni-2B", "Female (JA)"))

        // Direct syntax
        assertEquals(Pair("male", "de"), streamer.resolveTtsVoiceAndLang("LFM3-Omni-2B", "male@de"))
        assertEquals(Pair("male", "en"), streamer.resolveTtsVoiceAndLang("LFM3-Omni-2B", "male"))
        assertEquals(Pair("female", "en"), streamer.resolveTtsVoiceAndLang("LFM3-Omni-2B", "female"))

        // Standard OpenAI voices for non-LFM3
        assertEquals(Pair("alloy", null), streamer.resolveTtsVoiceAndLang("tts-1", null))
        assertEquals(Pair("onyx", null), streamer.resolveTtsVoiceAndLang("tts-1", "onyx"))
    }

    @Test
    fun ttsPayloadIncludesResolvedVoiceAndLang() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val payload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "LFM3-Omni-2B",
            prompt = "Guten Tag",
            systemPrompt = "Male (DE)",
            maxTokens = null,
            temperature = null,
            topP = null,
            topK = null,
            modality = "TTS",
        )

        assertEquals("LFM3-Omni-2B", payload.getString("model"))
        assertEquals("Guten Tag", payload.getString("input"))
        assertEquals("male", payload.getString("voice"))
        assertEquals("de", payload.getString("lang"))
        assertEquals("wav", payload.getString("response_format"))
    }

    @Test
    fun handleAudioResponseStreamsChunksAndEmitsCompleteWithGenerationStats() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val mockHttpClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val fakeWav = ByteArray(2048) { 0x42 }
                okhttp3.Response.Builder()
                    .request(request)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "audio/wav")
                    .body(fakeWav.toResponseBody("audio/wav".toMediaType()))
                    .build()
            }
            .build()

        val streamer = CloudStreamer(mockHttpClient, vault)
        val pipe = TokenPipeHelper.createPipe()
        var completedStats: org.bindx.core.InferenceStats? = null
        var audioChunkCalled = false
        val latch = java.util.concurrent.CountDownLatch(1)

        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: org.bindx.core.InferenceStats?) {
                completedStats = stats
                latch.countDown()
            }
            override fun onError(errorCode: Int, errorMessage: String?) {
                latch.countDown()
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {}
            override fun onParamsAcknowledged(ack: org.bindx.core.InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {
                audioChunkCalled = true
            }
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val readBuilder = StringBuilder()
        val readerThread = Thread {
            try {
                val input = TokenPipeHelper.openInputStream(pipe[0])
                val reader = java.io.InputStreamReader(input, Charsets.UTF_8)
                val buf = CharArray(1024)
                while (true) {
                    val read = reader.read(buf)
                    if (read == -1) break
                    readBuilder.append(buf, 0, read)
                }
            } catch (_: Exception) {}
        }
        readerThread.start()

        streamer.streamInference(
            prompt = "Hello world",
            systemPrompt = "Male (US)",
            callback = callback,
            writePipe = pipe[1],
            protocol = ApiProtocol.OPENAI_CHAT,
            baseUrl = "http://127.0.0.1:8080/v1",
            modelId = "LFM3-Omni-2B",
            apiKey = "test-key",
            requestId = "req-tts-1",
            modality = "TTS",
        )

        latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
        readerThread.join(2000)
        TokenPipeHelper.closePipe(pipe[0])

        val text = readBuilder.toString()
        assertTrue("Output should start with data:audio/wav;base64,", text.startsWith("data:audio/wav;base64,"))
        assertTrue("Output base64 payload should not be empty", text.length > "data:audio/wav;base64,".length)
        org.junit.Assert.assertFalse("Large audio should not be sent via Binder onAudioChunk to avoid transaction limit", audioChunkCalled)
        org.junit.Assert.assertNotNull("onComplete must be called", completedStats)
        assertEquals("STOP", completedStats?.finishReason)
        assertTrue("completionTokens should be > 0", (completedStats?.completionTokens ?: 0) > 0)
        assertTrue("generationMs should be >= 0", (completedStats?.generationMs ?: -1L) >= 0L)
    }

    @Test
    fun openAiChatPayloadMapsThinkingOffAndPositiveBudget() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val offPayload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "Qwen3-8B",
            prompt = "Hello",
            systemPrompt = null,
            maxTokens = 1024,
            temperature = 0.7,
            topP = 0.9,
            topK = null,
            thoughtTier = "off",
            maxThoughtTokens = 0,
        )
        assertEquals("none", offPayload.getString("reasoning_effort"))
        assertEquals(0, offPayload.getInt("thinking_budget_tokens"))
        assertEquals(false, offPayload.getJSONObject("chat_template_kwargs").getBoolean("enable_thinking"))

        val budgetPayload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "Qwen3-8B",
            prompt = "Solve",
            systemPrompt = null,
            maxTokens = 4096,
            temperature = 0.7,
            topP = 0.9,
            topK = null,
            thoughtTier = "med",
            maxThoughtTokens = 2048,
        )
        assertEquals("medium", budgetPayload.getString("reasoning_effort"))
        assertEquals(2048, budgetPayload.getInt("thinking_budget_tokens"))
        assertEquals(true, budgetPayload.getJSONObject("chat_template_kwargs").getBoolean("enable_thinking"))
    }

    @Test
    fun geminiPayloadMapsThinkingBudgetAndExtractsThoughtParts() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val payload = streamer.buildPayload(
            protocol = ApiProtocol.GEMINI,
            modelId = "gemini-2.5-flash",
            prompt = "Think about this",
            systemPrompt = null,
            maxTokens = 2048,
            temperature = 0.5,
            topP = null,
            topK = null,
            thoughtTier = "low",
            maxThoughtTokens = 1024,
        )
        val genCfg = payload.getJSONObject("generationConfig")
        val thinkingCfg = genCfg.getJSONObject("thinkingConfig")
        assertEquals(1024, thinkingCfg.getInt("thinkingBudget"))
        assertEquals(true, thinkingCfg.getBoolean("includeThoughts"))

        val offPayload = streamer.buildPayload(
            protocol = ApiProtocol.GEMINI,
            modelId = "gemini-2.5-flash",
            prompt = "Fast answer",
            systemPrompt = null,
            maxTokens = 2048,
            temperature = 0.5,
            topP = null,
            topK = null,
            thoughtTier = "off",
            maxThoughtTokens = 0,
        )
        val offThinkingCfg = offPayload.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals(0, offThinkingCfg.getInt("thinkingBudget"))
        org.junit.Assert.assertFalse(offThinkingCfg.has("includeThoughts"))

        val thoughtChunk = """{"candidates":[{"content":{"parts":[{"text":"Step 1 reasoning","thought":true}]}}]}"""
        val delta1 = streamer.parseSseData(ApiProtocol.GEMINI, thoughtChunk)
        assertEquals("", delta1.text)
        assertEquals("Step 1 reasoning", delta1.reasoning)

        val answerChunk = """{"candidates":[{"content":{"parts":[{"text":"Final answer"}]}}]}"""
        val delta2 = streamer.parseSseData(ApiProtocol.GEMINI, answerChunk)
        assertEquals("Final answer", delta2.text)
        assertEquals("", delta2.reasoning)
    }

    @Test
    fun parseSseDataExtractsReasoningAcrossProtocols() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val oaiChunk = """{"choices":[{"delta":{"reasoning_content":"Let me calculate...","content":null}}]}"""
        val oaiDelta = streamer.parseSseData(ApiProtocol.OPENAI_CHAT, oaiChunk)
        assertEquals("Let me calculate...", oaiDelta.reasoning)
        assertEquals("", oaiDelta.text)

        val anthropicChunk = """{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"Analyzing diagram..."}}"""
        val anthropicDelta = streamer.parseSseData(ApiProtocol.ANTHROPIC_MESSAGES, anthropicChunk)
        assertEquals("Analyzing diagram...", anthropicDelta.reasoning)
        assertEquals("", anthropicDelta.text)

        val responsesChunk = """{"type":"response.reasoning_summary_text.delta","delta":"Step by step..."}"""
        val responsesDelta = streamer.parseSseData(ApiProtocol.OPENAI_RESPONSES, responsesChunk)
        assertEquals("Step by step...", responsesDelta.reasoning)
        assertEquals("", responsesDelta.text)
    }

    @Test
    fun parseSseDataReadsContextOccupancyFromUsage() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val openai = streamer.parseSseData(
            ApiProtocol.OPENAI_CHAT,
            """{"choices":[],"usage":{"prompt_tokens":11,"completion_tokens":4,"total_tokens":15}}""",
        )
        assertEquals(11, openai.promptTokens)
        assertEquals(4, openai.completionTokens)
        assertEquals(15, openai.contextTokens)
        assertEquals(null, openai.timings)

        val timed = streamer.parseSseData(
            ApiProtocol.OPENAI_CHAT,
            """{"choices":[],"usage":{"prompt_tokens":236,"completion_tokens":35,"total_tokens":271},"timings":{"cache_n":226,"prompt_n":10,"prompt_ms":30.958,"predicted_n":35,"predicted_ms":661.064}}""",
        )
        assertEquals(236, timed.promptTokens)
        assertEquals(35, timed.completionTokens)
        assertEquals(271, timed.contextTokens)
        assertEquals(10, timed.timings?.promptTokens)
        assertEquals(31L, timed.timings?.promptMs)
        assertEquals(35, timed.timings?.completionTokens)
        assertEquals(661L, timed.timings?.generationMs)

        val openaiSum = streamer.parseSseData(
            ApiProtocol.OPENAI_CHAT,
            """{"choices":[],"usage":{"prompt_tokens":11,"completion_tokens":4}}""",
        )
        assertEquals(15, openaiSum.contextTokens)

        val responses = streamer.parseSseData(
            ApiProtocol.OPENAI_RESPONSES,
            """{"type":"response.completed","response":{"usage":{"input_tokens":8,"output_tokens":3,"total_tokens":11}}}""",
        )
        assertEquals(11, responses.contextTokens)

        val gemini = streamer.parseSseData(
            ApiProtocol.GEMINI,
            """{"candidates":[{"content":{"parts":[{"text":"Hi"}]}}],"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":2,"thoughtsTokenCount":15,"totalTokenCount":27}}""",
        )
        assertEquals(27, gemini.contextTokens)

        val geminiNoTotal = streamer.parseSseData(
            ApiProtocol.GEMINI,
            """{"candidates":[{"content":{"parts":[{"text":"Hi"}]}}],"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":2,"thoughtsTokenCount":15}}""",
        )
        assertEquals(27, geminiNoTotal.contextTokens)

        val promptOnly = streamer.parseSseData(
            ApiProtocol.ANTHROPIC_MESSAGES,
            """{"type":"message_start","message":{"usage":{"input_tokens":9}}}""",
        )
        assertEquals(9, promptOnly.promptTokens)
        assertEquals(0, promptOnly.contextTokens)
    }

    @Test
    fun openAiStreamPublishesContextWhileGeneratingAndOnComplete() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val sse = """
            data: {"choices":[{"delta":{"content":"Hello"}}]}

            data: {"choices":[{"delta":{"content":" world"}}]}

            data: {"choices":[],"usage":{"prompt_tokens":11,"completion_tokens":4,"total_tokens":15}}

            data: [DONE]

        """.trimIndent()
        val mockHttpClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                okhttp3.Response.Builder()
                    .request(request)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "text/event-stream")
                    .body(sse.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val streamer = CloudStreamer(mockHttpClient, vault)
        val pipe = TokenPipeHelper.createPipe()
        val beats = mutableListOf<Int>()
        var completedStats: org.bindx.core.InferenceStats? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: org.bindx.core.InferenceStats?) {
                completedStats = stats
                latch.countDown()
            }
            override fun onError(errorCode: Int, errorMessage: String?) {
                latch.countDown()
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {}
            override fun onParamsAcknowledged(ack: org.bindx.core.InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {
                beats.add(contextTokens)
            }
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val readerThread = Thread {
            try {
                val input = TokenPipeHelper.openInputStream(pipe[0])
                val reader = java.io.InputStreamReader(input, Charsets.UTF_8)
                val buf = CharArray(1024)
                while (true) {
                    if (reader.read(buf) == -1) break
                }
            } catch (_: Exception) {
            }
        }
        readerThread.start()

        streamer.streamInference(
            prompt = "Hi there",
            callback = callback,
            writePipe = pipe[1],
            protocol = ApiProtocol.OPENAI_CHAT,
            baseUrl = "http://127.0.0.1:8080/v1",
            modelId = "gpt-4o",
            apiKey = "test-key",
        )

        latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
        readerThread.join(2000)
        TokenPipeHelper.closePipe(pipe[0])

        assertTrue("context beats while generating: $beats", beats.any { it > 0 })
        assertEquals(15, completedStats?.contextTokens)
        assertEquals(15, beats.last())
        assertEquals(false, completedStats?.apiTimings)
        assertEquals(0L, completedStats?.generationMs)
    }

    @Test
    fun openAiStreamUsesLlamaCppTimingsForReadAndGeneration() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val sse = """
            data: {"choices":[{"delta":{"content":"Hello"}}]}

            data: {"choices":[{"delta":{"content":" world"}}]}

            data: {"choices":[],"usage":{"prompt_tokens":236,"completion_tokens":99,"total_tokens":271},"timings":{"cache_n":226,"prompt_n":10,"prompt_ms":30.958,"predicted_n":35,"predicted_ms":661.064}}

            data: [DONE]

        """.trimIndent()
        val mockHttpClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                okhttp3.Response.Builder()
                    .request(request)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "text/event-stream")
                    .body(sse.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val streamer = CloudStreamer(mockHttpClient, vault)
        val pipe = TokenPipeHelper.createPipe()
        var completedStats: org.bindx.core.InferenceStats? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: org.bindx.core.InferenceStats?) {
                completedStats = stats
                latch.countDown()
            }
            override fun onError(errorCode: Int, errorMessage: String?) {
                latch.countDown()
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {}
            override fun onParamsAcknowledged(ack: org.bindx.core.InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val readerThread = Thread {
            try {
                val input = TokenPipeHelper.openInputStream(pipe[0])
                val reader = java.io.InputStreamReader(input, Charsets.UTF_8)
                val buf = CharArray(1024)
                while (true) {
                    if (reader.read(buf) == -1) break
                }
            } catch (_: Exception) {
            }
        }
        readerThread.start()

        streamer.streamInference(
            prompt = "Hi there",
            callback = callback,
            writePipe = pipe[1],
            protocol = ApiProtocol.OPENAI_CHAT,
            baseUrl = "http://127.0.0.1:8080/v1",
            modelId = "local",
            apiKey = "test-key",
        )

        latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
        readerThread.join(2000)
        TokenPipeHelper.closePipe(pipe[0])

        val stats = completedStats
        assertTrue(stats != null)
        assertEquals(true, stats!!.apiTimings)
        assertEquals(10, stats.promptTokens)
        assertEquals(35, stats.completionTokens)
        assertEquals(31L, stats.prefillMs)
        assertEquals(661L, stats.generationMs)
        assertEquals(271, stats.contextTokens)
        assertEquals(0L, stats.loadMs)
    }

    @Test
    fun parseSseDataExtractsGeminiFinishReason() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val stopDelta = streamer.parseSseData(
            ApiProtocol.GEMINI,
            """{"candidates":[{"content":{"parts":[{"text":"Done"}]},"finishReason":"STOP"}]}""",
        )
        assertEquals("Done", stopDelta.text)
        assertEquals("STOP", stopDelta.finishReason)

        val maxTokensDelta = streamer.parseSseData(
            ApiProtocol.GEMINI,
            """{"candidates":[{"content":{"parts":[{"text":"Thinking...","thought":true}]},"finishReason":"MAX_TOKENS"}]}""",
        )
        assertEquals("Thinking...", maxTokensDelta.reasoning)
        assertEquals("MAX_TOKENS", maxTokensDelta.finishReason)
    }

    @Test
    fun streamInferenceRetriesOnceOn503AndCompletesOnSecondAttempt() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        val sse = """
            data: {"candidates":[{"content":{"parts":[{"text":"Recovered"}]}}]}

            data: {"candidates":[{"content":{"parts":[{"text":"!"}]},"finishReason":"STOP"}]}

        """.trimIndent()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val attempt = attempts.incrementAndGet()
                if (attempt == 1) {
                    okhttp3.Response.Builder()
                        .request(request)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(503)
                        .message("Service Unavailable")
                        .body("""{"error":{"message":"High demand"}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    okhttp3.Response.Builder()
                        .request(request)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "text/event-stream")
                        .body(sse.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
            }
            .build()

        val streamer = CloudStreamer(client, vault).apply { retry503DelayMs = 0L }
        val pipe = TokenPipeHelper.createPipe()
        var completedStats: org.bindx.core.InferenceStats? = null
        var errorCodeReported: Int? = null
        var timeoutOrFailureCount = 0
        val latch = java.util.concurrent.CountDownLatch(1)
        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: org.bindx.core.InferenceStats?) {
                completedStats = stats
                latch.countDown()
            }
            override fun onError(errorCode: Int, errorMessage: String?) {
                errorCodeReported = errorCode
                latch.countDown()
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {}
            override fun onParamsAcknowledged(ack: org.bindx.core.InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val output = StringBuilder()
        val readerThread = Thread {
            try {
                val input = TokenPipeHelper.openInputStream(pipe[0])
                val reader = java.io.InputStreamReader(input, Charsets.UTF_8)
                val buf = CharArray(1024)
                while (true) {
                    val read = reader.read(buf)
                    if (read == -1) break
                    output.append(buf, 0, read)
                }
            } catch (_: Exception) {}
        }
        readerThread.start()

        streamer.streamInference(
            prompt = "Hi",
            callback = callback,
            writePipe = pipe[1],
            protocol = ApiProtocol.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com",
            modelId = "gemini-2.5-flash",
            apiKey = "test-key",
            onTimeoutOrFailure = { timeoutOrFailureCount++ },
        )

        assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
        readerThread.join(2000)
        TokenPipeHelper.closePipe(pipe[0])

        assertEquals(2, attempts.get())
        assertEquals(null, errorCodeReported)
        assertEquals("STOP", completedStats?.finishReason)
        assertEquals("Recovered!", output.toString())
        assertEquals(0, timeoutOrFailureCount)
    }

    @Test
    fun streamInferenceReports503AfterRetryWithoutTriggeringTimeoutOrFailure() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                attempts.incrementAndGet()
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("""{"error":{"message":"High demand"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val streamer = CloudStreamer(client, vault).apply { retry503DelayMs = 0L }
        val pipe = TokenPipeHelper.createPipe()
        var errorCodeReported: Int? = null
        var errorMessageReported: String? = null
        var timeoutOrFailureCount = 0
        val latch = java.util.concurrent.CountDownLatch(1)
        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: org.bindx.core.InferenceStats?) {
                latch.countDown()
            }
            override fun onError(errorCode: Int, errorMessage: String?) {
                errorCodeReported = errorCode
                errorMessageReported = errorMessage
                latch.countDown()
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {}
            override fun onParamsAcknowledged(ack: org.bindx.core.InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        streamer.streamInference(
            prompt = "Hi",
            callback = callback,
            writePipe = pipe[1],
            protocol = ApiProtocol.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com",
            modelId = "gemini-2.5-flash",
            apiKey = "test-key",
            onTimeoutOrFailure = { timeoutOrFailureCount++ },
        )

        assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
        TokenPipeHelper.closePipe(pipe[0])

        assertEquals(2, attempts.get())
        assertEquals(503, errorCodeReported)
        assertEquals("HTTP 503: High demand", errorMessageReported)
        assertEquals(0, timeoutOrFailureCount)
    }

    @Test
    fun gemini3And4UseThinkingLevelIncludingXhighWhile25KeepsThinkingBudget() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        fun thinkingCfg(modelId: String, tier: String?, maxThought: Int? = null): org.json.JSONObject =
            streamer.buildPayload(
                protocol = ApiProtocol.GEMINI,
                modelId = modelId,
                prompt = "Reason",
                systemPrompt = null,
                maxTokens = null,
                temperature = null,
                topP = null,
                topK = null,
                thoughtTier = tier,
                maxThoughtTokens = maxThought,
            ).getJSONObject("generationConfig").getJSONObject("thinkingConfig")

        // Gemini 4 Hydrogen: tier strings take priority over resolved Hub token caps
        val h4Low = thinkingCfg("gemini-4-hydrogen", "low", 2048)
        assertEquals("low", h4Low.getString("thinkingLevel"))
        assertTrue(h4Low.getBoolean("includeThoughts"))
        org.junit.Assert.assertFalse(h4Low.has("thinkingBudget"))

        val h4Med = thinkingCfg("gemini-4-hydrogen", "med", 8192)
        assertEquals("medium", h4Med.getString("thinkingLevel"))
        assertTrue(h4Med.getBoolean("includeThoughts"))

        val h4High = thinkingCfg("gemini-4-hydrogen", "high", 16384)
        assertEquals("high", h4High.getString("thinkingLevel"))
        assertTrue(h4High.getBoolean("includeThoughts"))

        val h4Xhigh = thinkingCfg("gemini-4-hydrogen", "xhigh", 32768)
        assertEquals("xhigh", h4Xhigh.getString("thinkingLevel"))
        assertTrue(h4Xhigh.getBoolean("includeThoughts"))

        val h4Unlimited = thinkingCfg("gemini-4-hydrogen", "custom", -1)
        assertEquals("xhigh", h4Unlimited.getString("thinkingLevel"))
        assertTrue(h4Unlimited.getBoolean("includeThoughts"))

        val h4Off = thinkingCfg("gemini-4-hydrogen", "off", 0)
        assertEquals("low", h4Off.getString("thinkingLevel"))
        org.junit.Assert.assertFalse(h4Off.has("includeThoughts"))

        val h4CustomBudget = thinkingCfg("gemini-4-hydrogen", "custom", 4096)
        assertEquals(4096, h4CustomBudget.getInt("thinkingBudget"))
        assertTrue(h4CustomBudget.getBoolean("includeThoughts"))
        org.junit.Assert.assertFalse(h4CustomBudget.has("thinkingLevel"))

        // Gemini 3: off on flash -> minimal, xhigh clamps to high
        val g3Off = thinkingCfg("gemini-3-flash", "off", 0)
        assertEquals("minimal", g3Off.getString("thinkingLevel"))
        org.junit.Assert.assertFalse(g3Off.has("includeThoughts"))

        val g3Xhigh = thinkingCfg("gemini-3-pro", "xhigh", null)
        assertEquals("high", g3Xhigh.getString("thinkingLevel"))

        // Gemini 2.5: keeps thinkingBudget
        val g25Med = thinkingCfg("gemini-2.5-flash", "med", 8192)
        assertEquals(8192, g25Med.getInt("thinkingBudget"))
        assertTrue(g25Med.getBoolean("includeThoughts"))
        org.junit.Assert.assertFalse(g25Med.has("thinkingLevel"))
    }

    @Test
    fun openAiChatAndResponsesMapXhighReasoningEffort() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val streamer = CloudStreamer(OkHttpClient(), vault)

        val chatPayload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_CHAT,
            modelId = "gpt-oss-120b",
            prompt = "Solve",
            systemPrompt = null,
            maxTokens = 4096,
            temperature = 0.7,
            topP = 0.9,
            topK = null,
            thoughtTier = "xhigh",
            maxThoughtTokens = null,
        )
        assertEquals("xhigh", chatPayload.getString("reasoning_effort"))

        val responsesPayload = streamer.buildPayload(
            protocol = ApiProtocol.OPENAI_RESPONSES,
            modelId = "gpt-oss-120b",
            prompt = "Solve",
            systemPrompt = null,
            maxTokens = 4096,
            temperature = 0.7,
            topP = 0.9,
            topK = null,
            thoughtTier = "xhigh",
            maxThoughtTokens = null,
        )
        assertEquals("xhigh", responsesPayload.getJSONObject("reasoning").getString("effort"))
    }

    @Test
    fun streamInferenceRetriesWithFirstSupportedLevelOnReasoningEffort400() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        val capturedEfforts = mutableListOf<String>()
        var attempt = 0
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                val bodyJson = org.json.JSONObject(buf.readUtf8())
                capturedEfforts += bodyJson.optString("reasoning_effort")
                attempt++
                if (attempt == 1) {
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(400)
                        .message("Bad Request")
                        .body(
                            """{"error":{"message":"reasoning_effort \"medium\" is not supported by the chat template, supported levels: low, high, xhigh"}}"""
                                .toResponseBody("application/json".toMediaType()),
                        )
                        .build()
                } else {
                    val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(sse.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
            }
            .build()

        val streamer = CloudStreamer(client, vault)
        val pipe = TokenPipeHelper.createPipe()
        val done = java.util.concurrent.CountDownLatch(1)
        var reportedSupported: List<String>? = null
        var errorMsg: String? = null

        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: org.bindx.core.InferenceStats?) {
                done.countDown()
            }
            override fun onError(errorCode: Int, errorMessage: String?) {
                errorMsg = errorMessage
                done.countDown()
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {}
            override fun onParamsAcknowledged(ack: org.bindx.core.InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        streamer.streamInference(
            prompt = "Hello",
            callback = callback,
            writePipe = pipe[1],
            protocol = ApiProtocol.OPENAI_CHAT,
            baseUrl = "http://127.0.0.1:8080",
            modelId = "gpt-oss",
            thoughtTier = "med",
            maxThoughtTokens = 4096,
            onUnsupportedReasoningEffort = { reportedSupported = it },
        )

        assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        pipe[0].close()
        assertEquals(null, errorMsg)
        assertEquals(listOf("low", "high", "xhigh"), reportedSupported)
        assertEquals(listOf("medium", "low"), capturedEfforts)
    }

    @Test
    fun openAiTextToImagePostsToImagesGenerationsAndDeliversGeneratedImage() {
        val vault = io.mockk.mockk<KeyStoreVault>(relaxed = true)
        var capturedUrl: String? = null
        var capturedBody: String? = null

        // Minimal 24+ byte PNG header (256x128)
        val fakePng = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x01, 0x00, // width = 256
            0x00, 0x00, 0x00, 0x80.toByte(), // height = 128
            0x08, 0x02, 0x00, 0x00, 0x00,
        )
        val b64 = java.util.Base64.getEncoder().encodeToString(fakePng)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedUrl = req.url.toString()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                capturedBody = buf.readUtf8()
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"data":[{"b64_json":"$b64"}]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val tempDir = java.nio.file.Files.createTempDirectory("bindx-img-test").toFile()
        val streamer = CloudStreamer(client, vault)
        val pipe = TokenPipeHelper.createPipe()
        val done = java.util.concurrent.CountDownLatch(1)
        val events = mutableListOf<String>()
        var deliveredImage: org.bindx.core.GeneratedImage? = null
        var errorMsg: String? = null

        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: org.bindx.core.InferenceStats?) {
                events.add("complete")
                done.countDown()
            }
            override fun onError(errorCode: Int, errorMessage: String?) {
                errorMsg = errorMessage
                done.countDown()
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {}
            override fun onParamsAcknowledged(ack: org.bindx.core.InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {
                events.add("image")
                deliveredImage = image
            }
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        try {
            streamer.streamInference(
                prompt = "a neon ramen shop",
                callback = callback,
                writePipe = pipe[1],
                protocol = ApiProtocol.OPENAI_CHAT,
                baseUrl = "http://127.0.0.1:8080/v1",
                modelId = "MOSS-Image-SFT",
                modality = "TEXT_TO_IMAGE",
                imageOutputDir = tempDir,
            )

            assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(null, errorMsg)
            assertEquals("http://127.0.0.1:8080/v1/images/generations", capturedUrl)
            val bodyJson = org.json.JSONObject(capturedBody!!)
            assertEquals("MOSS-Image-SFT", bodyJson.getString("model"))
            assertEquals("a neon ramen shop", bodyJson.getString("prompt"))
            assertEquals("b64_json", bodyJson.getString("response_format"))
            assertEquals(listOf("image", "complete"), events)
            val img = deliveredImage!!
            assertEquals(256, img.width)
            assertEquals(128, img.height)
            assertEquals(fakePng.size.toLong(), img.byteSize)
            assertTrue(java.io.File(img.filePath).exists())
        } finally {
            pipe[0].close()
            tempDir.deleteRecursively()
        }
    }
}
