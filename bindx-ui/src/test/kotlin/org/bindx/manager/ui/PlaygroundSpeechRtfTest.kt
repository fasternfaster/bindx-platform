package org.bindx.manager.ui

import org.bindx.core.InferenceStats
import org.bindx.manager.ui.components.playground.SpeechRtf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaygroundSpeechRtfTest {
    @Test
    fun rtfUsesGenerationTimeNotTotal() {
        val stats = InferenceStats(durationMs = 5_000L, loadMs = 3_000L, prefillMs = 400L, generationMs = 1_000L)
        val r = SpeechRtf.runtime(stats, audioMs = 2_000L, totalMs = 5_200L)
        assertEquals(0.5, r.rtf!!, 1e-9)
        assertEquals(5_200L, r.totalMs)
        assertEquals("RTF (gen)", r.label)
        assertEquals("0.50", r.rtfText)
    }

    @Test
    fun missingGenerationTimeIsNotReplacedByTotal() {
        val r = SpeechRtf.runtime(InferenceStats(durationMs = 5_000L), audioMs = 2_000L, totalMs = 5_200L)
        assertNull(r.rtf)
        assertEquals("n/a", r.rtfText)
        assertNull(SpeechRtf.runtime(null, 2_000L, 5_200L).rtf)
        assertNull(SpeechRtf.runtime(InferenceStats(generationMs = 900L), audioMs = 0L, totalMs = 1_000L).rtf)
    }

    @Test
    fun platformIsLabelledWallClock() {
        val r = SpeechRtf.wallClock(totalMs = 1_500L, audioMs = 3_000L)
        assertEquals(0.5, r.rtf!!, 1e-9)
        assertEquals("RTF (synth-to-file)", r.label)
    }

    @Test
    fun chunkSumIsNaWhenAnyChunkDidNotReport() {
        val a = SpeechRtf(generationMs = 1_000L, audioMs = 30_000L, totalMs = 2_000L, wallClock = false)
        val b = SpeechRtf(generationMs = 500L, audioMs = 10_000L, totalMs = 900L, wallClock = false)
        assertEquals(1_500.0 / 40_000.0, SpeechRtf.sum(listOf(a, b)).rtf!!, 1e-9)
        assertNull(SpeechRtf.sum(listOf(a, b.copy(generationMs = 0L))).rtf)
        assertNull(SpeechRtf.sum(emptyList()).rtf)
    }
}
