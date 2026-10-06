package org.bindx.chat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GemmaAudioChunkerTest {
    private fun pcm16Wav(samples: Int): ByteArray {
        val dataSize = samples * 2
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray())
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray())
        buffer.putInt(16)
        buffer.putShort(1) // PCM
        buffer.putShort(1) // mono
        buffer.putInt(16000)
        buffer.putInt(16000 * 2)
        buffer.putShort(2)
        buffer.putShort(16)
        buffer.put("data".toByteArray())
        buffer.putInt(dataSize)
        repeat(samples) { buffer.putShort(1000) }
        return buffer.array()
    }

    @Test
    fun shortClipStaysSingle() {
        val wav = pcm16Wav(16_000) // 1s
        assertFalse(GemmaAudioChunker.needsChunking(wav))
        val clips = GemmaAudioChunker.splitWavToClips(wav)
        assertEquals(1, clips.size)
        assertTrue(clips[0].isLast)
        assertEquals(750, clips[0].tokenBudget)
    }

    @Test
    fun longClipSplitsAt30s() {
        val wav = pcm16Wav(16_000 * 65) // 65s -> 3 clips (30+30+5)
        assertTrue(GemmaAudioChunker.needsChunking(wav))
        val clips = GemmaAudioChunker.splitWavToClips(wav)
        assertEquals(3, clips.size)
        assertEquals(0, clips[0].index)
        assertEquals(2, clips[2].index)
        assertTrue(clips[2].isLast)
        assertFalse(clips[0].isLast)
        assertEquals(GemmaAudioChunker.MAX_SAMPLES, clips[0].float32Pcm.size)
    }
}
