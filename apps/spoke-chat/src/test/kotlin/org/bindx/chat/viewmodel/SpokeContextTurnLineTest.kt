package org.bindx.chat.viewmodel

import org.junit.Assert.assertTrue
import org.junit.Test

class SpokeContextTurnLineTest {
    private fun line(
        statsContext: Int,
        lastBeat: Int,
        published: Boolean,
    ) = InferenceCoordinator.spokeContextTurnLine(
        nodeId = "n2",
        parentId = "n1",
        modality = "VISION",
        statsPresent = true,
        statsContextTokens = statsContext,
        sawBeat = lastBeat >= 0,
        lastBeat = lastBeat,
        enginePublished = published,
        nodeContextTokens = statsContext,
        contextWindow = 16384,
        model = "Gemma 4 E2B",
        route = "Gemma 4 E2B (GPU (OpenCL))",
        hubRoute = "Gemma 4 E2B (GPU (OpenCL))",
    )

    @Test
    fun sourceNamesWhereTheGaugeNumberCameFrom() {
        assertTrue(line(940, 940, true).contains("source=engine_complete"))
        assertTrue(line(0, 700, true).contains("source=engine_beat"))
        assertTrue(line(0, -1, false).contains("source=none"))
    }

    @Test
    fun lineCarriesNodeAndWindow() {
        val text = line(940, 940, true)
        assertTrue(text, text.contains("node=n2 parent=n1"))
        assertTrue(text, text.contains("nCtx=16384"))
        assertTrue(text, text.contains("hubRoute='Gemma 4 E2B (GPU (OpenCL))'"))
    }
}