package org.bindx.audio.duplex

import kotlin.math.log10
import kotlin.math.sqrt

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
): Double {
    var sum = 0.0
    val count = minOf(n, buf.size)
    for (i in 0 until count) {
        val v = buf[i].toDouble()
        sum += v * v
    }
    return sqrt(sum / count.coerceAtLeast(1))
}

fun silencePadBytes(
    padMs: Int,
    sampleRate: Int = 16_000,
): ByteArray {
    val samples = (sampleRate * padMs / 1000).coerceAtLeast(0)
    return if (samples <= 0) ByteArray(0) else shortsToLeBytes(ShortArray(samples))
}

fun shortsToLeBytes(src: ShortArray): ByteArray {
    val out = ByteArray(src.size * 2)
    var j = 0
    for (s in src) {
        val v = s.toInt()
        out[j++] = (v and 0xff).toByte()
        out[j++] = ((v shr 8) and 0xff).toByte()
    }
    return out
}

fun leBytesToShorts(src: ByteArray): ShortArray {
    val out = ShortArray(src.size / 2)
    for (i in out.indices) {
        val low = src[i * 2].toInt() and 0xff
        val high = src[i * 2 + 1].toInt()
        out[i] = ((high shl 8) or low).toShort()
    }
    return out
}

fun isRiffWav(bytes: ByteArray): Boolean = bytes.size >= 12 &&
    bytes[0] == 'R'.code.toByte() &&
    bytes[1] == 'I'.code.toByte() &&
    bytes[2] == 'F'.code.toByte() &&
    bytes[3] == 'F'.code.toByte()

fun wrapPcm16MonoWav(
    pcm: ByteArray,
    sampleRate: Int = 16_000,
): ByteArray {
    val totalDataLen = pcm.size + 36
    val byteRate = sampleRate * 2
    val header = ByteArray(44)
    header[0] = 'R'.code.toByte()
    header[1] = 'I'.code.toByte()
    header[2] = 'F'.code.toByte()
    header[3] = 'F'.code.toByte()
    header[4] = (totalDataLen and 0xff).toByte()
    header[5] = ((totalDataLen shr 8) and 0xff).toByte()
    header[6] = ((totalDataLen shr 16) and 0xff).toByte()
    header[7] = ((totalDataLen shr 24) and 0xff).toByte()
    header[8] = 'W'.code.toByte()
    header[9] = 'A'.code.toByte()
    header[10] = 'V'.code.toByte()
    header[11] = 'E'.code.toByte()
    header[12] = 'f'.code.toByte()
    header[13] = 'm'.code.toByte()
    header[14] = 't'.code.toByte()
    header[15] = ' '.code.toByte()
    header[16] = 16
    header[17] = 0
    header[18] = 0
    header[19] = 0
    header[20] = 1
    header[21] = 0
    header[22] = 1
    header[23] = 0
    header[24] = (sampleRate and 0xff).toByte()
    header[25] = ((sampleRate shr 8) and 0xff).toByte()
    header[26] = ((sampleRate shr 16) and 0xff).toByte()
    header[27] = ((sampleRate shr 24) and 0xff).toByte()
    header[28] = (byteRate and 0xff).toByte()
    header[29] = ((byteRate shr 8) and 0xff).toByte()
    header[30] = ((byteRate shr 16) and 0xff).toByte()
    header[31] = ((byteRate shr 24) and 0xff).toByte()
    header[32] = 2
    header[33] = 0
    header[34] = 16
    header[35] = 0
    header[36] = 'd'.code.toByte()
    header[37] = 'a'.code.toByte()
    header[38] = 't'.code.toByte()
    header[39] = 'a'.code.toByte()
    header[40] = (pcm.size and 0xff).toByte()
    header[41] = ((pcm.size shr 8) and 0xff).toByte()
    header[42] = ((pcm.size shr 16) and 0xff).toByte()
    header[43] = ((pcm.size shr 24) and 0xff).toByte()
    return header + pcm
}

private fun leU32(wav: ByteArray, at: Int): Long =
    (wav[at].toLong() and 0xff) or
        ((wav[at + 1].toLong() and 0xff) shl 8) or
        ((wav[at + 2].toLong() and 0xff) shl 16) or
        ((wav[at + 3].toLong() and 0xff) shl 24)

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
fun concreteWavSizes(wav: ByteArray): ByteArray {
    if (wav.size < 44 || wav[0] != 'R'.code.toByte() || wav[8] != 'W'.code.toByte()) return wav
    var offset = 12
    while (offset + 8 <= wav.size) {
        val id = String(wav, offset, 4, Charsets.US_ASCII)
        val declared = leU32(wav, offset + 4)
        if (id == "data") {
            val remaining = wav.size - (offset + 8)
            if (declared == 0L || declared <= remaining.toLong()) return wav
            val out = wav.copyOf()
            writeLe32(out, 4, out.size - 8)
            writeLe32(out, offset + 4, remaining)
            return out
        }
        if (declared > Int.MAX_VALUE) return wav
        offset += 8 + declared.toInt()
    }
    return wav
}

private fun writeLe32(out: ByteArray, at: Int, value: Int) {
    out[at] = (value and 0xFF).toByte()
    out[at + 1] = ((value ushr 8) and 0xFF).toByte()
    out[at + 2] = ((value ushr 16) and 0xFF).toByte()
    out[at + 3] = ((value ushr 24) and 0xFF).toByte()
}

fun resamplePcm16Mono(
    pcm: ByteArray,
    fromRate: Int,
    toRate: Int = 16_000,
): ByteArray {
    if (fromRate == toRate || pcm.isEmpty()) return pcm
    if (fromRate <= 0 || toRate <= 0) return pcm
    val inSamples = pcm.size / 2
    val outSamples = (inSamples.toLong() * toRate / fromRate).toInt().coerceAtLeast(1)
    val out = ByteArray(outSamples * 2)
    for (i in 0 until outSamples) {
        val src = i.toDouble() * fromRate / toRate
        val i0 = src.toInt().coerceIn(0, inSamples - 1)
        val i1 = (i0 + 1).coerceAtMost(inSamples - 1)
        val frac = src - i0
        val s0 = (pcm[i0 * 2].toInt() and 0xff) or (pcm[i0 * 2 + 1].toInt() shl 8)
        val s1 = (pcm[i1 * 2].toInt() and 0xff) or (pcm[i1 * 2 + 1].toInt() shl 8)
        val s0s = s0.toShort().toInt()
        val s1s = s1.toShort().toInt()
        val mixed = (s0s + ((s1s - s0s) * frac)).toInt().coerceIn(-32768, 32767)
        out[i * 2] = (mixed and 0xff).toByte()
        out[i * 2 + 1] = ((mixed shr 8) and 0xff).toByte()
    }
    return out
}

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
