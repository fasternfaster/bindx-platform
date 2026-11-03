package org.bindx.runtime.common.audio

import kotlin.math.sqrt

/**
 * One home for the PCM16 / RIFF WAV byte helpers used by audio-duplex, [AudioDecoder],
 * the Manager TTS helpers and the service WavPcm (Sprint 26 D8).
 */
object WavCodec {

    /** 44-byte PCM RIFF/WAVE header for [pcmSize] bytes of PCM. */
    fun createWavHeader(pcmSize: Int, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val header = ByteArray(44)
        val totalDataLen = pcmSize + 36
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        header[0] = 'R'.code.toByte()
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        writeLe32(header, 4, totalDataLen)
        header[8] = 'W'.code.toByte()
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte()
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
        header[16] = 16 // Subchunk1Size for PCM
        header[20] = 1 // AudioFormat: 1 = PCM
        header[22] = channels.toByte()
        writeLe32(header, 24, sampleRate)
        writeLe32(header, 28, byteRate)
        header[32] = (channels * (bitsPerSample / 8)).toByte() // BlockAlign
        header[34] = bitsPerSample.toByte()
        header[36] = 'd'.code.toByte()
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte()
        writeLe32(header, 40, pcmSize)
        return header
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
            val declared = readLeU32(wav, offset + 4)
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

    /** Unsigned little-endian 32-bit value at [at]. */
    fun readLeU32(bytes: ByteArray, at: Int): Long = (bytes[at].toLong() and 0xff) or
        ((bytes[at + 1].toLong() and 0xff) shl 8) or
        ((bytes[at + 2].toLong() and 0xff) shl 16) or
        ((bytes[at + 3].toLong() and 0xff) shl 24)

    private fun writeLe32(out: ByteArray, at: Int, value: Int) {
        out[at] = (value and 0xFF).toByte()
        out[at + 1] = ((value ushr 8) and 0xFF).toByte()
        out[at + 2] = ((value ushr 16) and 0xFF).toByte()
        out[at + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    /** Linear-interpolation resample of mono PCM16 LE bytes. */
    fun resamplePcm16Mono(pcm: ByteArray, fromRate: Int, toRate: Int): ByteArray {
        if (fromRate == toRate || pcm.isEmpty() || fromRate <= 0 || toRate <= 0) return pcm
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

    fun pcmRms(buf: ShortArray, n: Int = buf.size): Double {
        var sum = 0.0
        val count = minOf(n, buf.size)
        for (i in 0 until count) {
            val v = buf[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / count.coerceAtLeast(1))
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
}

/**
 * Holds a trailing odd PCM byte so every chunk written to an AudioTrack is a whole 16-bit sample.
 * [finish] pads a leftover byte with 0.
 */
class Pcm16OddTail {
    private var odd = ByteArray(0)

    /** Even PCM to write, or null when this chunk added no complete sample. */
    fun push(pcm: ByteArray): ByteArray? {
        if (pcm.isEmpty() && odd.isEmpty()) return null
        val merged = if (odd.isEmpty()) pcm else odd + pcm
        val even = merged.size - merged.size % 2
        odd = if (even == merged.size) ByteArray(0) else byteArrayOf(merged[merged.size - 1])
        return if (even > 0) merged.copyOfRange(0, even) else null
    }

    /** One zero-padded sample when a byte was left over, otherwise null. */
    fun finish(): ByteArray? {
        if (odd.size != 1) return null
        val pad = byteArrayOf(odd[0], 0)
        odd = ByteArray(0)
        return pad
    }
}
