package org.bindx.chat.ui.components

import org.bindx.chat.data.MessageNode
import org.bindx.core.InferenceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleTurnTimerTest {
    @Test
    fun waitingTurnStaysBlankUntilALoadPhase() {
        val marks = BubbleTurnTimer.beginLoad(1_000L)
        assertEquals(BubbleTimerPhase.LOAD, BubbleTurnTimer.phase(marks))
        assertFalse(marks.hadLoad)
        assertNull(BubbleTurnTimer.label(marks, 1_000L))
        assertNull(BubbleTurnTimer.label(marks, 2_200L))
    }

    @Test
    fun loadPhasesShowLoadAndKeepIt() {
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
        assertTrue(marks.hadLoad)
        assertEquals(0L, marks.generateStartedAtMs)
        assertEquals("Load: 1.40s", BubbleTurnTimer.label(marks, 1_500L))
    }

    @Test
    fun generatingFreezesLoadAndCountsBesideIt() {
        val waiting = BubbleTurnTimer.onHubStatus(
            BubbleTurnTimer.beginLoad(1_000L),
            InferenceStatus.LOADING_WEIGHTS,
            1_000L,
        )
        val generating = BubbleTurnTimer.onHubStatus(waiting, InferenceStatus.GENERATING, 4_000L)
        assertEquals("Load: 3.00s • Gen: 0.00s", BubbleTurnTimer.label(generating, 4_000L))
        assertEquals("Load: 3.00s • Gen: 2.50s", BubbleTurnTimer.label(generating, 6_500L))
        val lateLoad = BubbleTurnTimer.onHubStatus(generating, InferenceStatus.LOADING_WEIGHTS, 7_000L)
        val lateBeat = BubbleTurnTimer.onHubStatus(lateLoad, 5, 7_200L)
        assertEquals("Load: 3.00s • Gen: 3.20s", BubbleTurnTimer.label(lateBeat, 7_200L))
        assertEquals(4_000L, lateBeat.generateStartedAtMs)
    }

    @Test
    fun warmTurnOmitsLoad() {
        val generating = BubbleTurnTimer.onHubStatus(
            BubbleTurnTimer.beginLoad(1_000L),
            InferenceStatus.GENERATING,
            1_200L,
        )
        assertFalse(generating.hadLoad)
        assertEquals("Gen: 0.30s", BubbleTurnTimer.label(generating, 1_500L))
        assertEquals("Gen: 0.30s • ⚡ 10.0 t/s", BubbleTurnTimer.label(generating, 1_500L, 3))
    }

    @Test
    fun firstTokenSwitchesBeforeStatusCode() {
        val waiting = BubbleTurnTimer.onHubStatus(
            BubbleTurnTimer.beginLoad(500L),
            InferenceStatus.WARMING_UP,
            500L,
        )
        val token = BubbleTurnTimer.onFirstToken(waiting, 800L)
        assertEquals(BubbleTimerPhase.GENERATE, BubbleTurnTimer.phase(token))
        assertEquals("Load: 0.30s • Gen: 0.20s", BubbleTurnTimer.label(token, 1_000L))
        val status = BubbleTurnTimer.onHubStatus(token, InferenceStatus.GENERATING, 1_200L)
        assertEquals(800L, status.generateStartedAtMs)
    }

    @Test
    fun firstTokenWithoutLoadOmitsLoad() {
        val token = BubbleTurnTimer.onFirstToken(BubbleTurnTimer.beginLoad(500L), 800L)
        assertEquals("Gen: 0.20s", BubbleTurnTimer.label(token, 1_000L))
    }

    @Test
    fun generatingWithNoPriorWaitOmitsLoad() {
        val marks = BubbleTurnTimer.onHubStatus(BubbleTimerMarks(), InferenceStatus.GENERATING, 10L)
        assertEquals(10L, marks.waitStartedAtMs)
        assertFalse(marks.hadLoad)
        assertEquals("Gen: 0.00s", BubbleTurnTimer.label(marks, 10L))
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
        assertFalse(again.hadLoad)
        assertNull(BubbleTurnTimer.label(again, 1_000L))
        val loaded = BubbleTurnTimer.onHubStatus(again, InferenceStatus.LOADING_WEIGHTS, 1_000L)
        assertEquals("Load: 0.10s", BubbleTurnTimer.label(loaded, 1_000L))
        assertEquals(400L, generating.generateStartedAtMs)
    }

    @Test
    fun newAttemptDropsFinishedTimings() {
        val node = MessageNode(sender = "AI", text = "old answer")
        node.latencyMs = 4_200L
        node.loadDurationMs = 1_100L
        node.tokensPerSec = 12.5f
        node.bubbleTokensSent = 40
        node.bubbleHadLoad = true
        node.beginBubbleLoad(9_000L)
        assertEquals(0L, node.latencyMs)
        assertEquals(0L, node.loadDurationMs)
        assertEquals(0f, node.tokensPerSec, 0f)
        assertEquals(0, node.bubbleTokensSent)
        assertFalse(node.bubbleHadLoad)
        assertEquals(9_000L, node.bubbleWaitStartedAtMs)
    }

    @Test
    fun idleMarksHaveNoLabel() {
        assertNull(BubbleTurnTimer.label(BubbleTimerMarks(), 50L))
    }

    @Test
    fun labelHasNoSpinner() {
        val loading = BubbleTurnTimer.onHubStatus(
            BubbleTurnTimer.beginLoad(4_000L),
            InferenceStatus.LOADING_WEIGHTS,
            4_000L,
        )
        val frames = (0L..3L).map { step ->
            BubbleTurnTimer.label(loading, 4_000L + step * 100L)
        }
        assertEquals(
            listOf("Load: 0.00s", "Load: 0.10s", "Load: 0.20s", "Load: 0.30s"),
            frames,
        )
        val generating = BubbleTurnTimer.onHubStatus(loading, InferenceStatus.GENERATING, 5_000L)
        assertEquals("Load: 1.00s • Gen: 0.30s", BubbleTurnTimer.label(generating, 5_300L))
    }

    @Test
    fun tokensPerSecondUsesTokensOverGeneratingTime() {
        val generating = BubbleTurnTimer.onHubStatus(
            BubbleTurnTimer.onHubStatus(
                BubbleTurnTimer.beginLoad(1_000L),
                InferenceStatus.LOADING_WEIGHTS,
                1_000L,
            ),
            InferenceStatus.GENERATING,
            4_000L,
        )
        assertEquals(
            "Load: 3.00s • Gen: 2.50s • ⚡ 10.0 t/s",
            BubbleTurnTimer.label(generating, 6_500L, 25),
        )
        assertEquals(
            "Load: 3.00s • Gen: 0.00s",
            BubbleTurnTimer.label(generating, 4_000L, 25),
        )
        assertEquals(
            "Load: 3.00s • Gen: 2.50s",
            BubbleTurnTimer.label(generating, 6_500L, 0),
        )
    }

    @Test
    fun numbersHoldInsideOneTenth() {
        val generating = BubbleTurnTimer.onHubStatus(
            BubbleTurnTimer.onHubStatus(
                BubbleTurnTimer.beginLoad(1_000L),
                InferenceStatus.COMPILING_SHADERS,
                1_000L,
            ),
            InferenceStatus.GENERATING,
            4_000L,
        )
        val first = BubbleTurnTimer.nextSample(null, 6_500L, 10)
        val held = BubbleTurnTimer.nextSample(first, 6_599L, 40)
        assertEquals(first, held)
        assertEquals(
            "Load: 3.00s • Gen: 2.50s • ⚡ 4.0 t/s",
            BubbleTurnTimer.label(generating, held.nowMs, held.tokensSent),
        )
        val next = BubbleTurnTimer.nextSample(held, 6_600L, 40)
        assertEquals(TimerSample(6_600L, 40), next)
        assertEquals(
            "Load: 3.00s • Gen: 2.60s • ⚡ 15.4 t/s",
            BubbleTurnTimer.label(generating, next.nowMs, next.tokensSent),
        )
    }

    @Test
    fun finishedClockKeepsTheLiveSplit() {
        // Warmup until the first token is the Load the bubble already showed.
        // Folding that window into Gen is what dropped ~30 t/s to ~1.5 t/s.
        val marks = BubbleTurnTimer.onFirstToken(
            BubbleTurnTimer.onHubStatus(
                BubbleTurnTimer.beginLoad(1_000L),
                InferenceStatus.WARMING_UP,
                1_000L,
            ),
            9_000L,
        )
        val now = 9_400L
        val tokens = 12
        val live = BubbleTurnTimer.label(marks, now, tokens)
        val frozen = BubbleTurnTimer.finish(marks, now, tokens)
        assertEquals("Load: 8.00s • Gen: 0.40s • ⚡ 30.0 t/s", live)
        assertEquals(8_000L, frozen!!.loadDurationMs)
        assertEquals(8_400L, frozen.latencyMs)
        assertEquals(30f, frozen.tokensPerSec, 0.01f)
        assertEquals(
            live,
            BubbleTurnTimer.finishedLabel(frozen.loadDurationMs, frozen.latencyMs, frozen.tokensPerSec),
        )

        val node = MessageNode(sender = "AI", text = "hi")
        node.bubbleWaitStartedAtMs = marks.waitStartedAtMs
        node.bubbleGenerateStartedAtMs = marks.generateStartedAtMs
        node.bubbleHadLoad = marks.hadLoad
        assertTrue(node.freezeBubbleClock(now, tokens))
        assertEquals(live, BubbleTurnTimer.finishedLabel(node.loadDurationMs, node.latencyMs, node.tokensPerSec))
    }

    @Test
    fun finishedWarmTurnSaysGen() {
        val marks = BubbleTurnTimer.onHubStatus(
            BubbleTurnTimer.beginLoad(1_000L),
            InferenceStatus.GENERATING,
            1_200L,
        )
        val frozen = BubbleTurnTimer.finish(marks, 1_500L, 3)
        assertEquals(0L, frozen!!.loadDurationMs)
        assertEquals(300L, frozen.latencyMs)
        assertEquals(
            "Gen: 0.30s • ⚡ 10.0 t/s",
            BubbleTurnTimer.finishedLabel(frozen.loadDurationMs, frozen.latencyMs, frozen.tokensPerSec),
        )
    }

    @Test
    fun userPrefillLineUsesTokensAndPrefillTime() {
        assertEquals("12 tok • 0.04s • ⚡ 300.0 t/s", userPrefillLabel(12, 40L))
        assertNull(userPrefillLabel(0, 0L))
    }

    @Test
    fun runtimeClockUsesTheInspectorWindow() {
        // Phone 2026-10-22: Inspector Load 6.4s, Gen 43.5s, 968 out, 22.3 t/s.
        val clock = BubbleTurnTimer.runtimeClock(6_400L, 43_500L, 968)
        assertEquals(6_400L, clock!!.loadDurationMs)
        assertEquals(49_900L, clock.latencyMs)
        assertEquals(22.3f, clock.tokensPerSec, 0.01f)
        assertEquals(
            "Load: 6.40s • Gen: 43.50s • ⚡ 22.3 t/s",
            BubbleTurnTimer.finishedLabel(clock.loadDurationMs, clock.latencyMs, clock.tokensPerSec),
        )
        val node = MessageNode(sender = "AI", text = "hi")
        assertTrue(node.applyRuntimeClock(6_400L, 43_500L, 968))
        assertEquals(6_400L, node.loadDurationMs)
        assertEquals(22.3f, node.tokensPerSec, 0.01f)
    }

    @Test
    fun runtimeClockOmitsLoadWhenWeightsWereResident() {
        val clock = BubbleTurnTimer.runtimeClock(0L, 43_500L, 968)
        assertEquals(0L, clock!!.loadDurationMs)
        assertEquals(43_500L, clock.latencyMs)
        assertEquals(
            "Gen: 43.50s • ⚡ 22.3 t/s",
            BubbleTurnTimer.finishedLabel(clock.loadDurationMs, clock.latencyMs, clock.tokensPerSec),
        )
    }

    @Test
    fun runtimeClockIsNullWhenTheRuntimePublishedNoWindow() {
        assertNull(BubbleTurnTimer.runtimeClock(0L, 0L, 10))
        val node = MessageNode(sender = "AI", text = "hi")
        assertFalse(node.applyRuntimeClock(0L, 0L, 10))
        assertEquals(0L, node.latencyMs)
    }

    @Test
    fun finishIsNullUntilTheLiveLineShows() {
        assertNull(BubbleTurnTimer.finish(BubbleTurnTimer.beginLoad(1_000L), 1_500L, 0))
        val node = MessageNode(sender = "AI", text = "")
        node.beginBubbleLoad(1_000L)
        assertFalse(node.freezeBubbleClock(1_500L, 0))
        assertEquals(0L, node.latencyMs)
    }
}
