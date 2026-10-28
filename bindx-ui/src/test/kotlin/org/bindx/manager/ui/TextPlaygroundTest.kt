package org.bindx.manager.ui

import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.components.playground.ChatRole
import org.bindx.manager.ui.components.playground.PlaygroundChatMessage
import org.bindx.manager.ui.components.playground.buildMultiTurnPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextPlaygroundTest {

    @Test
    fun testBuildMultiTurnPromptSingleTurn() {
        val messages = emptyList<PlaygroundChatMessage>()
        val prompt = "What is the capital of France?"
        val result = buildMultiTurnPrompt(messages, prompt)
        assertEquals("What is the capital of France?", result)
    }

    @Test
    fun testBuildMultiTurnPromptMultiTurn() {
        val messages = listOf(
            PlaygroundChatMessage(role = ChatRole.USER, text = "Hello AI!"),
            PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "Hello! How can I help you today?"),
            PlaygroundChatMessage(role = ChatRole.USER, text = "Tell me about quantum computing."),
            PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "Quantum computing uses qubits instead of classical bits."),
        )
        val nextPrompt = "Can it break RSA cryptography?"
        val result = buildMultiTurnPrompt(messages, nextPrompt)

        val expected = """
            User: Hello AI!
            Assistant: Hello! How can I help you today?
            User: Tell me about quantum computing.
            Assistant: Quantum computing uses qubits instead of classical bits.
            User: Can it break RSA cryptography?
        """.trimIndent()

        assertEquals(expected, result.trim())
    }

    @Test
    fun testPlaygroundTelemetryState() {
        val telemetry = PlaygroundTelemetry(
            ttftMs = 320L,
            tokPerSec = 42.5,
            totalTokens = 120,
            durationMs = 2820L,
            peakRssMb = 850L,
            isRunning = false,
        )
        assertEquals(320L, telemetry.ttftMs)
        assertEquals(42.5, telemetry.tokPerSec, 0.001)
        assertEquals(120, telemetry.totalTokens)
        assertEquals(2820L, telemetry.durationMs)
        assertEquals(850L, telemetry.peakRssMb)
    }

    @Test
    fun testChatMessageTelemetryAttachment() {
        val t = PlaygroundTelemetry(
            ttftMs = 150L,
            tokPerSec = 30.0,
            totalTokens = 60,
            durationMs = 2000L,
        )
        val msg = PlaygroundChatMessage(
            role = ChatRole.ASSISTANT,
            text = "Answer text",
            telemetry = t,
        )
        assertTrue(msg.role == ChatRole.ASSISTANT)
        assertEquals(150L, msg.telemetry?.ttftMs)
        assertEquals(30.0, msg.telemetry?.tokPerSec ?: 0.0, 0.001)
    }
}
