package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class LiteRtVisionAccountingTest {
    @Test
    fun estimateVisionTokensSumsAcrossFrames() {
        assertEquals(0, LiteRtVisionAccounting.estimateVisionTokens(emptyList()))
        assertEquals(256, LiteRtVisionAccounting.estimateVisionTokens(listOf(768 to 768)))
        assertEquals(512, LiteRtVisionAccounting.estimateVisionTokens(listOf(768 to 768, 768 to 768)))
    }

    @Test
    fun benchmarkMarkMsConvertsSecondsToRoundedMillis() {
        val marks = mapOf("vision_executor" to 0.1426, "audio_executor" to 0.0001)
        assertEquals(143L, LiteRtVisionAccounting.benchmarkMarkMs(marks, "vision_executor"))
        assertEquals(1L, LiteRtVisionAccounting.benchmarkMarkMs(marks, "audio_executor"))
        assertEquals(0L, LiteRtVisionAccounting.benchmarkMarkMs(marks, "missing"))
    }
}
