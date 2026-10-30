package org.bindx.runtime.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WavPcmTest {
    @Test
    fun `decodePrompt rejects empty and non-data URIs`() {
        assertNull(WavPcm.decodePrompt(""))
        assertNull(WavPcm.decodePrompt("hello"))
        assertNull(WavPcm.decodePrompt("data:audio/wav,not-base64"))
    }

    @Test
    fun `decode 16kHz mono wav from data URI`() {
        val wav = pcm16Wav(shortArrayOf(0, 16384, -16384, 0), sampleRate = 16_000)
        val uri = "data:audio/wav;base64," + Base64.getEncoder().encodeToString(wav)
        val pcm = WavPcm.decodePrompt(uri)
        assertNotNull(pcm)
        assertEquals(16_000, pcm!!.sampleRate)
        assertEquals(4, pcm.samples.size)
        assertTrue(abs(pcm.samples[1] - 0.5f) < 0.01f)
        assertTrue(abs(pcm.samples[2] + 0.5f) < 0.01f)
    }

    @Test
    fun `resample 8kHz wav to whisper 16kHz`() {
        val wav = pcm16Wav(shortArrayOf(0, 32767, 0, -32767), sampleRate = 8_000)
        val uri = "data:audio/wav;base64," + Base64.getEncoder().encodeToString(wav)
        val pcm = WavPcm.decodePrompt(uri)
        assertNotNull(pcm)
        assertEquals(16_000, pcm!!.sampleRate)
        assertTrue(pcm.samples.size >= 7)
    }

    @Test
    fun `stereo wav is rejected`() {
        val wav =
            pcm16Wav(
                shortArrayOf(32767, -32767, 0, 0),
                sampleRate = 16_000,
                channels = 2,
            )
        assertNull(WavPcm.decodeWav(wav))
    }

    @Test
    fun `wrapPcmWithWavHeader produces decodable mono wav`() {
        val pcm = ByteArray(8)
        // two frames of silence (4 bytes) would be 2 samples; use 8 bytes = 4 samples
        val wav = WavPcm.wrapPcmWithWavHeader(pcm, sampleRate = 16_000, channels = 1, bitsPerSample = 16)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals('R'.code.toByte(), wav[0])
        assertEquals('I'.code.toByte(), wav[1])
        assertEquals('F'.code.toByte(), wav[2])
        assertEquals('F'.code.toByte(), wav[3])
        val decoded = WavPcm.decodeWav(wav)
        assertNotNull(decoded)
        assertEquals(16_000, decoded!!.sampleRate)
        assertEquals(4, decoded.samples.size)
    }

    @Test
    fun `openEndedWavHeader keeps the rate and marks sizes unknown`() {
        val header = WavPcm.openEndedWavHeader(sampleRate = 24_000, channels = 1, bitsPerSample = 16)
        assertEquals(44, header.size)
        assertEquals('R'.code.toByte(), header[0])
        assertEquals('d'.code.toByte(), header[36])
        val view = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(-1, view.getInt(4))
        assertEquals(24_000, view.getInt(24))
        assertEquals(-1, view.getInt(40))
        val concrete = WavPcm.wavHeader(pcmBytes = 8, sampleRate = 24_000, channels = 1, bitsPerSample = 16)
        val sized = ByteBuffer.wrap(concrete).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44, sized.getInt(4))
        assertEquals(8, sized.getInt(40))
    }

    private fun pcm16Wav(
        samples: ShortArray,
        sampleRate: Int,
        channels: Int = 1,
    ): ByteArray {
        val dataLen = samples.size * 2
        val total = 36 + dataLen
        val buf = ByteBuffer.allocate(44 + dataLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt(total)
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray())
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * channels * 2)
        buf.putShort((channels * 2).toShort())
        buf.putShort(16)
        buf.put("data".toByteArray())
        buf.putInt(dataLen)
        for (s in samples) buf.putShort(s)
        return buf.array()
    }
}
