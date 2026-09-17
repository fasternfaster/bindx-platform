package io.aihub.sample.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingSentenceBufferTest {

    @Test
    fun emitsOnPeriodAndKeepsRemainder() {
        val b = StreamingSentenceBuffer()
        assertTrue(b.append("Hello").isEmpty())
        val first = b.append(" world. How")
        assertEquals(listOf("Hello world."), first)
        assertEquals("How", b.pending())
        assertEquals("How are you?", b.append(" are you?").let { b.flush() })
    }

    @Test
    fun doesNotSplitDecimals() {
        val b = StreamingSentenceBuffer()
        val emitted = b.append("Pi is 3.14 today.")
        assertTrue(emitted.isEmpty())
        assertEquals("Pi is 3.14 today.", b.flush())
    }

    @Test
    fun flushReturnsUnterminatedTail() {
        val b = StreamingSentenceBuffer()
        b.append("Almost done")
        assertEquals("Almost done", b.flush())
        assertEquals("", b.flush())
    }

    @Test
    fun multipleSentencesInOneDelta() {
        val b = StreamingSentenceBuffer()
        val emitted = b.append("One. Two. Three")
        assertEquals(listOf("One.", "Two."), emitted)
        assertEquals("Three", b.flush())
    }

    @Test
    fun resetDropsPending() {
        val b = StreamingSentenceBuffer()
        b.append("Hello")
        b.reset()
        assertEquals("", b.pending())
        assertEquals("Hi.", b.append("Hi. ").first())
    }
}
