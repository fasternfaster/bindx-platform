package org.bindx.runtime.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceAckReason
import org.bindx.core.InferenceRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextResourceAckTest {
    private fun emit(context: ContextResolution?): InferenceAck? {
        val client = mockk<IInferenceCallback>(relaxed = true)
        val captured = slot<InferenceAck>()
        every { client.onParamsAcknowledged(capture(captured)) } returns Unit
        val request = InferenceRequest(requestId = "r1", prompt = "hi", modality = "TEXT_LLM")
        InferenceAckSupport.emitInferenceAckIfNeeded(
            callback = PipedCallback(client, null),
            request = request,
            selectedModelId = null,
            selectedModelTier = null,
            textResolutions = emptyList(),
            imageResolutions = emptyList(),
            providedText = null,
            providedImage = null,
            context = context,
        )
        return if (captured.isCaptured) captured.captured else null
    }

    @Test
    fun shrunkContextEmitsResourceConstraintWithSizes() {
        val ack = emit(ContextResolution(asked = 32768, provided = 16384, cause = "LiteRT KV cap"))!!
        assertEquals(listOf(InferenceAckReason.RESOURCE_CONSTRAINT), ack.reasonList())
        assertEquals(32768, ack.askedContextTokens)
        assertEquals(16384, ack.providedContextTokens)
        assertTrue(ack.message.contains("context 32768 -> 16384 tokens"))
    }

    @Test
    fun unchangedContextEmitsNothing() {
        assertEquals(null, emit(ContextResolution(asked = 4096, provided = 4096, cause = "x")))
        assertEquals(null, emit(null))
    }

    @Test
    fun resourceNoteEmitsResourceConstraintEvenWhenContextDidNotShrink() {
        val client = mockk<IInferenceCallback>(relaxed = true)
        val captured = slot<InferenceAck>()
        every { client.onParamsAcknowledged(capture(captured)) } returns Unit
        val request = InferenceRequest(requestId = "r2", prompt = "hi", modality = "TEXT_LLM")
        val note = "Dropped TTS context(s) to fit 32768-token text context."
        InferenceAckSupport.emitInferenceAckIfNeeded(
            callback = PipedCallback(client, null),
            request = request,
            selectedModelId = null,
            selectedModelTier = null,
            textResolutions = emptyList(),
            imageResolutions = emptyList(),
            providedText = null,
            providedImage = null,
            context = ContextResolution(asked = 32768, provided = 32768, cause = ""),
            resourceNote = note,
        )
        assertTrue(captured.isCaptured)
        assertEquals(listOf(InferenceAckReason.RESOURCE_CONSTRAINT), captured.captured.reasonList())
        assertTrue(captured.captured.message.contains(note))
    }
}
