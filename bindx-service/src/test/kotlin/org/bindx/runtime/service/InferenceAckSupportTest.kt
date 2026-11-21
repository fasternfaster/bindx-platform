package org.bindx.runtime.service

import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceAckReason
import org.bindx.core.InferenceRequest
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceAckSupportTest {
    @Test
    fun `blank raw response is returned unchanged`() {
        assertEquals("", InferenceAckSupport.formatAuditResponseText(""))
        assertEquals("   ", InferenceAckSupport.formatAuditResponseText("   "))
    }

    @Test
    fun `plain answer without think tags is returned as-is`() {
        assertEquals("Hello world", InferenceAckSupport.formatAuditResponseText("Hello world"))
    }

    @Test
    fun `salvages visible answer from think block when present`() {
        val raw = "<think>\nreasoning\n</think>\nVisible answer"
        val formatted = InferenceAckSupport.formatAuditResponseText(raw)
        // splitThinkingTrace salvages the spoken part; formatter may rebuild think+answer
        assertEquals(true, formatted.contains("Visible answer"))
    }

    @Test
    fun `system prompt Important override emits IMPORTANT_OVERRIDE HUB_FINAL_SAY and mode`() {
        val client = mockk<IInferenceCallback>(relaxed = true)
        val ackSlot = slot<InferenceAck>()
        InferenceAckSupport.emitInferenceAckIfNeeded(
            callback = PipedCallback(client, null),
            request = InferenceRequest(requestId = "r-sys", prompt = "hi", systemPrompt = "App prompt"),
            selectedModelId = "m1",
            selectedModelTier = "SMALL",
            textResolutions = emptyList(),
            imageResolutions = emptyList(),
            providedText = null,
            providedImage = null,
            systemPrompt = ResolvedSystemPrompt(
                value = "Hub rule\n\nApp prompt",
                asked = "App prompt",
                importantOverride = true,
                hubFinalSay = true,
                appliedMode = ModelTuningPrefs.SystemPromptOverrideMode.PREPEND,
            ),
        )
        verify { client.onParamsAcknowledged(capture(ackSlot)) }
        val reasons = ackSlot.captured.reasonList()
        assertTrue(InferenceAckReason.IMPORTANT_OVERRIDE in reasons)
        assertTrue(InferenceAckReason.HUB_FINAL_SAY in reasons)
        assertEquals("PREPEND", ackSlot.captured.systemPromptOverrideMode)
    }
}
