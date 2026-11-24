package org.bindx.runtime.service

import android.content.Intent
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceStats
import org.bindx.core.InferenceStatus
import org.bindx.core.TokenPipeHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PipedCallbackStatusOrderTest {
    @Test
    fun idleIsDeliveredBeforeTheCompleteTrailer() {
        val pipe = TokenPipeHelper.createPipe()
        val input = TokenPipeHelper.openInputStream(pipe[0])
        var idleWhilePipeEmpty = false
        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: InferenceStats?) {}
            override fun onError(errorCode: Int, errorMessage: String?) {}
            override fun onConsentRequired(consentIntent: Intent?) {}
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                if (statusCode == InferenceStatus.IDLE) {
                    idleWhilePipeEmpty = input.available() == 0
                }
            }

            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }
        val piped = PipedCallback(callback, pipe[1])
        piped.status = InferenceStatusNotifier(0L, clock = { 0L }) { code, detail, elapsed ->
            piped.onStatusUpdate(code, detail, elapsed)
        }
        piped.onComplete("STOP", 1, 1, 4L)
        // onComplete closes the pipe after the trailer, so the assertion is the
        // available() check taken inside the IDLE callback, before that write.
        assertTrue(idleWhilePipeEmpty)
    }

    @Test
    fun onCompletePopulatesTypedInferenceStatsEnvelope() {
        var deliveredStats: InferenceStats? = null
        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: InferenceStats?) {
                deliveredStats = stats
            }
            override fun onError(errorCode: Int, errorMessage: String?) {}
            override fun onConsentRequired(consentIntent: Intent?) {}
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}

            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }
        val pipe = TokenPipeHelper.createPipe()
        val piped = PipedCallback(callback, pipe[1])
        piped.onComplete(
            finishReason = "STOP",
            promptTokens = 15,
            completionTokens = 42,
            durationMs = 2100L,
            loadMs = 1240L,
            ttftMs = 350L,
            isColdLoad = true,
        )
        val stats = deliveredStats
        assertTrue(stats != null)
        assertEquals("STOP", stats!!.finishReason)
        assertEquals(15, stats.promptTokens)
        assertEquals(42, stats.completionTokens)
        assertEquals(2100L, stats.durationMs)
        assertEquals(1240L, stats.loadMs)
        assertEquals(350L, stats.ttftMs)
        assertTrue(stats.isColdLoad)
    }
}
