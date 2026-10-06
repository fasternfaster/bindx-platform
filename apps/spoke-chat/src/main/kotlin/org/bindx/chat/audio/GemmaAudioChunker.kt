package org.bindx.chat.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Split long dictation WAV into sequential mono 16 kHz float32 clips of at most 30s
 * for Gemma-style audio tensor turns (SPOKE-07.14.1).
 */
object GemmaAudioChunker {
    const val SAMPLE_RATE = 16_000
    const val MAX_SECONDS = 30
    const val MAX_SAMPLES = SAMPLE_RATE * MAX_SECONDS
    /** Gemma 4 default unless the model file publishes its own budget. */
    const val TOKENS_PER_SECOND = 25
    const val TOKENS_PER_CLIP = TOKENS_PER_SECOND * MAX_SECONDS // 750

    const val KEEP_LISTENING_PROMPT =
        "You are receiving sequential audio clips of one utterance. " +
            "Keep listening and do not reply until the final clip is marked complete."

    data class Clip(
        val float32Pcm: FloatArray,
        val index: Int,
        val total: Int,
        val isLast: Boolean,
        val durationSec: Float,
        val tokenBudget: Int = TOKENS_PER_CLIP,
    )

    /**
     * Parse a 16-bit mono PCM WAV (or raw PCM16 LE) and split into <=30s float32 [-1,1] clips.
     */
    fun splitWavToClips(wavOrPcm: ByteArray, tokenBudgetPerClip: Int = TOKENS_PER_CLIP): List<Clip> {
        val pcm16 = extractPcm16Mono(wavOrPcm) ?: return emptyList()
        if (pcm16.isEmpty()) return emptyList()
        val floats = FloatArray(pcm16.size) { i -> pcm16[i] / 32768f }
        if (floats.size <= MAX_SAMPLES) {
            return listOf(
                Clip(
                    float32Pcm = floats,
                    index = 0,
                    total = 1,
                    isLast = true,
                    durationSec = floats.size.toFloat() / SAMPLE_RATE,
                    tokenBudget = tokenBudgetPerClip,
                ),
            )
        }
        val chunks = mutableListOf<Clip>()
        var offset = 0
        while (offset < floats.size) {
            val end = (offset + MAX_SAMPLES).coerceAtMost(floats.size)
            val slice = floats.copyOfRange(offset, end)
            chunks.add(
                Clip(
                    float32Pcm = slice,
                    index = chunks.size,
                    total = -1, // filled below
                    isLast = false,
                    durationSec = slice.size.toFloat() / SAMPLE_RATE,
                    tokenBudget = tokenBudgetPerClip,
                ),
            )
            offset = end
        }
        val total = chunks.size
        return chunks.mapIndexed { i, c ->
            c.copy(total = total, isLast = i == total - 1, index = i)
        }
    }

    fun needsChunking(wavOrPcm: ByteArray): Boolean {
        val pcm16 = extractPcm16Mono(wavOrPcm) ?: return false
        return pcm16.size > MAX_SAMPLES
    }

    fun extractPcm16Mono(bytes: ByteArray): ShortArray? {
        if (bytes.size < 44) return null
        val isWav = bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        val pcmBytes: ByteArray
        if (isWav) {
            // Find "data" chunk
            var i = 12
            var dataOffset = -1
            var dataSize = 0
            while (i + 8 <= bytes.size) {
                val id = String(bytes, i, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(bytes, i + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (id == "data") {
                    dataOffset = i + 8
                    dataSize = size.coerceAtMost(bytes.size - dataOffset)
                    break
                }
                i += 8 + size
                if (size % 2 == 1) i += 1
            }
            if (dataOffset < 0) return null
            pcmBytes = bytes.copyOfRange(dataOffset, dataOffset + dataSize)
        } else {
            pcmBytes = bytes
        }
        if (pcmBytes.size < 2) return null
        val samples = ShortArray(pcmBytes.size / 2)
        val buf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples.indices) {
            samples[s] = buf.short
        }
        return samples
    }
}
