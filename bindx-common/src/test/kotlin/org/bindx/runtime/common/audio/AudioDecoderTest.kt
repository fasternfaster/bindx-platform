package org.bindx.runtime.common.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioDecoderTest {

    @Test
    fun testWavHeaderCreationAndDecoding() {
        // Create 1000 samples of 16-bit mono PCM (2000 bytes) at 16000 Hz
        val pcm = ByteArray(2000) { (it % 127).toByte() }
        val wav = AudioDecoder.wrapPcm16MonoWav(pcm, sampleRate = 16000)

        assertTrue(AudioDecoder.isRiffWav(wav))
        assertEquals(44 + 2000, wav.size)

        val decoded = AudioDecoder.decodeWav(wav)
        assertNotNull(decoded)
        assertEquals(16000, decoded!!.sampleRate)
        assertEquals(1, decoded.channels)
        assertEquals(16, decoded.bitsPerSample)
        assertEquals(2000, decoded.pcmData.size)
        // 1000 samples at 16000 Hz is 1000/16000 = 0.0625 s = 62 ms
        assertEquals(62L, decoded.durationMs)
    }

    @Test
    fun testNonWavDataReturnsNull() {
        val randomBytes = ByteArray(32) { 0xFF.toByte() }
        assertFalse(AudioDecoder.isRiffWav(randomBytes))
        assertNull(AudioDecoder.decodeWav(randomBytes))
    }

    @Test
    fun testStereoToMonoConversion() {
        // 4 bytes per stereo sample (2 bytes L, 2 bytes R)
        // Sample 1: L = 1000, R = 3000 -> Mono = 2000
        val stereoBytes = ByteArray(4)
        stereoBytes[0] = (1000 and 0xFF).toByte()
        stereoBytes[1] = ((1000 shr 8) and 0xFF).toByte()
        stereoBytes[2] = (3000 and 0xFF).toByte()
        stereoBytes[3] = ((3000 shr 8) and 0xFF).toByte()

        val monoBytes = AudioDecoder.convertStereoToMono16Bit(stereoBytes)
        assertEquals(2, monoBytes.size)

        val shorts = AudioDecoder.leBytesToShorts(monoBytes)
        assertEquals(1, shorts.size)
        assertEquals(2000.toShort(), shorts[0])
    }

    @Test
    fun testResamplePcm16Mono() {
        // 8000 Hz -> 16000 Hz (upsample 2x)
        val pcm8k = ShortArray(100) { (it * 10).toShort() }
        val bytes8k = AudioDecoder.shortsToLeBytes(pcm8k)

        val bytes16k = AudioDecoder.resamplePcm16Mono(bytes8k, fromRate = 8000, toRate = 16000)
        assertEquals(400, bytes16k.size) // 200 samples * 2 bytes
    }

    @Test
    fun testPcmRmsCalculation() {
        val silent = ShortArray(100) { 0 }
        assertEquals(0.0, AudioDecoder.pcmRms(silent), 0.001)

        val loud = ShortArray(100) { 1000 }
        assertEquals(1000.0, AudioDecoder.pcmRms(loud), 0.001)
    }

    @Test
    fun testCalculateDurationMs() {
        // 16000 Hz, 1 channel, 16 bits = 32000 bytes/sec
        // 32000 bytes = 1000 ms
        val dur = AudioDecoder.calculateDurationMs(32000, 16000, 1, 16)
        assertEquals(1000L, dur)
    }
}
