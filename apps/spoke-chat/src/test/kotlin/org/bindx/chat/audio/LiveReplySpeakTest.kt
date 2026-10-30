package org.bindx.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveReplySpeakTest {
    @Test
    fun tapSpeaksFinishedSentencesAndKeepsTheOpenOne() {
        val follow = LiveReplySpeak()
        val ready = follow.arm("ai", "Hello there. More is")
        assertEquals(listOf("Hello there."), ready)
        assertEquals("More is", followPending(follow))
    }

    @Test
    fun laterTokensContinueTheOpenSentence() {
        val follow = LiveReplySpeak()
        follow.arm("ai", "Hello")
        val ready = follow.onDelta("ai", " there. Next")
        assertEquals(listOf("Hello there."), ready)
        val closed = follow.finish("ai")
        assertEquals("Next", closed?.tail)
        assertNull(follow.finish("ai"))
    }

    @Test
    fun deltasForAnotherReplyAreIgnored() {
        val follow = LiveReplySpeak()
        follow.arm("ai", "Hello")
        assertNull(follow.onDelta("other", " there."))
        assertEquals("Hello", follow.finish("ai")?.tail)
    }

    @Test
    fun turnEndSpeaksTheUnfinishedTail() {
        val follow = LiveReplySpeak()
        assertEquals(emptyList<String>(), follow.arm("ai", "Still writing"))
        assertEquals("Still writing", follow.finish("ai")?.tail)
    }

    private fun followPending(follow: LiveReplySpeak): String {
        val closed = follow.finish("ai")
        follow.arm("ai", "")
        return closed?.tail.orEmpty()
    }
}
