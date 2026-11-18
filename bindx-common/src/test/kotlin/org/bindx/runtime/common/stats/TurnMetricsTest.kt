package org.bindx.runtime.common.stats

import org.bindx.core.InferenceStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnMetricsTest {
    private fun stats(
        loadMs: Long = 0L,
        ttftMs: Long = 800L,
        durationMs: Long = 5_000L,
        imageCount: Int = 0,
        imageEncodeMs: Long = 0L,
    ) = InferenceStats(
        finishReason = "LENGTH",
        promptTokens = 100,
        completionTokens = 40,
        durationMs = durationMs,
        loadMs = loadMs,
        ttftMs = ttftMs,
        contextTokens = 140,
        prefillMs = 700L,
        imageCount = imageCount,
        imageTokens = if (imageCount > 0) 512 else 0,
        imagePreprocessMs = if (imageCount > 0) 30L else 0L,
        imageEncodeMs = imageEncodeMs,
        backend = "GPU",
    )

    @Test
    fun fromKeepsEveryPhaseApart() {
        val m = TurnMetrics.from(stats(loadMs = 1_500L), imagesSent = 0, contextCapacity = 4_096, peakRssMb = 900L)
        assertEquals(1_500L, m.loadMs)
        assertEquals(100, m.promptTokens)
        assertEquals(700L, m.readMs)
        assertEquals(800L, m.ttftMs)
        assertEquals(40, m.genTokens)
        assertEquals("decode is the turn minus the time to first token", 4_200L, m.genMs)
        assertEquals(5_000L, m.totalMs)
        assertEquals(4_096, m.contextCapacity)
        assertEquals("LENGTH", m.finishReason)
        assertEquals("GPU", m.backend)
    }

    @Test
    fun measuredPhasesReplaceTheEnginesLoadAndReadSoTheFinishedFiguresAreTheOnesOnScreen() {
        // Phone 2026-10-27: the screen counted a Read of seconds, the engine said 0.17 s, and the Load was 7.3 s.
        var marks = TurnPhases.onStatus(TurnPhases.begin(1_000L), org.bindx.core.InferenceStatus.LOADING_WEIGHTS, 1_060L)
        marks = TurnPhases.onStatus(marks, org.bindx.core.InferenceStatus.WARMING_UP, 9_900L)
        marks = TurnPhases.onFirstToken(TurnPhases.onPrefill(marks, 10_100L), 10_110L)
        val engine = TurnMetrics.from(stats(loadMs = 7_324L).copy(prefillMs = 174L), 0, 4_096, 900L)
        val shown = engine.withMeasuredPhases(marks)
        assertEquals(8_900L, shown.loadMs)
        assertEquals(200L, shown.readMs)
        assertEquals(174L, shown.enginePrefillMs)
        assertTrue(shown.lines().contains("Engine prefill: 0.17s"))
    }

    @Test
    fun apiTimingsKeepTheServerReadAndGeneration() {
        val stats = stats(loadMs = 80L, ttftMs = 200L, durationMs = 900L).copy(
            promptTokens = 10,
            completionTokens = 35,
            prefillMs = 31L,
            generationMs = 661L,
            apiTimings = true,
        )
        val marks = TurnPhases.onFirstToken(TurnPhases.onPrefill(TurnPhases.begin(1_000L), 1_200L), 1_210L)
        val shown = TurnMetrics.from(stats, 0, 4_096, 0L).withMeasuredPhases(marks)
        assertEquals(31L, shown.readMs)
        assertEquals(661L, shown.genMs)
        assertEquals(0L, shown.loadMs)
        assertEquals(200L, shown.ttftMs)
        assertTrue(shown.apiTimings)
        assertEquals(34, shown.genRateTokens())
        assertTrue(shown.lines().any { it.startsWith("TTFT: 0.20s") })
        assertFalse(shown.lines().any { it.startsWith("Load:") })
        assertFalse(shown.lines().any { it.startsWith("First token:") })
        assertTrue(shown.lines().any { it.startsWith("Read: 10 tok") })
        assertTrue(shown.lines().any { it.startsWith("Gen: 35 tok") && it.contains("51.4 t/s") })
    }

    @Test
    fun aClockThatNeverRanLeavesTheEnginesFigures() {
        val engine = TurnMetrics.from(stats(loadMs = 0L), 0, 4_096, 900L)
        val same = engine.withMeasuredPhases(TurnPhaseMarks())
        assertEquals(engine.readMs, same.readMs)
        assertEquals(engine.loadMs, same.loadMs)
        assertFalse(same.lines().any { it.startsWith("Engine prefill") })
    }

    @Test
    fun linesShowLoadOnlyWhenAModelWasLoaded() {
        val warm = TurnMetrics.from(stats(loadMs = 0L), 0, 4_096, 900L).lines()
        assertFalse(warm.any { it.startsWith("Load:") })
        val cold = TurnMetrics.from(stats(loadMs = 1_500L), 0, 4_096, 900L).lines()
        assertTrue(cold.contains("Load: 1.50s"))
        assertTrue(cold.indexOfFirst { it.startsWith("Load:") } < cold.indexOfFirst { it.startsWith("Read") })
        assertTrue(cold.indexOfFirst { it.startsWith("Read") } < cold.indexOfFirst { it.startsWith("Gen") })
    }

    @Test
    fun linesCarryContextFinishBackendAndRss() {
        val lines = TurnMetrics.from(stats(), 0, 4_096, 900L).lines()
        assertTrue(lines.contains("Context: 140 / 4096 tok"))
        assertTrue(lines.contains("Finish: length"))
        assertTrue(lines.contains("Backend: GPU"))
        assertTrue(lines.contains("Peak RSS: 900 MB"))
    }

    @Test
    fun imageLineSplitsEncodeFromReadWhenTheEngineTimedIt() {
        val line = TurnMetrics.from(stats(imageCount = 2, imageEncodeMs = 400L), 2, 4_096, 0L).lines().first { it.startsWith("Images") }
        assertTrue(line, line.contains("2 images"))
        assertTrue(line, line.contains("512 tok"))
        assertTrue(line, line.contains("encode 0.40s"))
        assertFalse(line, line.contains("read includes encode"))
    }

    @Test
    fun imageLineSaysReadIncludesEncodeWhenTheEngineCannotSplitIt() {
        val line = TurnMetrics.from(stats(), imagesSent = 1, contextCapacity = 4_096, peakRssMb = 0L).lines().first { it.startsWith("Images") }
        assertTrue(line, line.contains("1 image"))
        assertTrue(line, line.contains("read includes encode"))
    }

    @Test
    fun audioLineShowsClipsLengthTokensAndEncodeWhenTheEngineTimedIt() {
        // Phone 2026-10-27 18:41: GGUF audio_encode 193 ms, 60 tokens for 2.4 s.
        val s = stats().copy(audioCount = 1, audioMs = 2_400L, audioTokens = 60, audioEncodeMs = 193L)
        val m = TurnMetrics.from(s, 0, 4_096, 0L)
        val line = m.lines().first { it.startsWith("Audio") }
        assertTrue(line, line.contains("1 clip"))
        assertTrue(line, line.contains("2.40s"))
        assertTrue(line, line.contains("60 tok"))
        assertTrue(line, line.contains("encode 0.19s"))
        val json = m.toJson()
        assertTrue(json, json.contains("\"audioCount\":1"))
        assertTrue(json, json.contains("\"audioMs\":2400"))
        assertTrue(json, json.contains("\"audioTokens\":60"))
        assertTrue(json, json.contains("\"audioEncodeMs\":193"))
    }

    @Test
    fun audioTheRuntimeDidNotCountComesFromTheRequest() {
        val line = TurnMetrics.from(stats(), 0, 4_096, 0L, audioSent = 2, audioMsSent = 5_000L).lines().first { it.startsWith("Audio") }
        assertTrue(line, line.contains("2 clips"))
        assertTrue(line, line.contains("5.00s"))
        assertTrue(line, line.contains("read includes encode"))
    }

    @Test
    fun textTurnHasNoImageLine() {
        assertFalse(TurnMetrics.from(stats(), 0, 4_096, 0L).lines().any { it.startsWith("Images") })
        assertFalse(TurnMetrics.from(stats(), 0, 4_096, 0L).lines().any { it.startsWith("Audio") })
    }

    @Test
    fun jsonListIsAnArrayOfObjectsOldestFirst() {
        assertEquals("[]", TurnMetrics.listToJson(emptyList()))
        val a = TurnMetrics(backend = "CPU", promptTokens = 5)
        val b = TurnMetrics(backend = "GPU \"x\"", promptTokens = 6)
        val json = TurnMetrics.listToJson(listOf(a, b))
        assertTrue(json.startsWith("[{\"backend\":\"CPU\""))
        assertTrue(json.contains("},{\"backend\":\"GPU \\\"x\\\"\""))
        assertTrue(json.endsWith("}]"))
        assertTrue(json.contains("\"promptTokens\":5"))
        assertTrue(json.contains("\"imageEncodeMs\":0"))
    }
}
