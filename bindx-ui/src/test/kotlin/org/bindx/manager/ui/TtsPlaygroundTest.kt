package org.bindx.manager.ui

import java.util.Base64
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.components.playground.DecodedWav
import org.bindx.manager.ui.components.playground.StreamingBase64Decoder
import org.bindx.manager.ui.components.playground.TtsAudioHelper
import org.junit.Assert.*
import org.junit.Test

class TtsPlaygroundTest {

    @Test
    fun testWavHeaderCreationAndDecodingRoundtrip() {
        val pcmSize = 44100 // 1 second of 22050 Hz 16-bit mono
        val header = TtsAudioHelper.createWavHeader(
            pcmSize = pcmSize,
            sampleRate = 22050,
            channels = 1,
            bitsPerSample = 16,
        )
        assertEquals(44, header.size)

        val dummyPcm = ByteArray(pcmSize) { (it % 128).toByte() }
        val fullWav = header + dummyPcm

        val decoded = TtsAudioHelper.decodeWav(fullWav)
        assertNotNull(decoded)
        assertEquals(22050, decoded!!.sampleRate)
        assertEquals(1, decoded.channels)
        assertEquals(16, decoded.bitsPerSample)
        assertEquals(pcmSize, decoded.pcmData.size)
        assertArrayEquals(dummyPcm, decoded.pcmData)
        assertEquals(1000L, decoded.durationMs)
        assertEquals(1.0, decoded.durationSeconds, 0.01)
    }

    @Test
    fun testParseTtsPayloadWithDataUri() {
        val testBytes = byteArrayOf(10, 20, 30, 40, 50, 60, 70, 80)
        val base64Str = Base64.getEncoder().encodeToString(testBytes)
        val dataUri = "data:audio/wav;base64,$base64Str"

        val parsed = TtsAudioHelper.parseTtsPayload(dataUri)
        assertNotNull(parsed)
        assertArrayEquals(testBytes, parsed)
    }

    @Test
    fun testParseTtsPayloadWithRawBase64() {
        val testBytes = byteArrayOf(1, 2, 3, 4, 5)
        val base64Str = Base64.getEncoder().encodeToString(testBytes)

        val parsed = TtsAudioHelper.parseTtsPayload(base64Str)
        assertNotNull(parsed)
        assertArrayEquals(testBytes, parsed)
    }

    @Test
    fun testParseTtsPayloadInvalid() {
        assertNull(TtsAudioHelper.parseTtsPayload(""))
        assertNull(TtsAudioHelper.parseTtsPayload("   "))
    }

    @Test
    fun testDecodeWavInvalidHeader() {
        val tooShort = ByteArray(20)
        assertNull(TtsAudioHelper.decodeWav(tooShort))

        val invalidMagic = ByteArray(50) { 0 }
        assertNull(TtsAudioHelper.decodeWav(invalidMagic))
    }

    @Test
    fun testDecodedWavDuration() {
        // 32000 bytes at 16000 Hz, 1 channel, 16-bit = 1.0 second = 1000 ms
        val wav16k = DecodedWav(
            pcmData = ByteArray(32000),
            sampleRate = 16000,
            channels = 1,
            bitsPerSample = 16,
        )
        assertEquals(1000L, wav16k.durationMs)
        assertEquals(1.0, wav16k.durationSeconds, 0.001)

        // 88200 bytes at 44100 Hz, 2 channels (stereo), 16-bit = 0.5 seconds = 500 ms
        val wavStereo = DecodedWav(
            pcmData = ByteArray(88200),
            sampleRate = 44100,
            channels = 2,
            bitsPerSample = 16,
        )
        assertEquals(500L, wavStereo.durationMs)
        assertEquals(0.5, wavStereo.durationSeconds, 0.001)
    }

    @Test
    fun testStreamingWavHeaderDecodesAndRepairs() {
        val pcm = ByteArray(3840) { (it % 200).toByte() }
        val wav = TtsAudioHelper.createWavHeader(pcm.size, sampleRate = 24000) + pcm
        for (at in intArrayOf(4, 5, 6, 7, 40, 41, 42, 43)) wav[at] = 0xFF.toByte()

        val decoded = TtsAudioHelper.decodeWav(wav)
        assertNotNull(decoded)
        assertEquals(24000, decoded!!.sampleRate)
        assertArrayEquals(pcm, decoded.pcmData)

        val patched = TtsAudioHelper.withConcreteWavSizes(wav)
        assertEquals(wav.size - 8, leInt(patched, 4))
        assertEquals(pcm.size, leInt(patched, 40))
        assertArrayEquals(pcm, TtsAudioHelper.decodeWav(patched)!!.pcmData)

        val concrete = TtsAudioHelper.createWavHeader(pcm.size, sampleRate = 24000) + pcm
        assertSame(concrete, TtsAudioHelper.withConcreteWavSizes(concrete))

        val payload = "data:audio/wav;base64," + Base64.getEncoder().encodeToString(wav)
        val decoder = StreamingBase64Decoder()
        val out = java.io.ByteArrayOutputStream()
        var index = 0
        while (index < payload.length) {
            val end = minOf(index + 5, payload.length)
            out.write(decoder.append(payload.substring(index, end)))
            index = end
        }
        out.write(decoder.finish())
        assertArrayEquals(wav, out.toByteArray())
    }

    @Test
    fun testStreamingBase64KeepsAShortRemainderUntilFinish() {
        val wav = ByteArray(44 + 2) { it.toByte() }
        val usable = wav.size - wav.size % 3
        val head = Base64.getEncoder().withoutPadding().encodeToString(wav.copyOf(usable))
        val tail = Base64.getEncoder().encodeToString(wav.copyOfRange(usable, wav.size))
        val decoder = StreamingBase64Decoder()
        val first = decoder.append("data:audio/wav;base64,")
        assertEquals(0, first.size)
        val mid = decoder.append(head)
        assertArrayEquals(wav.copyOf(usable), mid)
        val last = decoder.append(tail)
        assertArrayEquals(wav.copyOfRange(usable, wav.size), last)
        assertEquals(0, decoder.finish().size)
    }

    private fun leInt(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or
            ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or
            ((bytes[at + 3].toInt() and 0xFF) shl 24)

    @Test
    fun testTtsTelemetryMapping() {
        val audioBytes = 64000 // approx 2s at 16kHz
        val synthesisTimeMs = 500L
        val audioDurationSec = 2.0
        val rtf = (synthesisTimeMs / 1000.0) / audioDurationSec // 0.25x real-time (4x faster)

        val telemetry = PlaygroundTelemetry(
            ttftMs = 120L,
            tokPerSec = if (rtf > 0.0) 1.0 / rtf else 0.0,
            totalTokens = (audioBytes / 1024).coerceAtLeast(1),
            durationMs = synthesisTimeMs,
            peakRssMb = 85L,
            isRunning = false,
        )

        assertEquals(120L, telemetry.ttftMs)
        assertEquals(500L, telemetry.durationMs)
        assertEquals(4.0, telemetry.tokPerSec, 0.01)
        assertEquals(62, telemetry.totalTokens)
        assertEquals(85L, telemetry.peakRssMb)
        assertFalse(telemetry.isRunning)
    }
}
