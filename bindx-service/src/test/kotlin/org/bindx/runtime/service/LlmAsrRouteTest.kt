package org.bindx.runtime.service

import org.bindx.runtime.common.audio.AudioDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmAsrRouteTest {
    private fun dataUri(pcm: ShortArray, rate: Int): String =
        "data:audio/wav;base64," + java.util.Base64.getEncoder().encodeToString(
            AudioDecoder.wrapPcm16MonoWav(AudioDecoder.shortsToLeBytes(pcm), rate),
        )

    @Test
    fun sixteenKhzWavPassesThroughSampleForSample() {
        val pcm = ShortArray(16_000) { (it % 300).toShort() }
        val out = LlmAsrRoute.pcm16kMono(dataUri(pcm, 16_000))
        assertEquals(pcm.toList(), out.toList())
    }

    @Test
    fun otherRatesAreResampledTo16k() {
        val out = LlmAsrRoute.pcm16kMono(dataUri(ShortArray(48_000) { 1000 }, 48_000))
        assertTrue("${out.size}", out.size in 15_900..16_100)
    }

    @Test
    fun notAudioIsRefusedWithTheReason() {
        val e = assertThrows(IllegalArgumentException::class.java) { LlmAsrRoute.pcm16kMono("hello") }
        assertTrue(e.message!!.contains("data:audio/wav;base64"))
    }
}
