package org.bindx.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingTtsBudgetTest {
    private fun snap(
        avail: Long,
        llm: Long = 0L,
        low: Boolean = false,
        override: String? = null,
    ) = StreamingTtsSnapshot(
        availMemBytes = avail,
        lowMemory = low,
        loadedLlmSizeBytes = llm,
        override = override,
    )

    @Test
    fun overrideOverlapWins() {
        val d = StreamingTtsBudget.decide(snap(1L, llm = 3L * 1024 * 1024 * 1024, override = "overlap"))
        assertEquals(StreamingTtsMode.OVERLAP, d.mode)
        assertTrue(d.reason.contains("override"))
    }

    @Test
    fun gemmaSizedLlmIsSerial() {
        val d =
            StreamingTtsBudget.decide(
                snap(2L * 1024 * 1024 * 1024, llm = 3L * 1024 * 1024 * 1024),
            )
        assertEquals(StreamingTtsMode.SERIAL, d.mode)
    }

    @Test
    fun smallLlmAndHeadroomOverlaps() {
        val d =
            StreamingTtsBudget.decide(
                snap(2L * 1024 * 1024 * 1024, llm = 400L * 1024 * 1024),
            )
        assertEquals(StreamingTtsMode.OVERLAP, d.mode)
    }

    @Test
    fun lowMemoryForcesSerial() {
        val d =
            StreamingTtsBudget.decide(
                snap(2L * 1024 * 1024 * 1024, llm = 400L * 1024 * 1024, low = true),
            )
        assertEquals(StreamingTtsMode.SERIAL, d.mode)
    }

    @Test
    fun tinyAvailIsDegraded() {
        val d = StreamingTtsBudget.decide(snap(100L * 1024 * 1024, llm = 400L * 1024 * 1024))
        assertEquals(StreamingTtsMode.DEGRADED, d.mode)
    }

    @Test
    fun defaultConservativeWhenUnknownLlmSize() {
        val d = StreamingTtsBudget.decide(snap(4L * 1024 * 1024 * 1024, llm = 0L))
        assertEquals(StreamingTtsMode.SERIAL, d.mode)
    }
}
