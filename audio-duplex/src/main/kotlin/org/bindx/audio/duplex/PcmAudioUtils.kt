package org.bindx.audio.duplex

import kotlin.math.log10
import kotlin.math.sqrt
import org.bindx.runtime.common.audio.WavCodec

/**
 * Shared PCM helpers for VoIP full-duplex audio and barge-in.
 * Handles ring buffers, RMS, LE byte conversion, and WAV header encoding/decoding.
 */
class PcmRingBuffer(
    val capacitySamples: Int,
) {
    private val data = ShortArray(capacitySamples)
    private var writePos = 0
    private var size = 0

    val currentSize: Int
        get() = size

    fun clear() {
        writePos = 0
        size = 0
    }

    fun push(
        src: ShortArray,
        n: Int = src.size,
    ) {
        if (n <= 0 || capacitySamples <= 0) return
        var remaining = minOf(n, src.size)
        var srcOff = 0
        while (remaining > 0) {
            val chunk = minOf(remaining, capacitySamples - writePos)
            System.arraycopy(src, srcOff, data, writePos, chunk)
            writePos = (writePos + chunk) % capacitySamples
            srcOff += chunk
            remaining -= chunk
            size = minOf(capacitySamples, size + chunk)
        }
    }

    fun snapshot(): ShortArray {
        if (size == 0) return ShortArray(0)
        val out = ShortArray(size)
        val start = if (size == capacitySamples) writePos else 0
        val first = minOf(size, capacitySamples - start)
        System.arraycopy(data, start, out, 0, first)
        if (first < size) {
            System.arraycopy(data, 0, out, first, size - first)
        }
        return out
    }

    fun bufferedMs(sampleRate: Int = 16_000): Int {
        if (sampleRate <= 0) return 0
        return (size * 1000L / sampleRate).toInt()
    }
}

fun pcmRms(
    buf: ShortArray,
    n: Int = buf.size,
): Double = WavCodec.pcmRms(buf, n)

fun silencePadBytes(
    padMs: Int,
    sampleRate: Int = 16_000,
): ByteArray {
    val samples = (sampleRate * padMs / 1000).coerceAtLeast(0)
    return if (samples <= 0) ByteArray(0) else shortsToLeBytes(ShortArray(samples))
}

fun shortsToLeBytes(src: ShortArray): ByteArray = WavCodec.shortsToLeBytes(src)

fun leBytesToShorts(src: ByteArray): ShortArray = WavCodec.leBytesToShorts(src)

fun isRiffWav(bytes: ByteArray): Boolean = bytes.size >= 12 &&
    bytes[0] == 'R'.code.toByte() &&
    bytes[1] == 'I'.code.toByte() &&
    bytes[2] == 'F'.code.toByte() &&
    bytes[3] == 'F'.code.toByte()

fun wrapPcm16MonoWav(
    pcm: ByteArray,
    sampleRate: Int = 16_000,
): ByteArray = WavCodec.createWavHeader(pcm.size, sampleRate, 1, 16) + pcm

private fun leU32(wav: ByteArray, at: Int): Long = WavCodec.readLeU32(wav, at)

fun decodeWavPcm16Mono(wav: ByteArray): Pair<ByteArray, Int>? {
    if (wav.size < 44) return null
    if (wav[0] != 'R'.code.toByte() || wav[1] != 'I'.code.toByte()) return null
    var offset = 12
    var sampleRate = 16_000
    var dataOffset = -1
    var dataSize = 0
    while (offset + 8 <= wav.size) {
        val id = String(wav, offset, 4, Charsets.US_ASCII)
        val declared = leU32(wav, offset + 4)
        offset += 8
        when (id) {
            "fmt " -> {
                if (declared >= 16 && offset + 16 <= wav.size) {
                    sampleRate = (wav[offset + 4].toInt() and 0xff) or
                        ((wav[offset + 5].toInt() and 0xff) shl 8) or
                        ((wav[offset + 6].toInt() and 0xff) shl 16) or
                        ((wav[offset + 7].toInt() and 0xff) shl 24)
                }
            }

            "data" -> {
                dataOffset = offset
                val remaining = wav.size - offset
                dataSize = when {
                    declared == 0L -> 0
                    declared > remaining -> remaining
                    else -> declared.toInt()
                }
                break
            }
        }
        if (declared > Int.MAX_VALUE) break
        offset += declared.toInt()
    }
    if (dataOffset < 0 || dataSize <= 0) return null
    return wav.copyOfRange(dataOffset, dataOffset + dataSize) to sampleRate
}

/**
 * Rewrites a streamed WAV whose data-chunk size is still the unknown-length sentinel,
 * or any declared size larger than the bytes on hand. A header that already fits is
 * returned as the same instance. MediaPlayer will not play a data size of 0xFFFFFFFF.
 */
fun concreteWavSizes(wav: ByteArray): ByteArray = WavCodec.concreteWavSizes(wav)

fun resamplePcm16Mono(
    pcm: ByteArray,
    fromRate: Int,
    toRate: Int = 16_000,
): ByteArray = WavCodec.resamplePcm16Mono(pcm, fromRate, toRate)

fun rmsDb(samples: ShortArray): Double {
    if (samples.isEmpty()) return -120.0
    var acc = 0.0
    for (s in samples) {
        val v = s.toDouble()
        acc += v * v
    }
    val rms = sqrt(acc / samples.size)
    if (rms < 1e-6) return -120.0
    return 20.0 * log10(rms / 32768.0)
}
