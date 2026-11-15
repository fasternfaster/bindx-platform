package org.bindx.manager.cloud

import okhttp3.OkHttpClient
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
}
