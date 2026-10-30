package org.bindx.audio.duplex

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class WavStreamTest {

    @Test
    fun splitPrefixAndUnpaddedTailReassemble() {
        val raw = byteArrayOf(1, 2, 3, 4, 5)
        val b64 = Base64.getEncoder().withoutPadding().encodeToString(raw)
        val decoder = StreamingBase64Decoder()
        assertEquals(0, decoder.append("data:aud").size)
        assertEquals(0, decoder.append("io/wav;base").size)
        val first = decoder.append("64," + b64.substring(0, 4))
        assertArrayEquals(byteArrayOf(1, 2, 3), first)
        assertEquals(0, decoder.append(b64.substring(4)).size)
        assertArrayEquals(byteArrayOf(4, 5), decoder.finish())
    }

    @Test
    fun extractorYieldsPcmAfterTheHeaderAndThenPassesThrough() {
        val pcm = byteArrayOf(9, 8, 7, 6)
        val wav = wrapPcm16MonoWav(pcm, sampleRate = 24_000)
        val extractor = WavPcmExtractor()
        assertEquals(0, extractor.push(wav.copyOfRange(0, 20)).size)
        assertEquals(0, extractor.sampleRate)
        val got = extractor.push(wav.copyOfRange(20, wav.size))
        assertEquals(24_000, extractor.sampleRate)
        assertArrayEquals(pcm, got)
        val more = byteArrayOf(1, 2)
        assertArrayEquals(more, extractor.push(more))
    }

    @Test
    fun openEndedWavStreamsToPcm() {
        val pcm = ByteArray(5) { (it + 1).toByte() }
        val wav = wrapPcm16MonoWav(pcm, sampleRate = 24_000)
        wav[40] = 0xFF.toByte()
        wav[41] = 0xFF.toByte()
        wav[42] = 0xFF.toByte()
        wav[43] = 0xFF.toByte()
        val b64 = Base64.getEncoder().withoutPadding().encodeToString(wav)
        val decoder = StreamingBase64Decoder()
        val extractor = WavPcmExtractor()
        val out = java.io.ByteArrayOutputStream()
        for (c in "data:audio/wav;base64,$b64") {
            val fresh = decoder.append(c.toString())
            if (fresh.isNotEmpty()) out.write(extractor.push(fresh))
        }
        val tail = decoder.finish()
        if (tail.isNotEmpty()) out.write(extractor.push(tail))
        assertEquals(24_000, extractor.sampleRate)
        assertArrayEquals(pcm, out.toByteArray())
        val decoded = decodeWavPcm16Mono(concreteWavSizes(wav))
        assertArrayEquals(pcm, decoded!!.first)
    }
}
