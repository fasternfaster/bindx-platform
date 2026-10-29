package org.bindx.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Lfm3VoicesTest {
    @Test
    fun choicesStartWithEnglishAndCoverAllLocales() {
        assertEquals(listOf("Female (US)", "Male (US)", "Female (UK)", "Male (UK)"), Lfm3Voices.CHOICES.take(4))
        assertEquals(38, Lfm3Voices.CHOICES.size)
        assertTrue("Male (ZH)" in Lfm3Voices.CHOICES)
    }

    @Test
    fun onlyLfm3PromptsReachTheHub() {
        val id = "LFM3-Audio-2B-Q4_K_M"
        assertEquals("Male (DE)", Lfm3Voices.promptFor(id, "Male (DE)"))
        assertEquals("male@de", Lfm3Voices.promptFor(id, "male@de"))
        assertNull(Lfm3Voices.promptFor(id, "Default (US)"))
        assertNull(Lfm3Voices.promptFor(id, "Female (XX)"))
        assertEquals("Default (US)", Lfm3Voices.promptFor("phonon-v1", "Default (US)"))
    }
}
