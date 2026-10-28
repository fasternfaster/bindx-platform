package org.bindx.chat.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.bindx.core.AudioMemoryHelper
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechInTranscriptionTest {
    @Test
    fun requestHasThinkingOffAndTheFixedPrompt() {
        val r = SpeechInTranscription.request("req-1", "gemma-4-E2B-it")
        assertEquals("Transcribe the audio verbatim. Output only the transcript.", r.prompt)
        assertEquals(SpeechInTranscription.PROMPT, r.prompt)
        assertEquals(0, r.maxThoughtTokens)
        assertEquals(0, r.textParams?.maxThoughtTokens)
        assertNull(r.systemPrompt)
    }

    @Test
    fun requestIsASilentThrowawayOnTheLinkedModel() {
        val r = SpeechInTranscription.request("req-1", "gemma-4-E2B_q4_0-it")
        assertTrue(r.silent)
        assertTrue(r.historyInPrompt)
        assertNull(r.sessionId)
        assertEquals(Modality.TEXT_LLM, r.modality)
        assertEquals("gemma-4-E2B_q4_0-it", r.preferredModelId)
        assertFalse(r.allowCloudFallback)
        assertEquals(SpeechInTranscription.MAX_TOKENS, r.textParams?.maxTokens)
    }

    @Test
    fun requestNeedsAModel() {
        assertThrows(IllegalArgumentException::class.java) { SpeechInTranscription.request("r", " ") }
    }

    @Test
    fun clipsSplitTheRecordingAt30Seconds() {
        val samples = AudioMemoryHelper.MAX_CLIP_SAMPLES + 16000
        val clips = SpeechInTranscription.clips(wav(samples))
        assertEquals(2, clips.size)
    }

    @Test
    fun transcriptIsNeverThePlaceholderOrBlank() {
        assertThrows(IllegalArgumentException::class.java) { SpeechInTranscription.transcript("  \n") }
        assertEquals("hello there", SpeechInTranscription.transcript(" hello there\n"))
        assertEquals("hi", SpeechInTranscription.transcript("<think></think>hi"))
    }

    @Test
    fun thoughtTextFailsInsteadOfPassingThrough() {
        assertThrows(IllegalStateException::class.java) {
            SpeechInTranscription.transcript("<think>the user wants</think>hi")
        }
        assertThrows(IllegalStateException::class.java) { SpeechInTranscription.transcript("<think>still going") }
    }

    @Test
    fun anOrphanCloseMarkerFails() {
        // The 19:25 GGUF shape: the reply opened with the foreign close tag the old prefill had planted.
        assertThrows(IllegalStateException::class.java) {
            SpeechInTranscription.transcript("</think>\nCan you understand what I am saying?")
        }
    }

    private fun wav(samples: Int): ByteArray {
        val data = samples * 2
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000)
            .putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(data)
        return b.array()
    }
}
