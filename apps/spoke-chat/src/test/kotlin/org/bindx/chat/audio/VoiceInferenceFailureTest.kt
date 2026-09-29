package org.bindx.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInferenceFailureTest {
    @Test
    fun overlayMessageIncludesBindXPrefix() {
        assertEquals(
            "BindX failed: Inference engine failed to produce tokens for prompt.",
            VoiceInferenceFailure.overlayMessage(
                "Inference engine failed to produce tokens for prompt.",
            ),
        )
    }

    @Test
    fun blankMessageStillVisible() {
        assertEquals("BindX failed", VoiceInferenceFailure.overlayMessage("  "))
    }

    @Test
    fun rearmOnlyInContinuousVoiceOverlay() {
        assertTrue(VoiceInferenceFailure.shouldRearmListen(true, true))
        assertFalse(VoiceInferenceFailure.shouldRearmListen(true, false))
        assertFalse(VoiceInferenceFailure.shouldRearmListen(false, true))
    }
}
