package org.bindx.runtime.common.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTokenRateWindowTest {

    @Test
    fun `steady 100 tok per sec stream reports 100_0`() {
        val window = LiveTokenRateWindow(windowMs = 2_000L)
        window.record(0L, 0)
        assertNull(window.currentRateTps())

        for (step in 1..25) {
            window.record(step * 100L, step * 10)
        }
        assertEquals(100.0f, window.currentRateTps())
    }

    @Test
    fun `excludes 30s llama-swap load stall immediately when generation starts`() {
        val window = LiveTokenRateWindow(windowMs = 2_000L)
        for (t in 0L..30_000L step 100L) {
            window.record(t, 1)
        }
        // During the stall, rate is 0f
        assertEquals(0.0f, window.currentRateTps())

        // Generation starts at 106 tok/s (10.6 tokens per 100ms)
        window.record(30_500L, 54) // +53 tokens in 500ms = 106.0 t/s
        assertEquals(106.0f, window.currentRateTps())

        window.record(31_000L, 107) // +106 tokens in 1000ms = 106.0 t/s
        assertEquals(106.0f, window.currentRateTps())
    }

    @Test
    fun `slow 2 tok per sec local generation reports 2_0`() {
        val window = LiveTokenRateWindow(windowMs = 2_000L)
        var tokens = 1
        for (t in 0L..2_000L step 100L) {
            if (t > 0L && t % 500L == 0L) tokens++
            window.record(t, tokens)
        }
        // 4 tokens over 2000ms = 2.0 t/s (no stall >= 1000ms)
        assertEquals(2.0f, window.currentRateTps())
    }

    @Test
    fun `assistantLabel uses liveTokensPerSec when provided and hides zero during stall`() {
        val marks = TurnPhaseMarks(
            waitStartedAtMs = 1_000L,
            generateStartedAtMs = 1_000L,
        )
        assertEquals(
            "Gen: 5.00s \u2022 \u26A1 106.0 t/s",
            TurnPhases.assistantLabel(marks, nowMs = 6_000L, tokensSent = 200, liveTokensPerSec = 106.0f),
        )
        assertEquals(
            "Gen: 5.00s",
            TurnPhases.assistantLabel(marks, nowMs = 6_000L, tokensSent = 1, liveTokensPerSec = 0.0f),
        )
        // Legacy fallback when liveTokensPerSec is null
        val legacy = TurnPhases.assistantLabel(marks, nowMs = 6_000L, tokensSent = 200, liveTokensPerSec = null)
        assertTrue(legacy!!.contains("40.0 t/s"))
    }
}
