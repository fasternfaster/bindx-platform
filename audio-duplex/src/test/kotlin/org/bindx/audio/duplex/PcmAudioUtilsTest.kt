package org.bindx.audio.duplex

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmAudioUtilsTest {

    @Test
    fun testPcmRingBufferPushAndSnapshot() {
        val ring = PcmRingBuffer(10)
        assertEquals(0, ring.currentSize)
        assertEquals(0, ring.snapshot().size)

        // Push 6 elements
        val chunk1 = shortArrayOf(1, 2, 3, 4, 5, 6)
        ring.push(chunk1)
        assertEquals(6, ring.currentSize)
        assertArrayEquals(chunk1, ring.snapshot())

        // Push 6 more elements -> triggers circular wrap (capacity is 10)
        val chunk2 = shortArrayOf(7, 8, 9, 10, 11, 12)
        ring.push(chunk2)
        assertEquals(10, ring.currentSize)
        // Last 10 elements should be: 3, 4, 5, 6, 7, 8, 9, 10, 11, 12
        val expected = shortArrayOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        assertArrayEquals(expected, ring.snapshot())

        // Clear ring
        ring.clear()
        assertEquals(0, ring.currentSize)
        assertEquals(0, ring.snapshot().size)
    }

    @Test
    fun testShortsToLeBytesAndBack() {
        val original = shortArrayOf(0, 1, -1, 32767, -32768, 1234, -5678)
        val bytes = shortsToLeBytes(original)
        assertEquals(original.size * 2, bytes.size)

        val restored = leBytesToShorts(bytes)
        assertArrayEquals(original, restored)
    }

    @Test
    fun testWrapAndDecodeWavPcm16Mono() {
        val pcm = ByteArray(3200) { (it % 128).toByte() }
        val wav = wrapPcm16MonoWav(pcm, sampleRate = 16_000)

        assertTrue(isRiffWav(wav))
        assertEquals(pcm.size + 44, wav.size)

        val decoded = decodeWavPcm16Mono(wav)
        assertNotNull(decoded)
        val (decodedPcm, rate) = decoded!!
        assertEquals(16_000, rate)
        assertArrayEquals(pcm, decodedPcm)
    }

    @Test
    fun testDecodeWavUnknownLengthUsesTheBytesOnHand() {
        val pcm = ByteArray(3200) { (it % 128).toByte() }
        val wav = wrapPcm16MonoWav(pcm, sampleRate = 16_000)
        wav[40] = 0xFF.toByte()
        wav[41] = 0xFF.toByte()
        wav[42] = 0xFF.toByte()
        wav[43] = 0xFF.toByte()

        val decoded = decodeWavPcm16Mono(wav)
        assertNotNull(decoded)
        val (decodedPcm, rate) = decoded!!
        assertEquals(16_000, rate)
        assertArrayEquals(pcm, decodedPcm)

        wav[40] = 0
        wav[41] = 0
        wav[42] = 0
        wav[43] = 0
        assertNull(decodeWavPcm16Mono(wav))
    }

    @Test
    fun testConcreteWavSizesPatchesAnOpenEndedDataChunk() {
        val pcm = ByteArray(3200) { (it % 128).toByte() }
        val concrete = wrapPcm16MonoWav(pcm, sampleRate = 24_000)
        assertSame(concrete, concreteWavSizes(concrete))

        val open = concrete.copyOf()
        open[40] = 0xFF.toByte()
        open[41] = 0xFF.toByte()
        open[42] = 0xFF.toByte()
        open[43] = 0xFF.toByte()
        val fixed = concreteWavSizes(open)
        assertTrue(fixed !== open)
        assertEquals(0xFF.toByte(), open[40])
        assertEquals(pcm.size, le32(fixed, 40))
        assertEquals(fixed.size - 8, le32(fixed, 4))
        val decoded = decodeWavPcm16Mono(fixed)
        assertNotNull(decoded)
        assertArrayEquals(pcm, decoded!!.first)
        assertEquals(24_000, decoded.second)
    }

    @Test
    fun testPcmRmsAndDb() {
        val silence = ShortArray(100) { 0 }
        assertEquals(0.0, pcmRms(silence), 1e-6)
        assertEquals(-120.0, rmsDb(silence), 1e-6)

        val nonZero = ShortArray(100) { 1000 }
        assertEquals(1000.0, pcmRms(nonZero), 1e-6)
        assertTrue(rmsDb(nonZero) > -40.0)
    }

    @Test
    fun testResamplePcm16Mono() {
        val pcm = ByteArray(320) { 0 }
        // 16kHz to 16kHz is no-op
        val unchanged = resamplePcm16Mono(pcm, fromRate = 16_000, toRate = 16_000)
        assertArrayEquals(pcm, unchanged)

        // 8kHz to 16kHz doubles sample count
        val upsampled = resamplePcm16Mono(pcm, fromRate = 8_000, toRate = 16_000)
        assertEquals(pcm.size * 2, upsampled.size)
    }

    private fun le32(wav: ByteArray, at: Int): Int =
        (wav[at].toInt() and 0xff) or
            ((wav[at + 1].toInt() and 0xff) shl 8) or
            ((wav[at + 2].toInt() and 0xff) shl 16) or
            ((wav[at + 3].toInt() and 0xff) shl 24)
}
