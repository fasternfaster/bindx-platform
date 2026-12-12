package org.bindx.runtime.common.stats

import org.bindx.core.InferenceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnPhasesTest {
    private val bullet = "\u2022"
    private val bolt = "\u26A1"

    private fun run(vararg steps: Pair<Int, Long>, start: Long = 1_000L): TurnPhaseMarks {
        var marks = TurnPhases.begin(start)
        for ((code, at) in steps) marks = TurnPhases.onStatus(marks, code, at)
        return marks
    }

    @Test
    fun beforeAnythingHappensThereIsNoLoadLabelAndTheTurnIsReading() {
        val marks = TurnPhases.begin(1_000L)
        assertEquals(TurnPhase.READ, TurnPhases.phase(marks))
        assertNull(TurnPhases.loadLabel(marks, 2_200L))
        assertNull(TurnPhases.assistantLabel(marks, 2_200L))
        assertNull("nobody knows yet whether this turn loads", TurnPhases.readLabel(marks, 2_200L))
        assertEquals("Read: 1.20s", TurnPhases.readLabel(TurnPhases.onRouted(marks, 1_050L), 2_200L))
    }

    @Test
    fun phoneTurnWithAColdLoadShowsLoadFromSendAndNeverReadBeforeIt() {
        // Phone 2026-10-27 12:10: Send 13.752, route 13.808, worker's first status 15.339 (the old Load start),
        // WARMING_UP 22.675, prefill event 22.870, first token 22.872. Times here are Send + the phone's offset.
        val send = 1_000L
        var marks = TurnPhases.begin(send)
        // The runtime has not answered for 1.5 s: neither clock may show (this was a Read counting up first).
        assertNull(TurnPhases.readLabel(marks, send + 1_500L))
        assertNull(TurnPhases.loadLabel(marks, send + 1_500L))
        marks = TurnPhases.onRouted(marks, send + 56L)
        marks = TurnPhases.onStatus(marks, InferenceStatus.LOADING_WEIGHTS, send + 60L)
        assertEquals(TurnPhase.LOAD, TurnPhases.phase(marks))
        assertNull(TurnPhases.readLabel(marks, send + 5_000L))
        assertEquals("Load: 5.00s", TurnPhases.loadLabel(marks, send + 5_000L))
        marks = TurnPhases.onStatus(marks, InferenceStatus.WARMING_UP, send + 8_923L)
        assertEquals("Read: 1.00s", TurnPhases.readLabel(marks, send + 9_923L))
        marks = TurnPhases.onPrefill(marks, send + 9_118L)
        assertEquals(TurnPhase.READ, TurnPhases.phase(marks))
        // The live read stops at the prefill event; it does not keep counting to the first token.
        assertEquals("Read: 0.19s", TurnPhases.readLabel(marks, send + 9_118L))
        assertEquals("Read: 0.19s", TurnPhases.readLabel(marks, send + 9_500L))
        marks = TurnPhases.onFirstToken(marks, send + 9_120L)
        assertEquals(195L, TurnPhases.measuredReadMs(marks))
        // Load is the clock's own 8.92 s, not the engine's separate figure.
        assertEquals(8_923L, TurnPhases.measuredLoadMs(marks))
    }

    @Test
    fun finishedReadIsTheFigureTheLiveClockEnded() {
        val marks = TurnPhases.onFirstToken(
            TurnPhases.onPrefill(TurnPhases.onRouted(TurnPhases.begin(1_000L), 1_050L), 1_420L),
            1_430L,
        )
        val live = TurnPhases.readLabel(marks, 9_000L)
        assertEquals("Read: 0.42s", live)
        // 26 tokens in the measured 420 ms; the engine's smaller figure is not used.
        assertEquals("Read: 26 tok $bullet 0.42s $bullet $bolt 61.9 t/s", TurnPhases.readFinishedLabel(26, TurnPhases.measuredReadMs(marks)))
    }

    @Test
    fun aPrefillOnATurnTheDaemonCalledALoadEndsTheLoadWithAReadOfNothing() {
        // The daemon said Load, but the worker found the model resident and sent no WARMING_UP.
        var marks = TurnPhases.onStatus(TurnPhases.begin(1_000L), InferenceStatus.LOADING_WEIGHTS, 1_060L)
        marks = TurnPhases.onPrefill(marks, 1_700L)
        assertEquals(0L, TurnPhases.measuredReadMs(marks))
        assertEquals(700L, TurnPhases.measuredLoadMs(marks))
        assertEquals(TurnPhase.READ, TurnPhases.phase(marks))
    }

    @Test
    fun aTurnThatNeverLoadedHasNoMeasuredLoad() {
        val marks = TurnPhases.onFirstToken(TurnPhases.onRouted(TurnPhases.begin(1_000L), 1_040L), 1_500L)
        assertEquals(0L, TurnPhases.measuredLoadMs(marks))
        assertEquals(500L, TurnPhases.measuredReadMs(marks))
    }

    @Test
    fun phaseStatusLabelMapsEnginePreparationPhases() {
        assertEquals("Loading model weights...", TurnPhases.phaseStatusLabel(InferenceStatus.LOADING_WEIGHTS))
        assertEquals("Compiling shaders...", TurnPhases.phaseStatusLabel(InferenceStatus.COMPILING_SHADERS))
        assertEquals("Warming up engine...", TurnPhases.phaseStatusLabel(InferenceStatus.WARMING_UP))
        assertEquals("Reading prompt...", TurnPhases.phaseStatusLabel(InferenceStatus.WARMING_UP, cloudTurn = true))
        assertEquals(
            "Reading prompt... 120/480",
            TurnPhases.phaseStatusLabel(InferenceStatus.WARMING_UP, cloudTurn = true, promptRead = "120/480"),
        )
        assertNull(TurnPhases.phaseStatusLabel(InferenceStatus.GENERATING))
        assertNull(TurnPhases.phaseStatusLabel(InferenceStatus.IDLE))
        assertNull(TurnPhases.phaseStatusLabel(InferenceStatus.WORKER_ALIVE))
    }

    @Test
    fun idleMarksHaveNoLabels() {
        val marks = TurnPhaseMarks()
        assertNull(TurnPhases.readLabel(marks, 50L))
        assertNull(TurnPhases.assistantLabel(marks, 50L))
        assertNull(TurnPhases.finish(marks, 50L, 0))
    }

    @Test
    fun warmModelNeverShowsLoad() {
        // A WARMING_UP with no load before it must not start a Load clock.
        val warmingOnly = run(InferenceStatus.WARMING_UP to 1_100L)
        assertFalse(warmingOnly.hadLoad)
        assertEquals(TurnPhase.READ, TurnPhases.phase(warmingOnly))
        assertNull(TurnPhases.loadLabel(warmingOnly, 5_000L))
        assertEquals("Read: 4.00s", TurnPhases.readLabel(warmingOnly, 5_000L))

        val generating = TurnPhases.onFirstToken(warmingOnly, 4_000L)
        assertNull(TurnPhases.loadLabel(generating, 9_000L))
        assertEquals("Read: 3.00s", TurnPhases.readLabel(generating, 9_000L))
        assertEquals("Gen: 5.00s", TurnPhases.assistantLabel(generating, 9_000L))
    }

    @Test
    fun warmTurnReadsFromSendUntilTheFirstToken() {
        val marks = run(InferenceStatus.GENERATING to 3_000L)
        assertEquals(1_000L, TurnPhases.readStartMs(marks))
        assertEquals("Read: 2.00s", TurnPhases.readLabel(marks, 3_000L))
        // Frozen once generation starts.
        assertEquals("Read: 2.00s", TurnPhases.readLabel(marks, 8_000L))
        assertEquals("Gen: 0.50s", TurnPhases.assistantLabel(marks, 3_500L))
    }

    @Test
    fun coldLoadShowsLoadThenReadThenGen() {
        var marks = TurnPhases.begin(1_000L)

        marks = TurnPhases.onStatus(marks, InferenceStatus.LOADING_WEIGHTS, 1_100L)
        marks = TurnPhases.onStatus(marks, InferenceStatus.COMPILING_SHADERS, 1_200L)
        assertEquals(TurnPhase.LOAD, TurnPhases.phase(marks))
        assertEquals("Load: 0.50s", TurnPhases.loadLabel(marks, 1_500L))
        assertNull("no Read clock while loading", TurnPhases.readLabel(marks, 1_500L))

        marks = TurnPhases.onStatus(marks, InferenceStatus.WARMING_UP, 4_000L)
        assertEquals(TurnPhase.READ, TurnPhases.phase(marks))
        assertEquals(4_000L, TurnPhases.readStartMs(marks))
        assertEquals("Load: 3.00s", TurnPhases.loadLabel(marks, 9_000L))
        assertEquals("Read: 2.50s", TurnPhases.readLabel(marks, 6_500L))
        assertNull("Gen waits for the first token", TurnPhases.genLabel(marks, 6_500L))

        marks = TurnPhases.onStatus(marks, InferenceStatus.GENERATING, 7_000L)
        assertEquals(TurnPhase.GENERATE, TurnPhases.phase(marks))
        assertEquals("Read: 3.00s", TurnPhases.readLabel(marks, 9_000L))
        assertEquals("Load: 3.00s $bullet Gen: 2.00s", TurnPhases.assistantLabel(marks, 9_000L))
    }

    @Test
    fun clocksNeverOverlap() {
        val marks = run(
            InferenceStatus.LOADING_WEIGHTS to 1_100L,
            InferenceStatus.WARMING_UP to 3_100L,
            InferenceStatus.GENERATING to 5_100L,
        )
        // wait 1_000 .. read 3_100 .. gen 5_100
        assertEquals("Load: 2.10s", TurnPhases.loadLabel(marks, 9_000L))
        assertEquals("Read: 2.00s", TurnPhases.readLabel(marks, 9_000L))
        assertEquals("Gen: 3.90s", TurnPhases.genLabel(marks, 9_000L))
    }

    @Test
    fun loadWithNoWarmupFreezesAtTheFirstToken() {
        val marks = TurnPhases.onFirstToken(run(InferenceStatus.LOADING_WEIGHTS to 1_100L), 4_000L)
        assertEquals("Load: 3.00s $bullet Gen: 0.20s", TurnPhases.assistantLabel(marks, 4_200L))
        assertEquals("Read: 0.00s", TurnPhases.readLabel(marks, 4_200L))
    }

    @Test
    fun aLateLoadStatusAfterGenerationStartedAddsNoLoad() {
        val generating = run(InferenceStatus.GENERATING to 2_000L)
        val late = TurnPhases.onStatus(
            TurnPhases.onStatus(generating, InferenceStatus.LOADING_WEIGHTS, 7_000L),
            InferenceStatus.WORKER_ALIVE,
            7_200L,
        )
        assertEquals("Gen: 5.20s", TurnPhases.assistantLabel(late, 7_200L))
    }

    @Test
    fun aLateGeneratingStatusAfterTheFirstTokenKeepsTheTokenTime() {
        val token = TurnPhases.onFirstToken(TurnPhases.begin(500L), 800L)
        val status = TurnPhases.onStatus(token, InferenceStatus.GENERATING, 1_200L)
        assertEquals(800L, status.generateStartedAtMs)
        assertEquals("Gen: 0.20s", TurnPhases.assistantLabel(status, 1_000L))
    }

    @Test
    fun newAttemptStartsOver() {
        val again = TurnPhases.begin(900L)
        assertEquals(TurnPhase.READ, TurnPhases.phase(again))
        assertEquals(0L, again.generateStartedAtMs)
        assertFalse(again.hadLoad)
        assertNull(TurnPhases.assistantLabel(again, 1_000L))
        val loaded = TurnPhases.onStatus(again, InferenceStatus.LOADING_WEIGHTS, 1_000L)
        assertEquals("Load: 0.10s", TurnPhases.loadLabel(loaded, 1_000L))
    }

    @Test
    fun liveLinesUseHundredthsAndNoSpinner() {
        val loading = run(InferenceStatus.LOADING_WEIGHTS to 4_000L, start = 4_000L)
        val seen = (0..3).map { TurnPhases.loadLabel(loading, 4_000L + it * 100L) }
        assertEquals(listOf("Load: 0.00s", "Load: 0.10s", "Load: 0.20s", "Load: 0.30s"), seen)
    }

    @Test
    fun genLineAddsRateOnlyWithTokensAndTime() {
        val generating = run(InferenceStatus.GENERATING to 4_000L)
        assertEquals("Gen: 2.50s $bullet $bolt 10.0 t/s", TurnPhases.genLabel(generating, 6_500L, 25))
        assertEquals("Gen: 0.00s", TurnPhases.genLabel(generating, 4_000L, 25))
        assertEquals("Gen: 2.50s", TurnPhases.genLabel(generating, 6_500L, 0))
    }

    @Test
    fun sampleHoldsUntilTheNextTenth() {
        val first = TurnPhases.nextSample(null, 6_500L, 10)
        val held = TurnPhases.nextSample(first, 6_599L, 40)
        assertEquals(first, held)
        assertEquals(TimerSample(6_600L, 40), TurnPhases.nextSample(held, 6_600L, 40))
    }

    @Test
    fun finishedClockKeepsTheLiveSplit() {
        val marks = run(
            InferenceStatus.LOADING_WEIGHTS to 1_100L,
            InferenceStatus.WARMING_UP to 5_000L,
            InferenceStatus.GENERATING to 9_000L,
        )
        val now = 9_400L
        val live = TurnPhases.assistantLabel(marks, now, 12)
        val frozen = TurnPhases.finish(marks, now, 12)
        assertEquals("Load: 4.00s $bullet Gen: 0.40s $bullet $bolt 30.0 t/s", live)
        assertEquals(4_000L, frozen!!.loadDurationMs)
        assertEquals(4_400L, frozen.latencyMs)
        assertEquals(30f, frozen.tokensPerSec, 0.01f)
        assertEquals(live, TurnPhases.finishedLabel(frozen.loadDurationMs, frozen.latencyMs, frozen.tokensPerSec))
    }

    @Test
    fun finishedWarmTurnSaysGenOnly() {
        val marks = run(InferenceStatus.GENERATING to 1_200L)
        val frozen = TurnPhases.finish(marks, 1_500L, 3)
        assertEquals(0L, frozen!!.loadDurationMs)
        assertEquals(300L, frozen.latencyMs)
        assertEquals(
            "Gen: 0.30s $bullet $bolt 10.0 t/s",
            TurnPhases.finishedLabel(frozen.loadDurationMs, frozen.latencyMs, frozen.tokensPerSec),
        )
    }

    @Test
    fun finishIsNullWhileTheTurnOnlyReads() {
        assertNull(TurnPhases.finish(TurnPhases.begin(1_000L), 1_500L, 0))
    }

    @Test
    fun readFinishedLabelUsesTokensTimeAndRate() {
        assertEquals("Read: 12 tok $bullet 0.04s $bullet $bolt 300.0 t/s", TurnPhases.readFinishedLabel(12, 40L))
        assertEquals("Read: 12 tok", TurnPhases.readFinishedLabel(12, 0L))
        assertEquals("Read: 0.04s", TurnPhases.readFinishedLabel(0, 40L))
        assertNull(TurnPhases.readFinishedLabel(0, 0L))
    }

    @Test
    fun runtimeClockSplitsDecodeFromTheRead() {
        // Phone 2026-10-22: Load 6.4s, 968 out, 43.5s. A 1.5 s read before the first token leaves 42 s of decode.
        val clock = TurnPhases.runtimeClock(6_400L, 43_500L, 1_500L, 968)
        assertEquals(6_400L, clock!!.loadDurationMs)
        assertEquals(48_400L, clock.latencyMs)
        assertEquals(23.0f, clock.tokensPerSec, 0.01f)
        assertEquals(
            "Load: 6.40s $bullet Gen: 42.00s $bullet $bolt 23.0 t/s",
            TurnPhases.finishedLabel(clock.loadDurationMs, clock.latencyMs, clock.tokensPerSec),
        )
    }

    @Test
    fun runtimeClockWithoutFirstTokenTimeKeepsTheWholeDuration() {
        val clock = TurnPhases.runtimeClock(0L, 43_500L, 0L, 968)
        assertEquals(0L, clock!!.loadDurationMs)
        assertEquals(43_500L, clock.latencyMs)
        assertEquals(22.3f, clock.tokensPerSec, 0.01f)
        assertEquals(43_500L, TurnPhases.decodeMs(43_500L, 43_500L))
        assertEquals(43_500L, TurnPhases.decodeMs(43_500L, 99_000L))
    }

    @Test
    fun apiClockUsesTheServerGenerationAndLeavesOutTheFirstToken() {
        // llama.cpp predicted_per_second is (predicted_n - 1) / predicted_ms.
        val clock = TurnPhases.apiClock(ttftMs = 400L, generationMs = 661L, completionTokens = 35)
        assertEquals(400L, clock!!.loadDurationMs)
        assertEquals(1_061L, clock.latencyMs)
        assertEquals(51.4f, clock.tokensPerSec, 0.01f)
        assertEquals(
            "TTFT: 0.40s $bullet Gen: 0.66s $bullet $bolt 51.4 t/s",
            TurnPhases.finishedLabel(clock.loadDurationMs, clock.latencyMs, clock.tokensPerSec, lead = "TTFT"),
        )
        assertNull(TurnPhases.apiClock(0L, 0L, 35))
    }

    @Test
    fun runtimeClockIsNullWhenTheRuntimePublishedNoWindow() {
        assertNull(TurnPhases.runtimeClock(0L, 0L, 0L, 10))
    }

    @Test
    fun finishedLabelSaysWhenTheReplyHitTheTokenCap() {
        val plain = TurnPhases.finishedLabel(0L, 5_000L, 20f)
        assertFalse(plain.contains("max tokens"))
        assertEquals(plain, TurnPhases.finishedLabel(0L, 5_000L, 20f, "STOP"))
        assertEquals(plain, TurnPhases.finishedLabel(0L, 5_000L, 20f, null))
        assertTrue(TurnPhases.finishedLabel(0L, 5_000L, 20f, "LENGTH").endsWith("Hit max tokens"))
    }
}
