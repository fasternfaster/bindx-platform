package org.bindx.runtime.engine

import org.bindx.runtime.common.ThoughtChannelEncoder
import org.junit.Assert.assertEquals
import org.junit.Test

class EnginePromptTest {
    @Test
    fun joinPutsSystemBeforeThePromptForLlama() {
        assertEquals("hello", EnginePrompt.join("hello", null))
        assertEquals("hello", EnginePrompt.join("hello", "  "))
        assertEquals("System: Be brief.\n\nhello", EnginePrompt.join("hello", "Be brief."))
        assertEquals("System: updated\n\nhello", EnginePrompt.join("System: already\n\nhello", "updated"))
        assertEquals("System: already\n\nhello", EnginePrompt.join("System: already\n\nhello", "already"))
    }

    @Test
    fun joinFlattensBlankLinesInsideSystemSoNothingLeaksIntoUserTurn() {
        val joined = EnginePrompt.join("hello", "Be brief.\n\nSaved facts:\ncat: Miso")
        assertEquals("System: Be brief.\nSaved facts:\ncat: Miso\n\nhello", joined)
        assertEquals(
            listOf(
                SessionTurn(SessionRole.SYSTEM, "Be brief.\nSaved facts:\ncat: Miso"),
                SessionTurn(SessionRole.USER, "hello"),
            ),
            SessionCache.parseSpokePrompt(joined),
        )
    }

    @Test
    fun thoughtChannelWrapsOnlyRealThoughts() {
        val answerOnly = ThoughtChannelEncoder()
        assertEquals("The lamp is brass.", answerOnly.onChunk(null, "The lamp is brass."))
        assertEquals("", answerOnly.finish())

        val streamed = ThoughtChannelEncoder()
        assertEquals("<think>\nA brass", streamed.onChunk("A brass", null))
        assertEquals(" lamp.", streamed.onChunk(" lamp.", ""))
        assertEquals("\n</think>\nIt is a lamp.", streamed.onChunk(null, "It is a lamp."))
        assertEquals("", streamed.finish())

        val thoughtOnly = ThoughtChannelEncoder()
        assertEquals("<think>\nonly thinking", thoughtOnly.onChunk("only thinking", null))
        assertEquals("\n</think>\n", thoughtOnly.finish())
    }
}
