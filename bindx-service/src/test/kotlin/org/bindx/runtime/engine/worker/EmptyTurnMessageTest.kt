package org.bindx.runtime.engine.worker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phone log 2026-10-27 12:10:54 ET: a follow-up on the reused context ended at the first token, so the turn
 * carried no tokens and failed with code 500. The message must say so plainly and must not read like a
 * transient fault.
 */
class EmptyTurnMessageTest {
    @Test
    fun warmFollowUpNamesTheReusedContextAndTheFirstToken() {
        val message = EmptyTurnMessage.of(imageCount = 0, imageNoun = "", liteRt = false, warm = true)
        assertTrue(message, message.contains("follow-up"))
        assertTrue(message, message.contains("first token"))
        assertFalse(message, message.contains("Retry", ignoreCase = true))
    }

    @Test
    fun coldTextTurnKeepsTheEngineMessage() {
        assertTrue(EmptyTurnMessage.of(0, "", liteRt = false, warm = false).contains("failed to produce tokens"))
    }

    @Test
    fun imageTurnNamesTheEncoder() {
        assertTrue(EmptyTurnMessage.of(2, "2 attached images", liteRt = true, warm = false).contains("LiteRT vision encoder"))
        assertTrue(EmptyTurnMessage.of(1, "attached image", liteRt = false, warm = true).contains("vision projector"))
    }
}
