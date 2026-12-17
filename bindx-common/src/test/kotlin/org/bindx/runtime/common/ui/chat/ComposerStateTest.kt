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

    @Test
    fun shouldStackControlsRequiresMultiLineAndMultipleControls() {
        // Empty or single-line text stays inline
        assertFalse(ComposerLayout.shouldStackControls("", 1, hasLeading = true, hasMic = true, hasDualAction = false))
        assertFalse(ComposerLayout.shouldStackControls("hello", 1, hasLeading = true, hasMic = true, hasDualAction = false))

        // Explicit newline stacks when 2+ controls exist
        assertTrue(ComposerLayout.shouldStackControls("line 1\nline 2", 1, hasLeading = true, hasMic = true, hasDualAction = false))

        // Wrapped 2+ lines stacks when 2+ controls exist
        assertTrue(ComposerLayout.shouldStackControls("a long wrapped prompt", 2, hasLeading = true, hasMic = true, hasDualAction = false))
        assertTrue(ComposerLayout.shouldStackControls("a long wrapped prompt", 3, hasLeading = false, hasMic = true, hasDualAction = false))

        // Single-control composer (no leading, no mic, single action) never stacks
        assertFalse(ComposerLayout.shouldStackControls("line 1\nline 2", 2, hasLeading = false, hasMic = false, hasDualAction = false))
    }

    @Test
    fun inlineChromeDpAccountsForActiveSlotsAndPadding() {
        // Leading (8+8+40) + field (8+32) + thumb (8) + trailing (4 + 2*40 + 10 = 94) = 198
        assertEquals(
            198,
            ComposerLayout.inlineChromeDp(
                hasLeading = true,
                hasMic = true,
                hasDualAction = false,
                hasScrollThumbPadding = true,
            ),
        )
        // No leading (12+8+0) + field (8+32) + no thumb (0) + trailing (4 + 1*40 + 0 = 44) = 104
        assertEquals(
            104,
            ComposerLayout.inlineChromeDp(
                hasLeading = false,
                hasMic = false,
                hasDualAction = false,
                hasScrollThumbPadding = false,
            ),
        )
        // Dual action adds 40dp button + 10dp spacing = +50dp over single action
        assertEquals(
            248,
            ComposerLayout.inlineChromeDp(
                hasLeading = true,
                hasMic = true,
                hasDualAction = true,
                hasScrollThumbPadding = true,
            ),
        )
    }

    @Test
    fun measurementTextForInlineLineCountReplacesOnlyTrailingSpaces() {
        assertEquals("", ComposerLayout.measurementTextForInlineLineCount(""))
        assertEquals("generate an animated 3d", ComposerLayout.measurementTextForInlineLineCount("generate an animated 3d"))
        assertEquals(
            "generate an animated 3d\u00A0",
            ComposerLayout.measurementTextForInlineLineCount("generate an animated 3d "),
        )
        assertEquals(
            "generate an animated 3d\u00A0\u00A0\u00A0",
            ComposerLayout.measurementTextForInlineLineCount("generate an animated 3d   "),
        )
        assertEquals("\u00A0\u00A0\u00A0", ComposerLayout.measurementTextForInlineLineCount("   "))
    }
}
