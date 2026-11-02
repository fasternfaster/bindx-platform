package org.bindx.runtime.common.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformFileSpeechRecognizerTest {
    @Test
    fun unsupportedNamesTheMissingApiOrRecognizer() {
        assertTrue(PlatformFileSpeechRecognizer.unsupportedReason(32, onDeviceAvailable = true)!!.contains("API 33"))
        assertTrue(PlatformFileSpeechRecognizer.unsupportedReason(32, onDeviceAvailable = true)!!.contains("API 32"))
        assertTrue(PlatformFileSpeechRecognizer.unsupportedReason(35, onDeviceAvailable = false)!!.contains("isOnDeviceRecognitionAvailable = false"))
        assertNull(PlatformFileSpeechRecognizer.unsupportedReason(35, onDeviceAvailable = true))
    }

    @Test
    fun errorNamesAreReadable() {
        assertEquals("ERROR_NO_MATCH", PlatformFileSpeechRecognizer.errorName(7))
        assertEquals("ERROR_LANGUAGE_UNAVAILABLE", PlatformFileSpeechRecognizer.errorName(13))
        assertEquals("error 99", PlatformFileSpeechRecognizer.errorName(99))
    }

    @Test
    fun languageMatchIgnoresCaseAndSeparator() {
        assertTrue(PlatformFileSpeechRecognizer.hasLanguage(listOf("en_us", "de-DE"), "en-US"))
        assertFalse(PlatformFileSpeechRecognizer.hasLanguage(listOf("en-GB"), "en-US"))
    }

    @Test
    fun segmentsJoinInOrder() {
        assertEquals("after early nightfall the lamps", PlatformFileSpeechRecognizer.joinSegments(listOf(" after early ", "", "nightfall the lamps")))
    }
}
