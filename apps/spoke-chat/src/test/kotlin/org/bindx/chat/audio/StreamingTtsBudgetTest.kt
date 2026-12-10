package org.bindx.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingTtsBudgetTest {
    private fun snap(
        avail: Long,
        total: Long = 0L,
        llm: Long = 0L,
        low: Boolean = false,
        ttsIsHeavyLlm: Boolean = false,
        textIsCloud: Boolean = false,
        override: String? = null,
    ) = StreamingTtsSnapshot(
        availMemBytes = avail,
        totalMemBytes = total,
        lowMemory = low,
        loadedLlmSizeBytes = llm,
        ttsIsHeavyLlm = ttsIsHeavyLlm,
        textIsCloud = textIsCloud,
        override = override,
    )

    @Test
    fun overrideOverlapWins() {
        val d = StreamingTtsBudget.decide(snap(1L, total = 8L * 1024 * 1024 * 1024, llm = 3L * 1024 * 1024 * 1024, override = "overlap"))
        assertEquals(StreamingTtsMode.OVERLAP, d.mode)
        assertTrue(d.reason.contains("override"))
    }

    @Test
    fun flagshipAllowsOverlapForGemmaSizedLlmWhenHeadroomPermits() {
        // 12 GB RAM flagship, 4 GB available: targetHeadroom = max(12 * 0.2 = 2.4GB, 600MB) = 2.4GB
        // permissibleFootprint = 4.0GB - 2.4GB = 1.6GB >= 80MB Piper footprint -> OVERLAP!
        val d = StreamingTtsBudget.decide(
            snap(
                avail = 4L * 1024 * 1024 * 1024,
                total = 12L * 1024 * 1024 * 1024,
                llm = 3L * 1024 * 1024 * 1024,
            ),
        )
        assertEquals(StreamingTtsMode.OVERLAP, d.mode)
        assertTrue(d.reason.contains("permissibleFootprint"))
    }

    @Test
    fun constrainedHeadroomFallsBackToSerial() {
        // 8 GB RAM, targetHeadroom = max(8 * 0.2 = 1.6GB, 600MB) = 1.6GB.
        // avail = 1.65 GB -> permissibleFootprint = 50MB < 80MB Piper footprint -> SERIAL
        val d = StreamingTtsBudget.decide(
            snap(
                avail = 1650L * 1024 * 1024,
                total = 8L * 1024 * 1024 * 1024,
                llm = 2L * 1024 * 1024 * 1024,
            ),
        )
        assertEquals(StreamingTtsMode.SERIAL, d.mode)
        assertTrue(d.reason.contains("conservative default"))
    }

    @Test
    fun lowMemoryForcesSerial() {
        val d = StreamingTtsBudget.decide(
            snap(
                avail = 4L * 1024 * 1024 * 1024,
                total = 12L * 1024 * 1024 * 1024,
                llm = 400L * 1024 * 1024,
                low = true,
            ),
        )
        assertEquals(StreamingTtsMode.SERIAL, d.mode)
        assertTrue(d.reason.contains("lowMemory=true"))
    }

    @Test
    fun availBelowTargetHeadroomIsDegraded() {
        // 6 GB RAM, targetHeadroom = max(1.2GB, 600MB) = 1.2GB. avail = 500MB < 1.2GB -> DEGRADED
        val d = StreamingTtsBudget.decide(
            snap(
                avail = 500L * 1024 * 1024,
                total = 6L * 1024 * 1024 * 1024,
                llm = 400L * 1024 * 1024,
            ),
        )
        assertEquals(StreamingTtsMode.DEGRADED, d.mode)
        assertTrue(d.reason.contains("below target headroom"))
    }

    @Test
    fun defaultTargetHeadroomFloorUsedWhenTotalMemZero() {
        // total = 0L -> targetHeadroom = 600 MB floor. avail = 1000MB -> permissible = 400MB >= 80MB -> OVERLAP
        val d = StreamingTtsBudget.decide(snap(avail = 1000L * 1024 * 1024, total = 0L))
        assertEquals(StreamingTtsMode.OVERLAP, d.mode)
    }

    @Test
    fun cloudTextModelAllowsOverlapEvenWithTightHeadroomLowMemoryAndHeavyTts() {
        val d = StreamingTtsBudget.decide(
            snap(
                avail = 100L * 1024 * 1024,
                total = 12L * 1024 * 1024 * 1024,
                low = true,
                ttsIsHeavyLlm = true,
                textIsCloud = true,
            ),
        )
        assertEquals(StreamingTtsMode.OVERLAP, d.mode)
        assertTrue(d.reason.contains("textIsCloud=true"))
    }

    @Test
    fun explicitOverrideStillWinsOverCloudTextModel() {
        val d = StreamingTtsBudget.decide(
            snap(
                avail = 4L * 1024 * 1024 * 1024,
                total = 12L * 1024 * 1024 * 1024,
                textIsCloud = true,
                override = "serial",
            ),
        )
        assertEquals(StreamingTtsMode.SERIAL, d.mode)
        assertTrue(d.reason.contains("override=serial"))
    }
}
