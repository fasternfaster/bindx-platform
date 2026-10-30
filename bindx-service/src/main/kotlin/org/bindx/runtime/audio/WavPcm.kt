package org.bindx.runtime.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * Decode 16-bit **mono** PCM WAV (optionally a `data:audio/...;base64,` URI) to
 * float32 samples for whisper.cpp. Resamples to 16 kHz when needed. Stereo is rejected.
 */
object WavPcm {
    const val WHISPER_RATE = 16_000

    data class Pcm(
        val samples: FloatArray,
        val sampleRate: Int,
    )

    fun decodePrompt(prompt: String): Pcm? {
        val bytes = decodeBytes(prompt) ?: return null
        return decodeWav(bytes)?.let { pcm ->
            if (pcm.sampleRate == WHISPER_RATE) {
                pcm
            } else {
                Pcm(resampleTo(pcm.samples, pcm.sampleRate, WHISPER_RATE), WHISPER_RATE)
            }
        }
    }

    internal fun decodeBytes(prompt: String): ByteArray? {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("data:", ignoreCase = true)) {
            val comma = trimmed.indexOf(',')
            if (comma < 0) return null
            val meta = trimmed.substring(5, comma)
            if (!meta.contains("base64", ignoreCase = true)) return null
            return try {
                Base64.getDecoder().decode(trimmed.substring(comma + 1).replace("\\s".toRegex(), ""))
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        // Raw WAV bytes are not expected in the AIDL string; ignore.
        return null
    }

    internal fun decodeWav(bytes: ByteArray): Pcm? {
        if (bytes.size < 44) return null
        if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() || bytes[3] != 'F'.code.toByte()
        ) {
            return null
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var sampleRate = 0
        var channels = 0
        var bits = 0
        var dataOff = -1
        var dataLen = 0
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = buf.getInt(offset + 4)
            val body = offset + 8
            if (id == "fmt " && size >= 16 && body + 16 <= bytes.size) {
                channels = buf.getShort(body + 2).toInt() and 0xffff
                sampleRate = buf.getInt(body + 4)
                bits = buf.getShort(body + 14).toInt() and 0xffff
            } else if (id == "data") {
                dataOff = body
                dataLen = size.coerceAtMost(bytes.size - body)
                break
            }
            offset = body + size + (size and 1)
        }
        if (dataOff < 0 || sampleRate <= 0 || channels != 1 || bits != 16) return null
        if (dataLen < 2) return null
        val nFrames = dataLen / 2
        val samples = FloatArray(nFrames)
        var i = 0
        var p = dataOff
        while (i < nFrames) {
            samples[i] = buf.getShort(p) / 32768f
            p += 2
            i++
        }
        return Pcm(samples, sampleRate)
    }

    internal fun resampleTo(
        src: FloatArray,
        fromRate: Int,
        toRate: Int,
    ): FloatArray {
        if (fromRate == toRate || src.isEmpty()) return src
        val outLen = ((src.size.toLong() * toRate) / fromRate).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val ratio = fromRate.toDouble() / toRate
        for (i in out.indices) {
            val srcPos = i * ratio
            val i0 = srcPos.toInt().coerceIn(0, src.lastIndex)
            val i1 = (i0 + 1).coerceAtMost(src.lastIndex)
            val frac = (srcPos - i0).toFloat()
            out[i] = src[i0] * (1f - frac) + src[i1] * frac
        }
        return out
    }

    /**
     * Wrap raw PCM bytes with a standard 44-byte RIFF/WAVE header.
     * Shared by Piper TTS output and audit audio retention.
     */
    fun wrapPcmWithWavHeader(
        pcmData: ByteArray,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
    ): ByteArray {
        val totalDataLen = pcmData.size + 36
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val header = ByteArray(44)

        // RIFF header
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

        // fmt chunk
        header[12] = 'f'.code.toByte()
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
        header[16] = 16
        header[17] = 0
        header[18] = 0
        header[19] = 0 // 16 for PCM
        header[20] = 1
        header[21] = 0 // Linear PCM
        header[22] = channels.toByte()
        header[23] = 0
        header[24] = (sampleRate and 0xff).toByte()
        header[25] = ((sampleRate shr 8) and 0xff).toByte()
        header[26] = ((sampleRate shr 16) and 0xff).toByte()
        header[27] = ((sampleRate shr 24) and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte()
        header[29] = ((byteRate shr 8) and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte()
        header[31] = ((byteRate shr 24) and 0xff).toByte()
        header[32] = (channels * (bitsPerSample / 8)).toByte()
        header[33] = 0
        header[34] = bitsPerSample.toByte()
        header[35] = 0

        // data chunk
        header[36] = 'd'.code.toByte()
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte()
        header[40] = (pcmData.size and 0xff).toByte()
        header[41] = ((pcmData.size shr 8) and 0xff).toByte()
        header[42] = ((pcmData.size shr 16) and 0xff).toByte()
        header[43] = ((pcmData.size shr 24) and 0xff).toByte()

        return header + pcmData
    }

    /**
     * 44-byte RIFF header whose sizes are the streaming sentinel (`0xFFFFFFFF`).
     * A player can start on this header; the cache file rewrites the sizes once the PCM length is known.
     */
    fun openEndedWavHeader(
        sampleRate: Int,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ): ByteArray {
        val header = wrapPcmWithWavHeader(ByteArray(0), sampleRate, channels, bitsPerSample)
        for (i in 4..7) header[i] = 0xFF.toByte()
        for (i in 40..43) header[i] = 0xFF.toByte()
        return header
    }

    /** 44-byte RIFF header for [pcmBytes] of PCM. Does not copy the samples. */
    fun wavHeader(
        pcmBytes: Int,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
    ): ByteArray {
        val header = wrapPcmWithWavHeader(ByteArray(0), sampleRate, channels, bitsPerSample)
        val data = pcmBytes.coerceAtLeast(0)
        val total = data + 36
        fun put(at: Int, value: Int) {
            header[at] = (value and 0xff).toByte()
            header[at + 1] = ((value shr 8) and 0xff).toByte()
            header[at + 2] = ((value shr 16) and 0xff).toByte()
            header[at + 3] = ((value shr 24) and 0xff).toByte()
        }
        put(4, total)
        put(40, data)
        return header
    }
}
