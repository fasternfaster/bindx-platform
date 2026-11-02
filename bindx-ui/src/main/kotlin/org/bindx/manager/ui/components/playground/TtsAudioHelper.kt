package org.bindx.manager.ui.components.playground

import java.util.Base64
import org.bindx.runtime.common.audio.WavCodec

data class DecodedWav(
    val pcmData: ByteArray,
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
) {
    val durationMs: Long
        get() = if (sampleRate > 0 && channels > 0 && bitsPerSample > 0) {
            ((pcmData.size.toDouble() / (sampleRate * channels * (bitsPerSample / 8))) * 1000).toLong()
        } else {
            0L
        }

    val durationSeconds: Double
        get() = durationMs / 1000.0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as DecodedWav
        return pcmData.contentEquals(other.pcmData) &&
            sampleRate == other.sampleRate &&
            channels == other.channels &&
            bitsPerSample == other.bitsPerSample
    }

    override fun hashCode(): Int {
        var result = pcmData.contentHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + channels
        result = 31 * result + bitsPerSample
        return result
    }
}

object TtsAudioHelper {

    fun parseTtsPayload(rawPayload: String): ByteArray? {
        if (rawPayload.isBlank()) return null
        val clean = if (rawPayload.contains("base64,")) {
            rawPayload.substringAfter("base64,").trim()
        } else {
            rawPayload.trim()
        }
        return try {
            Base64.getDecoder().decode(clean)
        } catch (_: Throwable) {
            try {
                android.util.Base64.decode(clean, android.util.Base64.DEFAULT)
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun decodeWav(wav: ByteArray): DecodedWav? {
        if (wav.size < 44) return null
        // RIFF header
        if (wav[0] != 'R'.code.toByte() ||
            wav[1] != 'I'.code.toByte() ||
            wav[2] != 'F'.code.toByte() ||
            wav[3] != 'F'.code.toByte()
        ) {
            return null
        }
        // WAVE identifier
        if (wav[8] != 'W'.code.toByte() ||
            wav[9] != 'A'.code.toByte() ||
            wav[10] != 'V'.code.toByte() ||
            wav[11] != 'E'.code.toByte()
        ) {
            return null
        }

        var offset = 12
        var sampleRate = 22050
        var channels = 1
        var bitsPerSample = 16
        var dataOffset = -1
        var dataSize = 0

        while (offset + 8 <= wav.size) {
            val chunkId = String(wav, offset, 4, Charsets.US_ASCII)
            val declared = leU32(wav, offset + 4)
            offset += 8

            when (chunkId) {
                "fmt " -> {
                    if (declared >= 16 && offset + 16 <= wav.size) {
                        channels = (wav[offset + 2].toInt() and 0xFF) or
                            ((wav[offset + 3].toInt() and 0xFF) shl 8)
                        sampleRate = (wav[offset + 4].toInt() and 0xFF) or
                            ((wav[offset + 5].toInt() and 0xFF) shl 8) or
                            ((wav[offset + 6].toInt() and 0xFF) shl 16) or
                            ((wav[offset + 7].toInt() and 0xFF) shl 24)
                        bitsPerSample = (wav[offset + 14].toInt() and 0xFF) or
                            ((wav[offset + 15].toInt() and 0xFF) shl 8)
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

        if (dataOffset < 0 || dataSize <= 0) {
            // Fallback: strip a standard 44-byte header only when no data chunk was tagged.
            // A declared size of 0 stays empty. A size past the buffer (including the
            // streaming UINT32_MAX sentinel) is already clamped to the bytes on hand.
            if (dataOffset < 0 && wav.size > 44) {
                val fallbackData = wav.copyOfRange(44, wav.size)
                return DecodedWav(fallbackData, sampleRate, channels, bitsPerSample)
            }
            return null
        }

        val pcm = wav.copyOfRange(dataOffset, dataOffset + dataSize)
        return DecodedWav(pcm, sampleRate, channels, bitsPerSample)
    }

    fun createWavHeader(pcmSize: Int, sampleRate: Int = 22050, channels: Int = 1, bitsPerSample: Int = 16): ByteArray =
        WavCodec.createWavHeader(pcmSize, sampleRate, channels, bitsPerSample)

    /**
     * Rewrites a streamed WAV whose data-chunk size is the unknown-length sentinel, or any
     * declared size larger than the bytes actually present. A file whose declared size already
     * fits is returned unchanged.
     */
    fun withConcreteWavSizes(wav: ByteArray): ByteArray = WavCodec.concreteWavSizes(wav)

    private fun leU32(wav: ByteArray, at: Int): Long = WavCodec.readLeU32(wav, at)
}

/**
 * Decodes a `data:audio/wav;base64,` token stream as the bytes arrive.
 * Complete base64 quartets are returned immediately. [finish] decodes a short tail.
 */
class StreamingBase64Decoder {
    private val pending = StringBuilder()
    private var inBody = false

    fun append(token: String): ByteArray {
        if (token.isEmpty()) return ByteArray(0)
        pending.append(token)
        if (!inBody) {
            val marker = "base64,"
            val idx = pending.indexOf(marker)
            if (idx >= 0) {
                val rest = pending.substring(idx + marker.length)
                pending.clear()
                pending.append(rest)
                inBody = true
            } else if (!"data:".startsWith(pending.toString()) && !pending.startsWith("data:")) {
                inBody = true
            } else {
                return ByteArray(0)
            }
        }
        return take(finish = false)
    }

    fun finish(): ByteArray = take(finish = true)

    private fun take(finish: Boolean): ByteArray {
        val text = buildString(pending.length) {
            for (c in pending) if (!c.isWhitespace()) append(c)
        }
        val keep = if (finish) text.length else text.length - text.length % 4
        pending.clear()
        if (!finish && keep < text.length) pending.append(text.substring(keep))
        if (keep <= 0) return ByteArray(0)
        return try {
            Base64.getDecoder().decode(text.substring(0, keep))
        } catch (_: IllegalArgumentException) {
            ByteArray(0)
        }
    }
}
