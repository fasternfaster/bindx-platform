package org.bindx.chat.ui

import org.bindx.chat.data.MessageNode
import org.bindx.chat.tools.ToolRound
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuroraVisibilityTest {
    @Test
    fun idleIsBlack() {
        assertFalse(AuroraVisibility.show(isPreparing = false))
        assertFalse(isTurnPreparing(isGenerating = false, activeNode = null))
    }

    @Test
    fun preparingTurnShowsAuroraUntilGenerationStarts() {
        assertTrue(AuroraVisibility.show(isPreparing = true))

        // Before active AI node is attached, still preparing.
        assertTrue(isTurnPreparing(isGenerating = true, activeNode = null))

        // Loading / warming up / reading (prefill): no generation started yet.
        val preparingNode = MessageNode(
            id = "ai1",
            sender = "AI",
            text = "",
            isGenerating = true,
            bubbleWaitStartedAtMs = 100L,
            bubbleReadStartedAtMs = 200L,
        )
        assertTrue(isTurnPreparing(isGenerating = true, activeNode = preparingNode))

        // Generation started (token/clock): stops Aurora.
        assertFalse(
            isTurnPreparing(
                isGenerating = true,
                activeNode = preparingNode.copy(bubbleGenerateStartedAtMs = 300L),
            ),
        )

        // Thinking started: stops Aurora.
        assertFalse(
            isTurnPreparing(
                isGenerating = true,
                activeNode = preparingNode.copy(thinkingText = "Let me check"),
            ),
        )

        // Image diffusion step progress text started: stops Aurora.
        assertFalse(
            isTurnPreparing(
                isGenerating = true,
                activeNode = preparingNode.copy(text = "*Step 1/4*"),
            ),
        )

        // Multi-round tool call after bubbleGenerateStartedAtMs was paused: stays off.
        assertFalse(
            isTurnPreparing(
                isGenerating = true,
                activeNode = preparingNode.copy(
                    bubbleGenerateStartedAtMs = 0L,
                    toolRounds = listOf(
                        ToolRound(
                            id = "r1",
                            name = "search",
                            arguments = "{}",
                            result = "ok",
                            error = false,
                            preface = "",
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun shaderSourceIsComplete() {
        assertTrue(AURORA_SHADER_SRC.contains("float snoise(vec2 v)"))
        assertTrue(AURORA_SHADER_SRC.contains("return 130.0 * dot(m, g);"))
        assertTrue(AURORA_SHADER_SRC.contains("half4 main(float2 fragCoord)"))
        assertTrue(AURORA_SHADER_SRC.contains("uniform float3 uColor3;"))
    }
}
