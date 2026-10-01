package org.bindx.runtime.service

import android.content.Intent
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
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
            override fun onComplete(finishReason: String?, promptTokens: Int, completionTokens: Int) {}
            override fun onError(errorCode: Int, errorMessage: String?) {}
            override fun onConsentRequired(consentIntent: Intent?) {}
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                if (statusCode == InferenceStatus.IDLE) {
                    idleWhilePipeEmpty = input.available() == 0
                }
            }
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
}
