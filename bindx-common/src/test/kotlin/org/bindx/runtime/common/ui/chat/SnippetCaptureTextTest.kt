package org.bindx.runtime.common.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class SnippetCaptureTextTest {
    @Test
    fun recordAndStopTexts() {
        assertEquals("Snippet Capture (16 kHz Mono)", SnippetCaptureText.TITLE)
        assertEquals("Record Snippet", SnippetCaptureText.button(false, 0, 30))
        assertEquals("Stop (7s / 30s)", SnippetCaptureText.button(true, 7, 30))
    }
}
