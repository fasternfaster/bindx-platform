package org.bindx.runtime.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shapes from the phone on 2026-10-27 (Gemma 4 E2B, transcription with thinking off) and the encoders. */
class NonThinkingStreamTest {
    private fun stream(pieces: List<String>): Pair<String, NonThinkingStream> {
        val out = StringBuilder()
        val s = NonThinkingStream {
            out.append(it)
            true
        }
        pieces.forEach { assertTrue(s.push(it)) }
        s.finish()
        return out.toString() to s
    }

    @Test
    fun liteRtCleanTranscriptPassesUnchanged() {
        // LiteRT 19:27: "LiteRT stream pieces=9 chars=37 ... preview=Can you understand what I am saying? "
        val (out, s) = stream(listOf("Can", " you", " understand", " what", " I", " am", " saying", "?", " "))
        assertEquals("Can you understand what I am saying? ", out)
        assertEquals(0, s.thoughtChars)
    }

    @Test
    fun leakedClosingMarkerIsDroppedWithItsNewline() {
        // llama.cpp 19:25: a foreign "<think>\n</think>\n" prefill; Gemma echoed the close into the reply.
        val (out, s) = stream(listOf("</", "think", ">", "\n", "Can you understand", " what I am saying?"))
        assertEquals("Can you understand what I am saying?", out)
        assertEquals(0, s.thoughtChars)
    }

    @Test
    fun emptyThoughtBlockFromEncoderIsDropped() {
        val (out, _) = stream(listOf("<think>\n", "\n</think>\n", "Hello there."))
        assertEquals("Hello there.", out)
    }

    @Test
    fun thoughtTextIsDroppedAndCounted() {
        val (out, s) = stream(listOf("<thi", "nk>\nThe user ", "says hi.", "\n</thi", "nk>\nHi!"))
        assertEquals("Hi!", out)
        assertEquals("\nThe user says hi.\n".length, s.thoughtChars)
        assertEquals(3, s.answerChars)
    }

    @Test
    fun onlyThoughtFailsFast() {
        val s = NonThinkingStream { true }
        s.push("<think>\nI should transcribe")
        s.push(" the audio.\n</think>\n")
        val e = assertThrows(IllegalStateException::class.java) { s.finish() }
        assertTrue(e.message!!.contains("only produced thought"))
    }

    @Test
    fun unclosedThoughtWithoutAnswerFailsFast() {
        val s = NonThinkingStream { true }
        s.push("<think>\nStill thinking")
        assertThrows(IllegalStateException::class.java) { s.finish() }
    }

    @Test
    fun answerWithLessThanSignIsHeldThenFlushed() {
        val out = StringBuilder()
        val s = NonThinkingStream {
            out.append(it)
            true
        }
        s.push("a <")
        assertEquals("a ", out.toString())
        s.push(" b")
        s.finish()
        assertEquals("a < b", out.toString())
    }

    @Test
    fun cancelFromClientIsReturned() {
        val s = NonThinkingStream { false }
        assertFalse(s.push("Hello"))
    }

    @Test
    fun answerOfWholeReply() {
        assertEquals("Transcript.", NonThinkingStream.answerOf("<thinking></thinking>Transcript."))
        assertEquals("Hi", NonThinkingStream.answerOf("Hi</think>\n"))
    }
}
