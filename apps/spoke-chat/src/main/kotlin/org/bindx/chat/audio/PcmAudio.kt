package org.bindx.chat.audio

/**
 * Shared PCM helpers for Spoke voice (ring buffer, RMS, LE bytes, WAV wrap).
 * Extracted from [AudioAssistant] for INFRA-03 — behavior unchanged.
 */
internal class PcmRingBuffer(
    private val capacitySamples: Int,
) {
    private val data = ShortArray(capacitySamples)
    private var writePos = 0
    private var size = 0

    fun clear() {
        writePos = 0
        size = 0
    }

    fun push(
        src: ShortArray,
        n: Int,
    ) {
        if (n <= 0 || capacitySamples <= 0) return
        var remaining = n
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

    fun bufferedMs(sampleRate: Int): Int {
        if (sampleRate <= 0) return 0
        return (size * 1000L / sampleRate).toInt()
    }
}

internal fun pcmRms(
    buf: ShortArray,
    n: Int,
): Double {
    var sum = 0.0
    for (i in 0 until n) {
        val v = buf[i].toDouble()
        sum += v * v
    }
    return kotlin.math.sqrt(sum / n.coerceAtLeast(1))
}

internal fun silencePadBytes(
    padMs: Int,
    sampleRate: Int = 16_000,
): ByteArray {
    val samples = (sampleRate * padMs / 1000).coerceAtLeast(0)
    return if (samples <= 0) ByteArray(0) else shortsToLeBytes(ShortArray(samples))
}

internal fun shortsToLeBytes(src: ShortArray): ByteArray {
    val out = ByteArray(src.size * 2)
    var j = 0
    for (s in src) {
        val v = s.toInt()
        out[j++] = (v and 0xff).toByte()
        out[j++] = ((v shr 8) and 0xff).toByte()
    }
    return out
}

internal fun isRiffWav(bytes: ByteArray): Boolean = bytes.size >= 12 &&
    bytes[0] == 'R'.code.toByte() &&
    bytes[1] == 'I'.code.toByte() &&
    bytes[2] == 'F'.code.toByte() &&
    bytes[3] == 'F'.code.toByte()

internal fun wrapPcm16MonoWav(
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
