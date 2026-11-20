package org.bindx.runtime.common

import org.bindx.core.InferenceRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextGrowthPlanTest {
    @Test
    fun disabledReturnsCeilingWithoutGrowing() {
        val decision = ContextGrowthPlan.resolve(
            ceiling = 8192,
            maxAnswerTokens = 1024,
            promptTokens = 200,
            currentLoadedWindow = 2048,
            growEnabled = false,
        )
        assertEquals(ContextGrowthDecision(targetWindow = 8192, grew = false), decision)
    }

    @Test
    fun initialLoadPicksSmallest512MultipleFittingPromptAndMaxAnswer() {
        val preload = ContextGrowthPlan.resolve(
            ceiling = 8192,
            maxAnswerTokens = 512,
            promptTokens = 0,
            currentLoadedWindow = 0,
            growEnabled = true,
        )
        assertEquals(ContextGrowthDecision(targetWindow = 512, grew = false), preload)

        val smallTurn = ContextGrowthPlan.resolve(
            ceiling = 8192,
            maxAnswerTokens = 1024,
            promptTokens = 120,
            currentLoadedWindow = 0,
            growEnabled = true,
        )
        assertEquals(ContextGrowthDecision(targetWindow = 1536, grew = false), smallTurn)

        val capsAtCeiling = ContextGrowthPlan.resolve(
            ceiling = 2048,
            maxAnswerTokens = 1024,
            promptTokens = 2000,
            currentLoadedWindow = 0,
            growEnabled = true,
        )
        assertEquals(ContextGrowthDecision(targetWindow = 2048, grew = false), capsAtCeiling)
    }

    @Test
    fun warmTurnWithinLoadedWindowPreservesKvWithoutGrowing() {
        val exactEdge = ContextGrowthPlan.resolve(
            ceiling = 8192,
            maxAnswerTokens = 1024,
            promptTokens = 1024,
            currentLoadedWindow = 2048,
            growEnabled = true,
        )
        assertEquals(2048, exactEdge.targetWindow)
        assertFalse(exactEdge.grew)
    }

    @Test
    fun overflowStepsByMaxAnswerPlus512AndCapsAtCeiling() {
        val singleStep = ContextGrowthPlan.resolve(
            ceiling = 8192,
            maxAnswerTokens = 1024,
            promptTokens = 1500, // needs 2524 > 2048; step = 1024 + 512 = 1536 -> 3584
            currentLoadedWindow = 2048,
            growEnabled = true,
        )
        assertEquals(3584, singleStep.targetWindow)
        assertTrue(singleStep.grew)

        val multiStep = ContextGrowthPlan.resolve(
            ceiling = 16384,
            maxAnswerTokens = 1024,
            promptTokens = 4500, // needs 5524; 2048 -> 3584 -> 5120 -> 6656
            currentLoadedWindow = 2048,
            growEnabled = true,
        )
        assertEquals(6656, multiStep.targetWindow)
        assertTrue(multiStep.grew)

        val cappedStep = ContextGrowthPlan.resolve(
            ceiling = 4096,
            maxAnswerTokens = 1024,
            promptTokens = 5000,
            currentLoadedWindow = 2048,
            growEnabled = true,
        )
        assertEquals(4096, cappedStep.targetWindow)
        assertTrue(cappedStep.grew)
    }

    @Test
    fun loweredCeilingOrAlreadyAtCeilingNeverExceedsCeilingOrMarksGrew() {
        val loweredCeiling = ContextGrowthPlan.resolve(
            ceiling = 4096,
            maxAnswerTokens = 1024,
            promptTokens = 500,
            currentLoadedWindow = 8192,
            growEnabled = true,
        )
        assertEquals(4096, loweredCeiling.targetWindow)
        assertFalse(loweredCeiling.grew)

        val alreadyAtCeiling = ContextGrowthPlan.resolve(
            ceiling = 4096,
            maxAnswerTokens = 1024,
            promptTokens = 6000,
            currentLoadedWindow = 4096,
            growEnabled = true,
        )
        assertEquals(4096, alreadyAtCeiling.targetWindow)
        assertFalse(alreadyAtCeiling.grew)
    }

    @Test
    fun estimatePromptTokensHandlesEmptyMarkerAndMultimodalInputs() {
        assertEquals(0, ContextGrowthPlan.estimatePromptTokens())
        val pipedOnly = ContextGrowthPlan.estimatePromptTokens(
            prompt = InferenceRequest.CHAT_MESSAGES_IN_PROMPT,
            chatMessagesJson = "[]",
        )
        assertEquals(1, pipedOnly)

        val multimodal = ContextGrowthPlan.estimatePromptTokens(
            systemPrompt = "You are concise.",
            prompt = "Describe this clip.",
            toolsJson = "[{\"name\":\"clock\"}]",
            frameCount = 2,
            audioDurationMs = 2500L, // 3 seconds -> 75 tokens
        )
        assertTrue(multimodal >= 1024 + 75 + 10)
    }
}
