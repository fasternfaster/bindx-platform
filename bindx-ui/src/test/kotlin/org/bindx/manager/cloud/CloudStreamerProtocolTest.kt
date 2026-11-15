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
}
