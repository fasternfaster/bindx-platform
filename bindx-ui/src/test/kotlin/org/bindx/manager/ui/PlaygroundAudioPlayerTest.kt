package org.bindx.manager.ui

import org.bindx.manager.ui.components.playground.wavSampleRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaygroundAudioPlayerTest {
    private fun header(tag: String, rate: Int): ByteArray {
        val b = ByteArray(44)
        "RIFF".toByteArray().copyInto(b, 0)
        tag.toByteArray().copyInto(b, 8)
        for (i in 0..3) b[24 + i] = (rate shr (8 * i)).toByte()
        return b
    }

    @Test
    fun sampleRateComesFromTheWavHeaderNotAGuess() {
        assertEquals(16000, wavSampleRate(header("WAVE", 16000)))
        assertEquals(44100, wavSampleRate(header("WAVE", 44100)))
    }

    @Test
    fun nonWavOrShortHeaderHasNoSampleRate() {
        assertNull(wavSampleRate(header("AVI ", 16000)))
        assertNull(wavSampleRate(ByteArray(10)))
    }
}
