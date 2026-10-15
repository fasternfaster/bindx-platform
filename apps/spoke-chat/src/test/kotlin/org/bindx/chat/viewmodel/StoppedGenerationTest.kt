package org.bindx.chat.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test

class StoppedGenerationTest {
    @Test
    fun blankAnswerIsTheStopMark() {
        assertEquals(GENERATION_STOPPED_MARK, textAfterUserStop(""))
        assertEquals(GENERATION_STOPPED_MARK, textAfterUserStop("   "))
    }

    @Test
    fun partialAnswerIsKeptAndTheMarkIsAppended() {
        assertEquals("Hello there\n\n$GENERATION_STOPPED_MARK", textAfterUserStop("Hello there"))
    }

    @Test
    fun stopMarkIsNotStacked() {
        val once = textAfterUserStop("Hello there")
        assertEquals(once, textAfterUserStop(once))
        assertEquals(GENERATION_STOPPED_MARK, textAfterUserStop(GENERATION_STOPPED_MARK))
    }
}
