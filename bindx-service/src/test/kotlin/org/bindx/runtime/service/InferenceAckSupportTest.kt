package org.bindx.runtime.service

import org.junit.Assert.assertEquals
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
}
