package org.bindx.runtime.common.audio

import org.bindx.runtime.common.ui.TtsRuleOptions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechInitialismTest {

    @After
    fun resetDictionary() {
        SpeechWords.resetForTest()
    }

    @Test
    fun spellsInitialismsThatAreNotDictionaryWords() {
        SpeechWords.installForTest(setOf("nasa", "ram", "cpu", "fbi", "html", "ok", "usa"))
        val on = spellOn()

        assertEquals(
            "Use A I D L and I P C for communication.",
            SpeechTextSanitizer.sanitizeForSpeech("Use AIDL and IPC for communication.", on),
        )
        assertEquals(
            "NASA put RAM in the CPU.",
            SpeechTextSanitizer.sanitizeForSpeech("NASA put RAM in the CPU.", on),
        )
        assertEquals(
            "The FBI page is HTML across the USA.",
            SpeechTextSanitizer.sanitizeForSpeech("The FBI page is HTML across the USA.", on),
        )
        assertEquals(
            "Play the M P three as I P V four in four K.",
            SpeechTextSanitizer.sanitizeForSpeech("Play the MP3 as IPv4 in 4K.", on),
        )
        assertEquals(
            "Central Processing Unit CPU is fast.",
            SpeechTextSanitizer.sanitizeForSpeech("Central Processing Unit (CPU) is fast.", on),
        )
        assertEquals(
            "The accelerator N P U is on.",
            SpeechTextSanitizer.sanitizeForSpeech("The accelerator (NPU) is on.", on),
        )
        assertEquals("ABCDEFG", SpeechTextSanitizer.spellInitialisms("ABCDEFG"))
        assertEquals("A B C D E F", SpeechTextSanitizer.spellInitialisms("ABCDEF"))
    }

    @Test
    fun acronymDialOffLeavesTokensIntact() {
        SpeechWords.installForTest(setOf("nasa", "ram"))
        val off = TtsRuleOptions.fromPreset("Casual")

        assertEquals(
            "Use AIDL and IPC for communication.",
            SpeechTextSanitizer.sanitizeForSpeech("Use AIDL and IPC for communication.", off),
        )
        assertEquals(
            "NASA put RAM in the CPU.",
            SpeechTextSanitizer.sanitizeForSpeech("NASA put RAM in the CPU.", off),
        )
    }

    @Test
    fun doesNotSpellUntilTheDictionaryIsLoaded() {
        val on = spellOn()
        assertEquals(
            "Use AIDL and IPC beside NASA.",
            SpeechTextSanitizer.sanitizeForSpeech("Use AIDL and IPC beside NASA.", on),
        )
    }

    private fun spellOn(): TtsRuleOptions = TtsRuleOptions(
        preset = "Custom",
        acronyms = true,
        codeBlocks = false,
        mathSymbols = false,
        currencies = false,
        units = false,
        numbersDates = false,
        emojiVerbalization = false,
        urlsPaths = false,
        homographs = false,
        leetspeak = false,
    )
}
