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
}
