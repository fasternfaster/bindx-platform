package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThinkingDisclosureTest {
    @Test
    fun expandByDefaultStartsOpenAndStaysOpen() {
        val open = initialThinkingDisclosure(expandByDefault = true)
        assertTrue(open.expanded)
        assertTrue(open.toggle().let { it.expanded.not() })
    }

    @Test
    fun collapseByDefaultStartsClosed() {
        val shut = initialThinkingDisclosure(expandByDefault = false)
        assertFalse(shut.expanded)
        assertTrue(shut.toggle().expanded)
    }

    @Test
    fun aStopMarkAloneDoesNotCountAsAnAnswer() {
        assertFalse(answerHidesThinking(""))
        assertFalse(answerHidesThinking("(Generation stopped)"))
        assertTrue(answerHidesThinking("Hello there\n\n(Generation stopped)"))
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

    @Test
    fun liveThinkingLinesPreservesAllLinesWithoutTruncation() {
        assertEquals(emptyList<String>(), liveThinkingLines("   \n  "))

        val longText = buildString {
            repeat(100) { idx ->
                append("Reasoning line ").append(idx).append('\n')
            }
            append("Final line")
        }
        val lines = liveThinkingLines(longText)
        assertEquals(101, lines.size)
        assertEquals("Reasoning line 0", lines.first())
        assertEquals("Final line", lines.last())
    }
}
