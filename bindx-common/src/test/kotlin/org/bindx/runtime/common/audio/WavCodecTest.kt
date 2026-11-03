package org.bindx.runtime.common.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class WavCodecTest {

    private fun expectedHeader(pcmSize: Int, rate: Int, ch: Int, bits: Int): ByteArray {
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(pcmSize + 36).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(ch.toShort())
        b.putInt(rate).putInt(rate * ch * (bits / 8)).putShort((ch * (bits / 8)).toShort()).putShort(bits.toShort())
        b.put("data".toByteArray()).putInt(pcmSize)
        return b.array()
    }

    @Test
    fun headerMatchesRiffLayout() {
        assertArrayEquals(expectedHeader(100, 16_000, 1, 16), WavCodec.createWavHeader(100, 16_000, 1, 16))
        assertArrayEquals(expectedHeader(4410, 22_050, 2, 16), WavCodec.createWavHeader(4410, 22_050, 2, 16))
        assertArrayEquals(expectedHeader(0, 24_000, 1, 16), WavCodec.createWavHeader(0, 24_000, 1, 16))
    }

    @Test
    fun concreteSizesRewritesSentinelAndKeepsFittingHeader() {
        val pcm = ByteArray(10) { it.toByte() }
        val ok = WavCodec.createWavHeader(pcm.size, 16_000, 1, 16) + pcm
        assertSame(ok, WavCodec.concreteWavSizes(ok))
        val streamed = ok.copyOf()
        for (i in 40..43) streamed[i] = 0xFF.toByte()
        val fixed = WavCodec.concreteWavSizes(streamed)
        assertEquals(10L, WavCodec.readLeU32(fixed, 40))
        assertEquals((fixed.size - 8).toLong(), WavCodec.readLeU32(fixed, 4))
    }

    @Test
    fun oddPcmByteIsHeldUntilTheNextChunkAndPaddedAtTheEnd() {
        val tail = Pcm16OddTail()
        assertEquals(null, tail.push(ByteArray(0)))
        assertEquals(null, tail.push(byteArrayOf(1)))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), tail.push(byteArrayOf(2, 3, 4)))
        assertArrayEquals(byteArrayOf(5, 6), tail.push(byteArrayOf(5, 6)))
        assertEquals(null, tail.finish())
        val mid = Pcm16OddTail()
        assertArrayEquals(byteArrayOf(1, 2), mid.push(byteArrayOf(1, 2, 3)))
        assertArrayEquals(byteArrayOf(3, 4), mid.push(byteArrayOf(4)))
        assertEquals(null, mid.finish())
        val end = Pcm16OddTail()
        end.push(byteArrayOf(7))
        assertArrayEquals(byteArrayOf(7, 0), end.finish())
        assertEquals(null, end.finish())
    }

    @Test
    fun pcmConversionsRoundTrip() {
        val s = shortArrayOf(0, 1, -1, 32767, -32768, 1234)
        assertArrayEquals(s, WavCodec.leBytesToShorts(WavCodec.shortsToLeBytes(s)))
        assertEquals(0.0, WavCodec.pcmRms(ShortArray(0)), 0.0)
        val up = WavCodec.resamplePcm16Mono(WavCodec.shortsToLeBytes(shortArrayOf(0, 100)), 8_000, 16_000)
        assertArrayEquals(shortArrayOf(0, 50, 100, 100), WavCodec.leBytesToShorts(up))
    }
}
