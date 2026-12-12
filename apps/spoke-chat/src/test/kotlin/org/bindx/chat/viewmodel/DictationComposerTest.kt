package org.bindx.chat.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DictationComposerTest {
    @Test
    fun emptyComposerTakesTheTranscript() {
        assertEquals(DictationComposer.Inserted("hello there", 11), DictationComposer.insert("", 0, 0, " hello there "))
    }

    @Test
    fun caretAtStartAddsASpaceBeforeTheTypedText() {
        assertEquals(DictationComposer.Inserted("hello world", 6), DictationComposer.insert("world", 0, 0, "hello"))
    }

    @Test
    fun caretInTheMiddleAddsSpacesOnBothSides() {
        val r = DictationComposer.insert("sayworld", 3, 3, "hello")
        assertEquals(DictationComposer.Inserted("say hello world", 10), r)
    }

    @Test
    fun caretInTheMiddleNextToSpacesAddsNone() {
        val r = DictationComposer.insert("say  world", 4, 4, "hello")
        assertEquals(DictationComposer.Inserted("say hello world", 9), r)
    }

    @Test
    fun caretAtEndAddsASpaceAfterTheTypedWord() {
        assertEquals(DictationComposer.Inserted("note: buy milk", 14), DictationComposer.insert("note:", 5, 5, "buy milk"))
    }

    @Test
    fun caretAtEndAfterASpaceAddsNone() {
        assertEquals(DictationComposer.Inserted("note: buy milk", 14), DictationComposer.insert("note: ", 6, 6, "buy milk"))
    }

    @Test
    fun selectionIsReplacedAndTheRestIsKept() {
        // "the red car" with "red" selected (4..7), dictated "blue".
        assertEquals(DictationComposer.Inserted("the blue car", 8), DictationComposer.insert("the red car", 4, 7, "blue"))
    }

    @Test
    fun reversedSelectionIsTheSameSelection() {
        assertEquals(DictationComposer.insert("the red car", 4, 7, "blue"), DictationComposer.insert("the red car", 7, 4, "blue"))
    }

    @Test
    fun selectionTouchingWordsGetsSpaces() {
        // "abcXYZdef" with "XYZ" selected (3..6).
        assertEquals(DictationComposer.Inserted("abc new def", 8), DictationComposer.insert("abcXYZdef", 3, 6, "new"))
    }

    @Test
    fun noSpaceBeforePunctuation() {
        assertEquals(DictationComposer.Inserted("I said hello.", 12), DictationComposer.insert("I said.", 6, 6, "hello"))
    }

    @Test
    fun blankTranscriptLeavesTheComposerAlone() {
        assertNull(DictationComposer.insert("typed", 2, 2, "  "))
    }

    @Test
    fun outOfRangeCaretIsClamped() {
        assertEquals(DictationComposer.Inserted("typed words", 11), DictationComposer.insert("typed", 99, 99, "words"))
    }

    @Test
    fun anchorAllowsStreamingPartialUpdatesAndFinalReplacement() {
        // User typed 'Hello world' and caret is between 'Hello' and 'world' (index 5)
        val anchor = DictationComposer.createAnchor("Hello world", 5, 5)

        // First streaming partial
        val partial1 = anchor.apply("brave")
        assertEquals(DictationComposer.Inserted("Hello brave world", 11), partial1)

        // Second streaming partial replaces previous partial cleanly
        val partial2 = anchor.apply("brave new")
        assertEquals(DictationComposer.Inserted("Hello brave new world", 15), partial2)

        // Final transcript cleanly finalizes at anchor
        val finalResult = anchor.apply("wonderful")
        assertEquals(DictationComposer.Inserted("Hello wonderful world", 15), finalResult)
    }

    @Test
    fun anchorReplacesSelectionDuringStreaming() {
        // 'the red car' with 'red' selected (4..7)
        val anchor = DictationComposer.createAnchor("the red car", 4, 7)
        val partial = anchor.apply("fast")
        assertEquals(DictationComposer.Inserted("the fast car", 8), partial)
    }

    @Test
    fun typingAfterTheLiveTranscriptDoesNotInsertItAgain() {
        val started = DictationComposer.createAnchor("", 0, 0)
        val partial = started.apply("I went to the store")
        val live = started.advanced("I went to the store", partial!!)
        val typed = live.afterUserEdit("I went to the store?", 18, 18)
        assertEquals(DictationComposer.Inserted("I went to the store?", 19), typed.apply("I went to the store"))
    }

    @Test
    fun aLaterPartialKeepsACharacterTypedAfterTheTranscript() {
        val started = DictationComposer.createAnchor("", 0, 0)
        val partial = started.apply("I went to the store")
        val live = started.advanced("I went to the store", partial!!)
        val typed = live.afterUserEdit("I went to the store?", 18, 18)
        val longer = typed.apply("I went to the store today")
        assertEquals(DictationComposer.Inserted("I went to the store today?", 25), longer)
    }

    @Test
    fun editingInsideTheTranscriptDoesNotAppendTheSameSentence() {
        val started = DictationComposer.createAnchor("", 0, 0)
        val partial = started.apply("I went to the store")
        val live = started.advanced("I went to the store", partial!!)
        val edited = live.afterUserEdit("I went to the shop", 18, 18)
        assertEquals(DictationComposer.Inserted("I went to the shop", 18), edited.apply("I went to the store"))
    }
}
