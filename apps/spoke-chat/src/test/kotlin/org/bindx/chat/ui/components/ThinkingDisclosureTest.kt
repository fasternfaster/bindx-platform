package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThinkingDisclosureTest {
    @Test
    fun staysOpenWhileThinking() {
        val start = initialThinkingDisclosure(isGenerating = true, answer = "")
        assertTrue(start.expanded)
        assertFalse(start.collapsedAfterAnswer)
        assertTrue(start.onFrame(isGenerating = true, answer = "").expanded)
    }

    @Test
    fun collapsesWhenTheAnswerStarts() {
        val thinking = initialThinkingDisclosure(isGenerating = true, answer = "")
        val answered = thinking.onFrame(isGenerating = true, answer = "Hello")
        assertFalse(answered.expanded)
        assertTrue(answered.collapsedAfterAnswer)
        val more = answered.onFrame(isGenerating = true, answer = "Hello there")
        assertFalse(more.expanded)
    }

    @Test
    fun tapAfterCollapseStaysOpenAsTokensContinue() {
        val collapsed = initialThinkingDisclosure(isGenerating = true, answer = "")
            .onFrame(isGenerating = true, answer = "Hi")
        val opened = collapsed.toggle()
        assertTrue(opened.expanded)
        assertTrue(opened.onFrame(isGenerating = true, answer = "Hi there").expanded)
    }

    @Test
    fun finishedMessageStartsCollapsedAndATapOpensIt() {
        val done = initialThinkingDisclosure(isGenerating = false, answer = "Answer")
        assertFalse(done.expanded)
        assertTrue(done.collapsedAfterAnswer)
        assertTrue(done.toggle().expanded)
        assertFalse(done.onFrame(isGenerating = false, answer = "Answer").expanded)
    }

    @Test
    fun aStopMarkAloneDoesNotCountAsAnAnswer() {
        assertFalse(answerHidesThinking(""))
        assertFalse(answerHidesThinking("(Generation stopped)"))
        assertTrue(answerHidesThinking("Hello there\n\n(Generation stopped)"))
        val open = initialThinkingDisclosure(isGenerating = false, answer = "")
        assertTrue(open.expanded)
        assertTrue(open.onFrame(isGenerating = false, answer = "").expanded)
    }

    @Test
    fun aClosedBlockReopensWhileThinkingIsStillRunning() {
        val shut = initialThinkingDisclosure(isGenerating = true, answer = "").toggle()
        assertFalse(shut.expanded)
        assertTrue(shut.onFrame(isGenerating = true, answer = "").expanded)
    }

    @Test
    fun hidesALeadingThinkingProcessLine() {
        assertEquals(
            "1. Analyze user request.",
            hideRepeatedDisclosureHeading("Thinking Process:\n\n1. Analyze user request.", "Thinking Process"),
        )
        assertEquals(
            "Let's understand the problem first.",
            hideRepeatedDisclosureHeading("**Thinking Process:**\n\nLet's understand the problem first.", "Thinking Process"),
        )
        assertEquals(
            "Step by step solution.",
            hideRepeatedDisclosureHeading("## Thinking Process\n\nStep by step solution.", "Thinking Process"),
        )
        assertEquals(
            "The user is asking about gravity.",
            hideRepeatedDisclosureHeading("Thinking Process: The user is asking about gravity.", "Thinking Process"),
        )
        val plain = "Direct reasoning without redundant header."
        assertEquals(plain, hideRepeatedDisclosureHeading(plain, "Thinking Process"))
    }

    @Test
    fun hidesTheAnchorTitleWhenTheHeaderAlreadySaysIt() {
        val body = """
            🧠 **Context Memory Anchor (Key Decisions & Prior Inquiries)**

            • **Inquiry**: Where is Paris?
        """.trimIndent()
        assertEquals(
            "• **Inquiry**: Where is Paris?",
            hideRepeatedDisclosureHeading(body, "Context Memory Anchor"),
        )
        val sentence = "Context Memory Anchor is not a heading here."
        assertEquals(sentence, hideRepeatedDisclosureHeading(sentence, "Context Memory Anchor"))
    }
}
