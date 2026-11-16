package org.bindx.runtime.engine.worker

import org.bindx.core.InferenceRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuredTurnTest {
    @Test
    fun aPlainPromptIsNotStructured() {
        val turn = structuredTurn(InferenceRequest(requestId = "r", prompt = "hi"), "hi", null)
        assertFalse(turn.unsupported)
        assertNull(turn.messagesJson)
        assertNull(turn.toolsJson)
    }

    @Test
    fun aSentinelWithoutALlamaCannotFallBackToText() {
        val request = InferenceRequest(
            requestId = "r",
            prompt = "[]",
            chatMessagesJson = InferenceRequest.CHAT_MESSAGES_IN_PROMPT,
            toolsJson = "[]",
        )
        val turn = structuredTurn(request, "[]", null)
        assertTrue(turn.unsupported)
        assertNull(turn.messagesJson)
    }

    @Test
    fun aSmallMessageArrayWithoutLlamaDropsTheSchemas() {
        val request = InferenceRequest(
            requestId = "r",
            prompt = "User: hi",
            chatMessagesJson = "[]",
            toolsJson = "[]",
        )
        val turn = structuredTurn(request, "User: hi", null)
        assertFalse(turn.unsupported)
        assertNull(turn.messagesJson)
        assertEquals("\u0001", InferenceRequest.CHAT_MESSAGES_IN_PROMPT)
    }
}
