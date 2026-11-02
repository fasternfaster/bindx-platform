package org.bindx.chat.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechInFailureTest {
    @Test
    fun missingModelIsShownSilenceIsNot() {
        assertTrue(SpeechInFailure.shouldShowInVoiceLoop("Speech-in model 'whisper-base' is not installed."))
        assertTrue(SpeechInFailure.shouldShowInVoiceLoop("'Gemma' is not a speech-in (STT) model."))
        assertFalse(SpeechInFailure.shouldShowInVoiceLoop("No speech recognized."))
        assertFalse(SpeechInFailure.shouldShowInVoiceLoop("No speech audio captured."))
    }
}
