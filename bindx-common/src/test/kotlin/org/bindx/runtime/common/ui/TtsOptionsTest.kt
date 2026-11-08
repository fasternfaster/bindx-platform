package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsOptionsTest {

    @Test
    fun casualPreset_setsStandardDefaults() {
        val options = TtsRuleOptions.fromPreset("Casual", "default-voice")
        assertEquals("Casual", options.preset)
        assertEquals("default-voice", options.voicePrompt)
        assertFalse(options.codeBlocks)
        assertFalse(options.acronyms)
        assertFalse(options.mathSymbols)
        assertTrue(options.currencies)
        assertTrue(options.units)
        assertFalse(options.numbersDates)
        assertTrue(options.emojiVerbalization)
        assertFalse(options.urlsPaths)
        assertTrue(options.homographs)
    }

    @Test
    fun developerPreset_enablesCodeAcronymsAndMath() {
        val options = TtsRuleOptions.fromPreset("Developer", "aria")
        assertEquals("Developer", options.preset)
        assertEquals("aria", options.voicePrompt)
        assertTrue(options.codeBlocks)
        assertTrue(options.acronyms)
        assertTrue(options.mathSymbols)
        assertTrue(options.currencies)
        assertTrue(options.units)
        assertFalse(options.numbersDates)
        assertFalse(options.emojiVerbalization)
        assertTrue(options.urlsPaths)
        assertTrue(options.homographs)
    }

    @Test
    fun accessibilityPreset_enablesClarityAndFormatting() {
        val options = TtsRuleOptions.fromPreset("Accessibility", "herald")
        assertEquals("Accessibility", options.preset)
        assertEquals("herald", options.voicePrompt)
        assertFalse(options.codeBlocks)
        assertTrue(options.acronyms)
        assertTrue(options.mathSymbols)
        assertTrue(options.currencies)
        assertTrue(options.units)
        assertFalse(options.numbersDates)
        assertTrue(options.emojiVerbalization)
        assertTrue(options.urlsPaths)
        assertTrue(options.homographs)
    }

    @Test
    fun autoSpeakDefaultsToOffAndCanBeSet() {
        val defaultOptions = TtsRuleOptions.fromPreset("Casual")
        assertEquals(TtsRuleOptions.AUTO_SPEAK_OFF, defaultOptions.autoSpeak)

        val answerOnly = TtsRuleOptions.fromPreset("Developer", autoSpeak = TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY)
        assertEquals(TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY, answerOnly.autoSpeak)

        val thinkingAnswer = TtsRuleOptions.fromPreset("Custom", autoSpeak = TtsRuleOptions.AUTO_SPEAK_THINKING_ANSWER)
        assertEquals(TtsRuleOptions.AUTO_SPEAK_THINKING_ANSWER, thinkingAnswer.autoSpeak)
    }
}
