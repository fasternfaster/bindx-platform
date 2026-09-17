package com.aihub.daemon.ui.inspector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InspectorUtilsTest {

    @Test
    fun `extractAudioPathHints skips space after file colon`() {
        val hint = "[WAV Audio: 57388 bytes, file: /data/user/0/com.aihub.daemon/cache/stt_audio/stt_test.wav]"
        val paths = extractAudioPathHints(hint)
        assertEquals(1, paths.size)
        assertEquals("/data/user/0/com.aihub.daemon/cache/stt_audio/stt_test.wav", paths[0])
    }

    @Test
    fun `extractAudioPathHints empty when no file marker`() {
        assertTrue(extractAudioPathHints("Hello from AI Hub.").isEmpty())
        assertTrue(extractAudioPathHints(null).isEmpty())
    }
}
