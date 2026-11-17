package org.bindx.runtime.common.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerStateTest {
    @Test
    fun theFieldNeverCarriesStatusText() {
        assertEquals("Ask anything...", ComposerState("Ask anything...").placeholder)
        assertEquals("Ask anything...", ComposerState("Ask anything...", isRecording = true).placeholder)
        assertEquals("Ask anything...", ComposerState("Ask anything...", isTranscribing = true).placeholder)
    }

    @Test
    fun transcribingShowsTheCancelLineAboveThePill() {
        assertEquals("Transcribing, tap to cancel", ComposerState("Ask", isTranscribing = true).statusLine)
        assertNull(ComposerState("Ask").statusLine)
        assertNull(ComposerState("Ask", isRecording = true).statusLine)
    }

    @Test
    fun micPulsesWhileRecordingAndTranscribingNotIdle() {
        assertFalse(ComposerState("Ask").micPulses)
        assertTrue(ComposerState("Ask", isRecording = true).micPulses)
        assertTrue(ComposerState("Ask", isTranscribing = true).micPulses)
        assertTrue(ComposerMicPulse.MIN_ALPHA in 0.4f..0.9f)
        assertTrue(ComposerMicPulse.MAX_SCALE in 1.0f..1.15f)
    }

    @Test
    fun anActiveMicCanBeTappedToStopOrCancel() {
        assertFalse(ComposerState("Ask").micTappable(enabled = false))
        assertTrue(ComposerState("Ask").micTappable(enabled = true))
        assertTrue(ComposerState("Ask", isRecording = true).micTappable(enabled = false))
        assertTrue(ComposerState("Ask", isTranscribing = true).micTappable(enabled = false))
        assertEquals("Cancel transcription", ComposerMicLook.TRANSCRIBING.description)
    }

    @Test
    fun canSendNeedsTextOrStagedInputAndAnIdleMic() {
        val idle = ComposerState("Ask")
        assertFalse(idle.canSend("  "))
        assertTrue(idle.canSend("hi"))
        assertTrue(idle.copy(hasStagedInput = true).canSend(""))
        assertFalse(idle.copy(isGenerating = true).canSend("hi"))
        assertTrue(idle.copy(isGenerating = true, replyInComposer = true).canSend("hi"))
        assertFalse(idle.copy(isGenerating = true, replyInComposer = true).canSend("  "))
        assertFalse(idle.copy(isGenerating = true, replyInComposer = true, hasStagedInput = true).canSend(""))
        assertFalse(idle.copy(isRecording = true).canSend("hi"))
        assertFalse(idle.copy(isTranscribing = true).canSend("hi"))
    }

    @Test
    fun micIconShowsTheRecordingState() {
        assertEquals(ComposerMicLook.IDLE, ComposerState("Ask").micLook)
        assertEquals(ComposerMicLook.RECORDING, ComposerState("Ask", isRecording = true).micLook)
        assertEquals(ComposerMicLook.TRANSCRIBING, ComposerState("Ask", isRecording = true, isTranscribing = true).micLook)
        assertEquals("Stop dictation", ComposerMicLook.RECORDING.description)
    }

    @Test
    fun waveformOnlyWhileRecording() {
        assertFalse(ComposerState("Ask").showsWaveform)
        assertTrue(ComposerState("Ask", isRecording = true).showsWaveform)
        assertFalse(ComposerState("Ask", isTranscribing = true).showsWaveform)
        assertFalse(ComposerState("Ask", isRecording = true, isTranscribing = true).showsWaveform)
    }

    @Test
    fun timeLeftOnlyForACappedCapture() {
        assertEquals("30s left", ComposerState.remainingLabel(0L, 30))
        assertEquals("18s left", ComposerState.remainingLabel(11_500L, 30))
        assertEquals("0s left", ComposerState.remainingLabel(45_000L, 30))
        assertNull(ComposerState.remainingLabel(5_000L, 0))
    }
}
