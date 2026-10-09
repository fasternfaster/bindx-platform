package org.bindx.chat.ui.components

import org.bindx.core.InferenceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BubbleTurnTimerTest {
    @Test
    fun waitingTurnStartsAsLoadTimer() {
        val marks = BubbleTurnTimer.beginLoad(1_000L)
        assertEquals(BubbleTimerPhase.LOAD, BubbleTurnTimer.phase(marks))
        assertEquals("- Loading: 0.0s", BubbleTurnTimer.label(marks, 1_000L))
        assertEquals("- Loading: 1.2s", BubbleTurnTimer.label(marks, 2_200L))
    }

    @Test
    fun loadPhasesKeepTheLoadTimer() {
        var marks = BubbleTurnTimer.beginLoad(100L)
        for (code in listOf(
            InferenceStatus.LOADING_WEIGHTS,
            InferenceStatus.COMPILING_SHADERS,
            InferenceStatus.WARMING_UP,
            InferenceStatus.IDLE,
            5, // liveness beat is not a phase and must not switch the slot
        )) {
            marks = BubbleTurnTimer.onHubStatus(marks, code, 1_500L)
        }
        assertEquals(BubbleTimerPhase.LOAD, BubbleTurnTimer.phase(marks))
        assertEquals(0L, marks.generateStartedAtMs)
        assertEquals("\\ Loading: 1.4s", BubbleTurnTimer.label(marks, 1_500L))
    }

    @Test
    fun generatingFreezesLoadAndCountsBesideIt() {
        val waiting = BubbleTurnTimer.beginLoad(1_000L)
        val generating = BubbleTurnTimer.onHubStatus(waiting, InferenceStatus.GENERATING, 4_000L)
        assertEquals("Loading: 3.0s | Generating: 0.0s", BubbleTurnTimer.label(generating, 4_000L))
        assertEquals("Loading: 3.0s / Generating: 2.5s", BubbleTurnTimer.label(generating, 6_500L))
        val lateLoad = BubbleTurnTimer.onHubStatus(generating, InferenceStatus.LOADING_WEIGHTS, 7_000L)
        val lateBeat = BubbleTurnTimer.onHubStatus(lateLoad, 5, 7_200L)
        assertEquals("Loading: 3.0s | Generating: 3.2s", BubbleTurnTimer.label(lateBeat, 7_200L))
        assertEquals(4_000L, lateBeat.generateStartedAtMs)
    }

    @Test
    fun firstTokenSwitchesBeforeStatusCode() {
        val waiting = BubbleTurnTimer.beginLoad(500L)
        val token = BubbleTurnTimer.onFirstToken(waiting, 800L)
        assertEquals(BubbleTimerPhase.GENERATE, BubbleTurnTimer.phase(token))
        assertEquals("Loading: 0.3s - Generating: 0.2s", BubbleTurnTimer.label(token, 1_000L))
        val status = BubbleTurnTimer.onHubStatus(token, InferenceStatus.GENERATING, 1_200L)
        assertEquals(800L, status.generateStartedAtMs)
    }

    @Test
    fun generatingWithNoPriorWaitStillStartsTheSlot() {
        val marks = BubbleTurnTimer.onHubStatus(BubbleTimerMarks(), InferenceStatus.GENERATING, 10L)
        assertEquals(10L, marks.waitStartedAtMs)
        assertEquals("Loading: 0.0s | Generating: 0.0s", BubbleTurnTimer.label(marks, 10L))
    }

    @Test
    fun retryBeginsANewLoadTimer() {
        val generating = BubbleTurnTimer.onHubStatus(
            BubbleTurnTimer.beginLoad(100L),
            InferenceStatus.GENERATING,
            400L,
        )
        val again = BubbleTurnTimer.beginLoad(900L)
        assertEquals(BubbleTimerPhase.LOAD, BubbleTurnTimer.phase(again))
        assertEquals(0L, again.generateStartedAtMs)
        assertEquals("- Loading: 0.1s", BubbleTurnTimer.label(again, 1_000L))
        assertEquals(400L, generating.generateStartedAtMs)
    }

    @Test
    fun idleMarksHaveNoLabel() {
        assertNull(BubbleTurnTimer.label(BubbleTimerMarks(), 50L))
    }

    @Test
    fun spinnerCyclesInFrontOfTheTitleThatIsCounting() {
        val loading = BubbleTurnTimer.beginLoad(4_000L)
        val frames = (0L..3L).map { step ->
            BubbleTurnTimer.label(loading, 4_000L + step * 100L)!!.first()
        }
        assertEquals(listOf('|', '/', '-', '\\'), frames)
        val generating = BubbleTurnTimer.onHubStatus(loading, InferenceStatus.GENERATING, 5_000L)
        val line = BubbleTurnTimer.label(generating, 5_300L)
        assertEquals("Loading: 1.0s / Generating: 0.3s", line)
    }

    @Test
    fun tokensPerSecondUsesTokensOverGeneratingTime() {
        val generating = BubbleTurnTimer.onHubStatus(
            BubbleTurnTimer.beginLoad(1_000L),
            InferenceStatus.GENERATING,
            4_000L,
        )
        assertEquals(
            "Loading: 3.0s / Generating: 2.5s 10.0 t/s",
            BubbleTurnTimer.label(generating, 6_500L, 25),
        )
        assertEquals(
            "Loading: 3.0s | Generating: 0.0s",
            BubbleTurnTimer.label(generating, 4_000L, 25),
        )
        assertEquals(
            "Loading: 3.0s / Generating: 2.5s",
            BubbleTurnTimer.label(generating, 6_500L, 0),
        )
    }

    @Test
    fun numbersHoldInsideOneTenth() {
        val generating = BubbleTurnTimer.onHubStatus(
            BubbleTurnTimer.beginLoad(1_000L),
            InferenceStatus.GENERATING,
            4_000L,
        )
        val first = BubbleTurnTimer.nextSample(null, 6_500L, 10)
        val held = BubbleTurnTimer.nextSample(first, 6_599L, 40)
        assertEquals(first, held)
        assertEquals(
            "Loading: 3.0s / Generating: 2.5s 4.0 t/s",
            BubbleTurnTimer.label(generating, held.nowMs, held.tokensSent),
        )
        val next = BubbleTurnTimer.nextSample(held, 6_600L, 40)
        assertEquals(TimerSample(6_600L, 40), next)
        assertEquals(
            "Loading: 3.0s - Generating: 2.6s 15.4 t/s",
            BubbleTurnTimer.label(generating, next.nowMs, next.tokensSent),
        )
    }
}
