package org.bindx.runtime.service

import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.SpeechInTranscription
import org.bindx.core.TextGenerationParams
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
    fun longestAnswerReplacesTheDefaultAndThinkingStaysOff() {
        val pcm = ShortArray(1_600) { 0 }
        val incoming = InferenceRequest(
            requestId = "r",
            prompt = dataUri(pcm, 16_000),
            modality = Modality.STT,
            textParams = TextGenerationParams(maxTokens = 256, maxThoughtTokens = -1, thoughtTier = "high"),
            maxThoughtTokens = -1,
        )
        val out = LlmAsrRoute.request(incoming, "gemma")
        assertEquals(256, out.textParams?.maxTokens)
        assertEquals(0, out.textParams?.maxThoughtTokens)
        assertEquals(0, out.maxThoughtTokens)
        val untouched = LlmAsrRoute.request(incoming.copy(textParams = null, maxThoughtTokens = 0), "gemma")
        assertEquals(SpeechInTranscription.MAX_TOKENS, untouched.textParams?.maxTokens)
        assertEquals(0, untouched.maxThoughtTokens)
        val sampled = LlmAsrRoute.request(
            incoming.copy(textParams = TextGenerationParams(maxTokens = 256, topK = 40, topP = 0.95f, maxThoughtTokens = -1, thoughtTier = "high")),
            "gemma",
        )
        assertEquals(40, sampled.textParams?.topK)
        assertEquals(0.95f, sampled.textParams?.topP)
        assertEquals(0, sampled.textParams?.maxThoughtTokens)
        assertEquals(0, sampled.maxThoughtTokens)
    }

    @Test
    fun notAudioIsRefusedWithTheReason() {
        val e = assertThrows(IllegalArgumentException::class.java) { LlmAsrRoute.pcm16kMono("hello") }
        assertTrue(e.message!!.contains("data:audio/wav;base64"))
    }
}
