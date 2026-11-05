package org.bindx.runtime.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One speech-in clip of a text turn, as the worker maps it from its audio region.
 * [samples] is a direct buffer of [sampleCount] little-endian float32 samples, 16 kHz mono, at most 30 s.
 * A turn carries these in the order the user recorded them.
 */
class AudioClip(
    val samples: ByteBuffer,
    val sampleCount: Int,
) {
    init {
        require(samples.isDirect) { "Audio clip samples must be a direct buffer." }
        require(sampleCount > 0) { "Audio clip is empty." }
        require(samples.remaining() == sampleCount * 4) {
            "Audio clip holds ${samples.remaining()} bytes for $sampleCount float32 samples."
        }
    }

    val durationMs: Long get() = sampleCount * 1000L / SAMPLE_RATE

    fun toFloatArray(): FloatArray {
        val out = FloatArray(sampleCount)
        samples.duplicate().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
        return out
    }

    /** The clip as a whole 16 kHz mono PCM16 WAV file, for engines that take an audio file. */
    fun toWav(): ByteArray = org.bindx.core.AudioMemoryHelper.toWavPcm16(toFloatArray())

    companion object {
        const val SAMPLE_RATE = 16_000
    }
}
