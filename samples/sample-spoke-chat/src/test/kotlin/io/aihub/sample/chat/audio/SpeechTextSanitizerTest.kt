package io.aihub.sample.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextSanitizerTest {

    @Test
    fun stripsMarkdownButKeepsProse() {
        val raw = "## Hello\nThis is **bold** and a [link](https://x)."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertTrue(clean.contains("Hello"))
        assertTrue(clean.contains("bold"))
        assertTrue(clean.contains("link"))
        assertFalse(clean.contains("**"))
        assertFalse(clean.contains("https://"))
        assertFalse(clean.contains("#"))
    }

    @Test
    fun splitKeepsSentencePunctuation() {
        val parts = SpeechTextSanitizer.splitSentences("One. Two? Three!")
        assertEquals(listOf("One.", "Two?", "Three!"), parts)
    }

    @Test
    fun sanitizeDoesNotEmptyNormalProse() {
        val clean = SpeechTextSanitizer.sanitizeForSpeech("The cat sat on the mat.")
        assertFalse(clean.isEmpty())
        assertEquals("The cat sat on the mat.", clean)
    }

    @Test
    fun stripsAssistantPrefixAndLeadingQuestionMark() {
        val clean = SpeechTextSanitizer.sanitizeForSpeech("? Assistant: The Volga is the largest river in Europe.")
        assertEquals("The Volga is the largest river in Europe.", clean)
        assertFalse(clean.startsWith("?"))
        assertFalse(clean.contains("Assistant"))
    }

    @Test
    fun stripsBonsaiThinkBlocks() {
        val raw = "<think>reasoning here</think> The answer is forty-two."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertTrue(clean.contains("forty-two"))
        assertFalse(clean.contains("reasoning"))
        assertFalse(clean.contains("think"))
    }
}
