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
        assertEquals("Load: 0.0s", BubbleTurnTimer.label(marks, 1_000L))
        assertEquals("Load: 1.2s", BubbleTurnTimer.label(marks, 2_200L))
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
        assertEquals("Load: 1.4s", BubbleTurnTimer.label(marks, 1_500L))
    }

    @Test
    fun generatingStatusSwitchesTheSameSlotUntilTheTurnEnds() {
        val waiting = BubbleTurnTimer.beginLoad(1_000L)
        val generating = BubbleTurnTimer.onHubStatus(waiting, InferenceStatus.GENERATING, 4_000L)
        assertEquals("Gen: 0.0s", BubbleTurnTimer.label(generating, 4_000L))
        assertEquals("Gen: 2.5s", BubbleTurnTimer.label(generating, 6_500L))
        val lateLoad = BubbleTurnTimer.onHubStatus(generating, InferenceStatus.LOADING_WEIGHTS, 7_000L)
        val lateBeat = BubbleTurnTimer.onHubStatus(lateLoad, 5, 7_200L)
        assertEquals("Gen: 3.2s", BubbleTurnTimer.label(lateBeat, 7_200L))
        assertEquals(4_000L, lateBeat.generateStartedAtMs)
    }

    @Test
    fun firstTokenSwitchesBeforeStatusCode() {
        val waiting = BubbleTurnTimer.beginLoad(500L)
        val token = BubbleTurnTimer.onFirstToken(waiting, 800L)
        assertEquals(BubbleTimerPhase.GENERATE, BubbleTurnTimer.phase(token))
        assertEquals("Gen: 0.2s", BubbleTurnTimer.label(token, 1_000L))
        val status = BubbleTurnTimer.onHubStatus(token, InferenceStatus.GENERATING, 1_200L)
        assertEquals(800L, status.generateStartedAtMs)
    }

    @Test
    fun generatingWithNoPriorWaitStillStartsTheSlot() {
        val marks = BubbleTurnTimer.onHubStatus(BubbleTimerMarks(), InferenceStatus.GENERATING, 10L)
        assertEquals(10L, marks.waitStartedAtMs)
        assertEquals("Gen: 0.0s", BubbleTurnTimer.label(marks, 10L))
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
        assertEquals("Load: 0.1s", BubbleTurnTimer.label(again, 1_000L))
        assertEquals(400L, generating.generateStartedAtMs)
    }

    @Test
    fun idleMarksHaveNoLabel() {
        assertNull(BubbleTurnTimer.label(BubbleTimerMarks(), 50L))
    }
}
