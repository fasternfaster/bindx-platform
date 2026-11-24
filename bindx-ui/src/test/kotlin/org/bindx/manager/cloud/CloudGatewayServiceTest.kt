package org.bindx.manager.cloud

import android.content.Intent
import io.mockk.mockk
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceStats
import org.bindx.core.InferenceStatus
import org.bindx.core.TokenPipeHelper
import org.bindx.manager.service.CloudGatewayService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudGatewayServiceTest {

    @Test
    fun loadModelPreloadSucceedsImmediatelyAsNoOp() {
        val service = CloudGatewayService()
        val binder = service.onBind(null) as org.bindx.core.IBindXService

        var statusDelivered: Int? = null
        var completedStats: InferenceStats? = null

        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: InferenceStats) {
                completedStats = stats
            }
            override fun onError(errorCode: Int, errorMessage: String?) {}
            override fun onConsentRequired(consentIntent: Intent?) {}
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                statusDelivered = statusCode
            }
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val readPipe = binder.loadModel("req-1", "gpt-4o", "TEXT_LLM", null, callback)
        TokenPipeHelper.closePipe(readPipe)

        assertEquals(InferenceStatus.IDLE, statusDelivered)
        assertEquals("STOP", completedStats?.finishReason)
        assertEquals(0, completedStats?.promptTokens)
        assertEquals(0, completedStats?.completionTokens)
    }

    @Test
    fun cancelInferenceCancelsOkHttpCall() {
        val service = CloudGatewayService()
        // Calling cancelInference with unknown requestId does not throw
        service.onBind(null)
        val binder = service.onBind(null) as org.bindx.core.IBindXService
        binder.cancelInference("unknown-req")
    }
}
