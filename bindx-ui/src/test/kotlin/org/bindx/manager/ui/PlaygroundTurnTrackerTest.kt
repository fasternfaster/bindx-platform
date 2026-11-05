package org.bindx.manager.ui

import org.bindx.core.InferenceStatus
import org.bindx.manager.ui.components.playground.ChatRole
import org.bindx.manager.ui.components.playground.PlaygroundChatMessage
import org.bindx.manager.ui.components.playground.PlaygroundTurnTracker
import org.bindx.manager.ui.components.playground.applyTurnClock
import org.bindx.runtime.common.stats.TurnPhase
import org.bindx.runtime.common.stats.TurnPhases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaygroundTurnTrackerTest {
    @Test
    fun coldLoadRunsLoadThenReadThenGenerate() {
        val t = PlaygroundTurnTracker(1_000L)
        assertEquals(TurnPhase.READ, t.phase)
        assertTrue(t.onStatus(InferenceStatus.LOADING_WEIGHTS, 1_100L))
        assertEquals(TurnPhase.LOAD, t.phase)
        assertTrue(t.onStatus(InferenceStatus.WARMING_UP, 3_000L))
        assertEquals(TurnPhase.READ, t.phase)
        assertTrue(t.onFirstToken(4_000L))
        assertEquals(TurnPhase.GENERATE, t.phase)
        assertTrue(t.marks.hadLoad)
    }

    @Test
    fun warmModelNeverEntersLoad() {
        val t = PlaygroundTurnTracker(1_000L)
        // The answer itself is news, but a warm-up with no load before it starts no Load clock.
        assertTrue(t.onStatus(InferenceStatus.WARMING_UP, 1_100L))
        assertEquals(TurnPhase.READ, t.phase)
        assertFalse(t.onStatus(InferenceStatus.WARMING_UP, 1_200L))
        assertTrue(t.onStatus(InferenceStatus.GENERATING, 1_500L))
        assertEquals(TurnPhase.GENERATE, t.phase)
        assertFalse(t.marks.hadLoad)
    }

    @Test
    fun readIsPublishedOnlyOnceTheEngineReportsIt() {
        val t = PlaygroundTurnTracker(1_000L)
        assertNull(t.readSoFar())
        t.onRouted(1_050L)
        t.onPrefill(promptTokens = 120, nowMs = 1_900L)
        val read = t.readSoFar()!!
        assertEquals(120, read.promptTokens)
        assertEquals("the read the clock showed, from Send to the prefill event", 900L, read.readMs)
    }

    @Test
    fun coldLoadShowsNothingUntilTheRuntimeAnswersAndReadStopsAtPrefill() {
        val t = PlaygroundTurnTracker(1_000L)
        assertNull(TurnPhases.readLabel(t.marks, 2_500L))
        assertTrue(t.onStatus(InferenceStatus.LOADING_WEIGHTS, 1_060L))
        assertNull(TurnPhases.readLabel(t.marks, 4_000L))
        assertTrue(t.onStatus(InferenceStatus.WARMING_UP, 9_000L))
        assertTrue(t.onPrefill(promptTokens = 26, nowMs = 9_300L))
        assertEquals(300L, t.readSoFar()!!.readMs)
        assertEquals("Read: 0.30s", TurnPhases.readLabel(t.marks, 10_000L))
        assertTrue(t.onFirstToken(9_320L))
        val metrics = t.readSoFar()!!.copy(loadMs = 1L).withMeasuredPhases(t.marks)
        assertEquals(300L, metrics.readMs)
        assertEquals(8_000L, metrics.loadMs)
    }

    @Test
    fun applyTurnClockWritesMarksAndReadOntoTheReplyOnlyWhenTheyChange() {
        val t = PlaygroundTurnTracker(1_000L)
        val list = mutableListOf(
            PlaygroundChatMessage(role = ChatRole.USER, text = "hi"),
            PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "", isStreaming = true),
        )
        list.applyTurnClock(1, t)
        assertEquals(t.marks, list[1].phaseMarks)
        val untouched = list[1]
        list.applyTurnClock(1, t)
        assertTrue("no change means the same row instance", untouched === list[1])
        t.onRouted(1_000L)
        t.onPrefill(10, 1_250L)
        list.applyTurnClock(1, t)
        assertEquals(250L, list[1].metrics!!.readMs)
        list.applyTurnClock(7, t) // out of range is ignored
        assertEquals(2, list.size)
    }
}
