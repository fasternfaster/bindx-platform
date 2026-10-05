package org.bindx.chat.audio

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

    @Test
    fun preservesItalicsAndBoldWordsWithoutAsterisks() {
        val raw = "Here is *italic text*, **bold text**, and ***bold italic***."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("Here is italic text, bold text, and bold italic.", clean)
        assertFalse(clean.contains("*"))

        val underscores = "Here is _italic_ and __bold__."
        val cleanUnderscores = SpeechTextSanitizer.sanitizeForSpeech(underscores)
        assertEquals("Here is italic and bold.", cleanUnderscores)
        assertFalse(cleanUnderscores.contains("_"))
    }

    @Test
    fun unwrapsLatexTextAndFormulas() {
        val raw = "The constant is \$c\$ and formula is \$\\text{energy} = mc^2\$."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("The constant is c and formula is energy = mc squared.", clean)
        assertFalse(clean.contains("\$"))
        assertFalse(clean.contains("\\text"))
    }

    @Test
    fun unwrapsFractionsAndSquareRoots() {
        val raw = "Velocity is \$\\frac{d}{t}\$ and hypotenuse is \$\\sqrt{a^2 + b^2}\$."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("Velocity is d over t and hypotenuse is square root of a squared + b squared.", clean)
        assertFalse(clean.contains("\\frac"))
        assertFalse(clean.contains("\\sqrt"))
    }

    @Test
    fun translatesMathOperatorsAndSymbolsToWords() {
        val raw = "x \\approx 3.14, a \\neq b, y \\leq 10, z \\geq 0, 5 \\pm 1, 3 \\times 4, temp is 25°C with 80% humidity."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertTrue(clean.contains("approximately"))
        assertTrue(clean.contains("is not equal to"))
        assertTrue(clean.contains("is less than or equal to"))
        assertTrue(clean.contains("is greater than or equal to"))
        assertTrue(clean.contains("plus or minus"))
        assertTrue(clean.contains("times"))
        assertTrue(clean.contains("25 degrees C"))
        assertTrue(clean.contains("80 percent"))
        assertFalse(clean.contains("\\approx"))
        assertFalse(clean.contains("°"))
        assertFalse(clean.contains("%"))
    }

    @Test
    fun translatesArrowsToSpokenTransitions() {
        val raw = "Input -> Process --> Output => Result"
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("Input to Process to Output implies Result", clean)
        assertFalse(clean.contains("->"))
        assertFalse(clean.contains("=>"))
    }

    @Test
    fun stripsHtmlCommentsAndDataUris() {
        val raw = "<!-- bindx:image_prompt=sunset -->\n![preview](data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=)"
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("", clean)
    }

    @Test
    fun speakableTranscriptTextInChatMessageItemPreservesWords() {
        val raw = "*Italic statement* and **bold point**"
        val clean = org.bindx.chat.ui.components.speakableTranscriptText(raw)
        assertEquals("Italic statement and bold point", clean)
    }

    @Test
    fun expandsParenthesizedAndStandaloneAcronyms() {
        val raw = "In General Relativity (GR) and Quantum Mechanics (QM), we compare QFT with GR."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("In General Relativity G R and Quantum Mechanics Q M, we compare Q F T with G R.", clean)
    }

    @Test
    fun expandsKnownTechAcronymsAndUnits() {
        val raw = "LLM with 15dB isolation and 200ms latency on NPU using AI."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("L L M with 15 decibels isolation and 200 milliseconds latency on N P U using A I.", clean)
    }

    @Test
    fun normalizesScientificNotationWithNegativeExponentsAndSuperscripts() {
        val latex = "The Planck length is approx \$10^{-35}\$ meters."
        val cleanLatex = SpeechTextSanitizer.sanitizeForSpeech(latex)
        assertEquals("The Planck length is approx ten to the negative thirty-five meters.", cleanLatex)

        val unicodeSuperscript = "The scale is 10⁻³⁵ meters."
        val cleanUnicode = SpeechTextSanitizer.sanitizeForSpeech(unicodeSuperscript)
        assertEquals("The scale is ten to the negative thirty-five meters.", cleanUnicode)

        val coefficient = "Charge is 1.6 \\times 10^{-19} C."
        val cleanCoeff = SpeechTextSanitizer.sanitizeForSpeech(coefficient)
        assertEquals("Charge is 1.6 times ten to the negative nineteen C.", cleanCoeff)
    }

    @Test
    fun normalizesGeneralNegativePowers() {
        val raw = "The decay rate is x^{-2} and temperature factor is e^{-5}."
        val clean = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertEquals("The decay rate is x to the power of negative two and temperature factor is e to the power of negative five.", clean)
    }

    @Test
    fun convertsNumbersToWordsCorrectly() {
        assertEquals("zero", SpeechTextSanitizer.numberToWords(0))
        assertEquals("five", SpeechTextSanitizer.numberToWords(5))
        assertEquals("nineteen", SpeechTextSanitizer.numberToWords(19))
        assertEquals("thirty-five", SpeechTextSanitizer.numberToWords(35))
        assertEquals("negative thirty-five", SpeechTextSanitizer.numberToWords(-35))
        assertEquals("one hundred twenty-three", SpeechTextSanitizer.numberToWords(123))
    }
}


