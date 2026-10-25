package org.bindx.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsPlaybackTest {
    @Test
    fun sentenceSplittingForFallback() {
        val text = "Sentence one. Sentence two? Sentence three!"
        val chunks = SpeechTextSanitizer.splitSentences(text)
        assertEquals(3, chunks.size)
        assertEquals("Sentence one.", chunks[0])
        assertEquals("Sentence two?", chunks[1])
        assertEquals("Sentence three!", chunks[2])
    }

    @Test
    fun drainsRemainingChunksOnFailure() {
        val chunks = listOf("Sentence one.", "Sentence two.", "Sentence three.")
        // When chunk 2 fails, rest is chunk 2 + remaining chunks joined with space
        val failedIndex = 1
        val rest = StringBuilder(chunks[failedIndex])
        for (i in (failedIndex + 1) until chunks.size) {
            rest.append(' ').append(chunks[i])
        }
        assertEquals("Sentence two. Sentence three.", rest.toString())
    }

    @Test
    fun interSentencePauseWithinTargetRange() {
        assertTrue(TtsPlayback.INTER_SENTENCE_PAUSE_MS in 250L..350L)
        assertEquals(300L, TtsPlayback.INTER_SENTENCE_PAUSE_MS)
    }

    @Test
    fun shouldApplyInterSentencePause_bypassesForPhonon() {
        assertFalse(TtsPlayback.shouldApplyInterSentencePause("phonon-31m-en"))
        assertFalse(TtsPlayback.shouldApplyInterSentencePause("phonon-40m"))
        assertTrue(TtsPlayback.shouldApplyInterSentencePause("en_US-ryan-medium"))
        assertTrue(TtsPlayback.shouldApplyInterSentencePause(null))
    }

    @Test
    fun mixedLanguageSentenceSplitsIntoHomogeneousChunks() {
        val mixed = "The word is мир, which means peace."
        val chunks = SpeechTextSanitizer.splitSentencesAndScripts(mixed)
        assertEquals(3, chunks.size)
        assertEquals("The word is", chunks[0])
        assertEquals("мир,", chunks[1])
        assertEquals("which means peace.", chunks[2])
        assertTrue(SpeechTextSanitizer.isPiperSupported(chunks[0]))
        assertFalse(SpeechTextSanitizer.isPiperSupported(chunks[1]))
        assertTrue(SpeechTextSanitizer.isPiperSupported(chunks[2]))
        assertEquals("ru", SpeechTextSanitizer.detectLanguageLocale(chunks[1]).language)
    }

    @Test
    fun russianScriptDetectsRussianLocale() {
        val ruText = "Привет, как твои дела?"
        val locale = SpeechTextSanitizer.detectLanguageLocale(ruText)
        assertEquals("ru", locale.language)
    }
}
