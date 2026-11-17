package org.bindx.chat.ui.components

import org.bindx.chat.data.MessageNode
import org.bindx.core.InferenceStatus
import org.bindx.runtime.common.stats.TurnPhases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageNodeTurnClockTest {
    @Test
    fun newAttemptDropsFinishedTimings() {
        val node = MessageNode(sender = "AI", text = "old answer")
        node.latencyMs = 4_200L
        node.loadDurationMs = 1_100L
        node.tokensPerSec = 12.5f
        node.bubbleTokensSent = 40
        node.bubbleHadLoad = true
        node.bubbleReadStartedAtMs = 8_000L
        node.bubbleReadEndedAtMs = 8_500L
        node.bubbleAnswered = true
        node.beginBubbleLoad(9_000L)
        assertEquals(0L, node.bubbleReadEndedAtMs)
        assertFalse(node.bubbleAnswered)
        assertEquals(0L, node.latencyMs)
        assertEquals(0L, node.loadDurationMs)
        assertEquals(0f, node.tokensPerSec, 0f)
        assertEquals(0, node.bubbleTokensSent)
        assertFalse(node.bubbleHadLoad)
        assertEquals(0L, node.bubbleReadStartedAtMs)
        assertEquals(9_000L, node.bubbleWaitStartedAtMs)
    }

    @Test
    fun shiftReportsOnlyRealChanges() {
        val node = MessageNode(sender = "AI", text = "")
        node.beginBubbleLoad(1_000L)
        val marks = TurnPhases.onStatus(node.bubbleTimerMarks(), InferenceStatus.LOADING_WEIGHTS, 1_100L)
        assertTrue(node.shiftBubbleTimer(marks))
        assertFalse(node.shiftBubbleTimer(marks))
        val reading = TurnPhases.onStatus(marks, InferenceStatus.WARMING_UP, 2_000L)
        assertTrue(node.shiftBubbleTimer(reading))
        assertEquals(2_000L, node.bubbleReadStartedAtMs)
    }

    @Test
    fun freezeCopiesTheLiveSplitOntoThePillFields() {
        val node = MessageNode(sender = "AI", text = "hi")
        node.beginBubbleLoad(1_000L)
        node.shiftBubbleTimer(
            TurnPhases.onStatus(
                TurnPhases.onStatus(
                    TurnPhases.onStatus(node.bubbleTimerMarks(), InferenceStatus.LOADING_WEIGHTS, 1_100L),
                    InferenceStatus.WARMING_UP,
                    5_000L,
                ),
                InferenceStatus.GENERATING,
                9_000L,
            ),
        )
        assertTrue(node.freezeBubbleClock(9_400L, 12))
        assertEquals(4_000L, node.loadDurationMs)
        assertEquals(30f, node.tokensPerSec, 0.01f)
        assertEquals("Load: 4.00s \u2022 Gen: 0.40s \u2022 \u26A1 30.0 t/s", TurnPhases.finishedLabel(node.loadDurationMs, node.latencyMs, node.tokensPerSec))
    }

    @Test
    fun routingAndPrefillMoveTheMarksAndTheStoredReadMatchesTheLiveClock() {
        val node = MessageNode(sender = "AI", text = "")
        node.beginBubbleLoad(1_000L)
        assertEquals(null, TurnPhases.readLabel(node.bubbleTimerMarks(), 2_500L))
        node.shiftBubbleTimer(TurnPhases.onRouted(node.bubbleTimerMarks(), 1_050L))
        assertTrue(node.bubbleAnswered)
        assertEquals("Read: 1.50s", TurnPhases.readLabel(node.bubbleTimerMarks(), 2_500L))
        val stopped = TurnPhases.onPrefill(node.bubbleTimerMarks(), 1_400L)
        assertTrue(node.shiftBubbleTimer(stopped))
        assertEquals(1_400L, node.bubbleReadEndedAtMs)
        assertEquals(400L, TurnPhases.measuredReadMs(node.bubbleTimerMarks()))
        assertEquals("Read: 0.40s", TurnPhases.readLabel(node.bubbleTimerMarks(), 9_000L))
    }

    @Test
    fun freezeIsFalseWhileOnlyReading() {
        val node = MessageNode(sender = "AI", text = "")
        node.beginBubbleLoad(1_000L)
        assertFalse(node.freezeBubbleClock(1_500L, 0))
        assertEquals(0L, node.latencyMs)
    }

    @Test
    fun runtimeClockCopiesLoadGenAndRate() {
        val node = MessageNode(sender = "AI", text = "hi")
        assertTrue(node.applyRuntimeClock(6_400L, 43_500L, 1_500L, 968))
        assertEquals(6_400L, node.loadDurationMs)
        assertEquals(48_400L, node.latencyMs)
        assertEquals(23.0f, node.tokensPerSec, 0.01f)
    }

    @Test
    fun pauseClearsTheSegmentClockAndKeepsTheWait() {
        val node = MessageNode(sender = "AI", text = "partial")
        node.beginBubbleLoad(1_000L)
        node.bubbleGenerateStartedAtMs = 1_400L
        node.bubbleReadStartedAtMs = 1_200L
        node.bubbleReadEndedAtMs = 1_400L
        node.bubbleTokensSent = 8
        node.latencyMs = 500L
        node.loadDurationMs = 100L
        node.tokensPerSec = 12f
        node.prefillMs = 40L
        node.promptTokens = 9
        node.completionTokens = 8
        node.bubbleHadLoad = true
        node.workStartedAtMs = 1_000L
        node.pauseGenerationClock()
        assertEquals(1_000L, node.bubbleWaitStartedAtMs)
        assertEquals(1_000L, node.workStartedAtMs)
        assertEquals(0L, node.bubbleGenerateStartedAtMs)
        assertEquals(0L, node.bubbleReadStartedAtMs)
        assertEquals(0L, node.bubbleReadEndedAtMs)
        assertEquals(0, node.bubbleTokensSent)
        assertEquals(0L, node.latencyMs)
        assertEquals(0L, node.loadDurationMs)
        assertEquals(0f, node.tokensPerSec, 0f)
        assertEquals(0L, node.prefillMs)
        assertEquals(0, node.promptTokens)
        assertEquals(0, node.completionTokens)
        assertFalse(node.bubbleHadLoad)
    }

    @Test
    fun runtimeClockIsFalseWhenTheRuntimePublishedNoWindow() {
        val node = MessageNode(sender = "AI", text = "hi")
        assertFalse(node.applyRuntimeClock(0L, 0L, 0L, 10))
        assertEquals(0L, node.latencyMs)
    }
}
