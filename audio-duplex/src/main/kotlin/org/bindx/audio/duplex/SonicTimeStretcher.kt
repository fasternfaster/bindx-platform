package org.bindx.audio.duplex

import kotlin.math.abs

/**
 * Thread-safe, utterance-scoped wrapper around native `libsonic` (`sonicStream`) for
 * pitch-preserving WSOLA time-stretching of 16-bit little-endian PCM frames.
 *
 * Supports live [setSpeed] updates mid-utterance without resetting WSOLA phase.
 */
class SonicTimeStretcher(
    sampleRate: Int,
    numChannels: Int = 1,
    speed: Float,
) : AutoCloseable {

    private val lock = Any()

    @Volatile
    private var handle: Long

    init {
        ensureLoaded()
        val clamped = clampSpeed(speed)
        handle = nativeCreate(sampleRate, numChannels, clamped)
        check(handle != 0L) { "Failed to create sonicStream(sampleRate=$sampleRate, channels=$numChannels, speed=$clamped)" }
    }

    fun setSpeed(speed: Float) {
        val clamped = clampSpeed(speed)
        synchronized(lock) {
            val h = handle
            if (h != 0L) nativeSetSpeed(h, clamped)
        }
    }

    fun writePcm16(pcm: ByteArray): ByteArray {
        if (pcm.isEmpty()) return ByteArray(0)
        synchronized(lock) {
            val h = handle
            if (h == 0L) return ByteArray(0)
            return nativeWriteAndRead(h, pcm)
        }
    }

    fun flushPcm16(): ByteArray {
        synchronized(lock) {
            val h = handle
            if (h == 0L) return ByteArray(0)
            return nativeFlush(h)
        }
    }

    override fun close() {
        synchronized(lock) {
            val h = handle
            if (h != 0L) {
                handle = 0L
                nativeDestroy(h)
            }
        }
    }

    companion object {
        @Volatile
        private var loaded = false

        fun clampSpeed(speed: Float): Float =
            if (speed.isFinite()) speed.coerceIn(0.5f, 2.0f) else 1.0f

        fun isBypassed(speed: Float): Boolean = !speed.isFinite() || abs(speed - 1.0f) < 0.005f

        private fun ensureLoaded() {
            if (loaded) return
            synchronized(this) {
                if (!loaded) {
                    System.loadLibrary("bindx_sonic")
                    loaded = true
                }
            }
        }

        @JvmStatic
        private external fun nativeCreate(sampleRate: Int, numChannels: Int, speed: Float): Long

        @JvmStatic
        private external fun nativeSetSpeed(handle: Long, speed: Float)

        @JvmStatic
        private external fun nativeWriteAndRead(handle: Long, pcmBytes: ByteArray): ByteArray

        @JvmStatic
        private external fun nativeFlush(handle: Long): ByteArray

        @JvmStatic
        private external fun nativeDestroy(handle: Long)
    }
}
