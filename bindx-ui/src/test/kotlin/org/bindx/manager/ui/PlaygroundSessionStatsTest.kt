package org.bindx.manager.ui

import org.bindx.manager.ui.components.playground.ChatRole
import org.bindx.manager.ui.components.playground.ChipColors
import org.bindx.manager.ui.components.playground.PlaygroundChatMessage
import org.bindx.manager.ui.components.playground.PlaygroundMetricChip
import org.bindx.manager.ui.components.playground.PlaygroundSessionStats
import org.bindx.manager.ui.components.playground.finishedTurnMetrics
import org.bindx.manager.ui.components.playground.showsBubbleFooter
import org.bindx.runtime.common.stats.TurnMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaygroundSessionStatsTest {
    private val loaded = TurnMetrics(loadMs = 4_000L, promptTokens = 20, readMs = 400L, ttftMs = 500L, genTokens = 30, genMs = 1_000L)
    private val warm = TurnMetrics(promptTokens = 40, readMs = 200L, ttftMs = 300L, genTokens = 10, genMs = 1_000L)

    @Test
    fun `no finished turn has no session stats`() {
        assertNull(PlaygroundSessionStats.of(emptyList()))
    }

    @Test
    fun `load averages only over the turns that loaded and rates are token weighted`() {
        val s = PlaygroundSessionStats.of(listOf(loaded, warm))!!
        assertEquals(2, s.turnCount)
        assertEquals(1, s.loadCount)
        assertEquals(4_000L, s.avgLoadMs)
        assertEquals(300L, s.avgReadMs)
        assertEquals(100f, s.readTokensPerSec, 0.001f)
        assertEquals(400L, s.avgTtftMs)
        assertEquals(20f, s.genTokensPerSec, 0.001f)
        assertEquals(60, s.totalPromptTokens)
        assertEquals(40, s.totalGenTokens)
    }

    @Test
    fun `session chips read as one compact row`() {
        val chips = PlaygroundSessionStats.of(listOf(loaded, warm))!!.chips()
        assertEquals(
            listOf(
                PlaygroundMetricChip("Turns", "2", ChipColors.NEUTRAL),
                PlaygroundMetricChip("Avg load", "4.00s (1\u00D7)", ChipColors.LOAD),
                PlaygroundMetricChip("Avg read", "0.30s", ChipColors.READ),
                PlaygroundMetricChip("Read rate", "100.0 t/s", ChipColors.READ),
                PlaygroundMetricChip("Avg TTFT", "0.40s", ChipColors.TTFT),
                PlaygroundMetricChip("Gen rate", "20.0 t/s", ChipColors.GEN),
                PlaygroundMetricChip("Tokens", "60 in \u2022 40 out", ChipColors.TOKENS),
            ),
            chips,
        )
    }

    @Test
    fun `warm session leaves the load chip out`() {
        val labels = PlaygroundSessionStats.of(listOf(warm))!!.chips().map { it.label }
        assertFalse("Avg load" in labels)
    }

    @Test
    fun `bubble line is the Spoke Chat footer`() {
        val m = TurnMetrics(loadMs = 4_000L, ttftMs = 500L, totalMs = 900L, genTokens = 12, finishReason = "STOP")
        assertEquals("Load: 4.00s \u2022 Gen: 0.40s \u2022 \u26A1 30.0 t/s", PlaygroundSessionStats.bubbleLine(m))
        assertTrue(PlaygroundSessionStats.bubbleLine(m.copy(finishReason = "LENGTH"))!!.endsWith("Hit max tokens"))
        assertNull(PlaygroundSessionStats.bubbleLine(TurnMetrics(promptTokens = 20, readMs = 400L)))
    }

    @Test
    fun `turn chips leave out what the bubbles show`() {
        val m = TurnMetrics(
            backend = "Qualcomm Adreno GPU (OpenCL)", loadMs = 4_000L, promptTokens = 20, readMs = 400L, enginePrefillMs = 400L,
            imageCount = 1, imageTokens = 256, imageEncodeMs = 1_200L, ttftMs = 500L, genTokens = 12, genMs = 400L,
            totalMs = 900L, contextTokens = 300, contextCapacity = 4096, finishReason = "STOP", peakRssMb = 900L,
        )
        assertEquals(
            listOf(
                PlaygroundMetricChip("TTFT", "0.50s", ChipColors.TTFT),
                PlaygroundMetricChip("Out", "12 tok", ChipColors.TOKENS),
                PlaygroundMetricChip("Images", "1 \u2022 256 tok \u2022 enc 1.20s", ChipColors.IMAGES),
                PlaygroundMetricChip("Backend", "GPU", ChipColors.BACKEND),
                PlaygroundMetricChip("Finish", "stop", ChipColors.FINISH),
                PlaygroundMetricChip("Peak RSS", "900 MB", ChipColors.MEMORY),
            ),
            PlaygroundSessionStats.turnChips(m),
        )
        val labels = PlaygroundSessionStats.turnChips(m.copy(readMs = 600L, imageEncodeMs = 0L)).associate { it.label to it.value }
        assertEquals("0.40s", labels["Prefill"])
        assertFalse("Engine prefill" in labels)
        assertEquals("1 \u2022 256 tok \u2022 enc in read", labels["Images"])
    }

    @Test
    fun `backend chip shows only the processor kind`() {
        assertEquals("GPU", PlaygroundSessionStats.backendKind("Qualcomm Adreno GPU (OpenCL)"))
        assertEquals("GPU", PlaygroundSessionStats.backendKind("Qualcomm Adreno GPU"))
        assertEquals("GPU", PlaygroundSessionStats.backendKind("GPUOpenCL (Adreno (TM) 830)"))
        assertEquals("NPU", PlaygroundSessionStats.backendKind("Qualcomm Hexagon NPU"))
        assertEquals("NPU", PlaygroundSessionStats.backendKind("QNN HTP NPU"))
        assertEquals("CPU", PlaygroundSessionStats.backendKind("CPU"))
        assertEquals("CPU", PlaygroundSessionStats.backendKind("cpu"))
        assertEquals("Unknown thing", PlaygroundSessionStats.backendKind("Unknown thing"))
    }

    @Test
    fun `copied json keeps the full backend string`() {
        val m = TurnMetrics(backend = "Qualcomm Adreno GPU (OpenCL)", genTokens = 1)
        assertTrue(TurnMetrics.listToJson(listOf(m)).contains("Qualcomm Adreno GPU (OpenCL)"))
        assertEquals("GPU", PlaygroundSessionStats.turnChips(m).first { it.label == "Backend" }.value)
    }

    @Test
    fun `session turns are the finished replies only`() {
        val messages = listOf(
            PlaygroundChatMessage(role = ChatRole.USER, text = "hi"),
            PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "a", metrics = loaded),
            PlaygroundChatMessage(role = ChatRole.USER, text = "again"),
            PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "", isStreaming = true, metrics = warm),
        )
        assertEquals(listOf(loaded), finishedTurnMetrics(messages))
    }

    @Test
    fun `bubble footer shows only for a finished turn without timing`() {
        val timed = TurnMetrics(ttftMs = 500L, totalMs = 900L, genTokens = 12)
        assertFalse(PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "a", metrics = timed).showsBubbleFooter())
        assertFalse(PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "", isStreaming = true).showsBubbleFooter())
        assertTrue(PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "a").showsBubbleFooter())
        assertTrue(PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "a", metrics = TurnMetrics(promptTokens = 20, readMs = 400L)).showsBubbleFooter())
    }
}
