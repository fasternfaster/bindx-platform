package org.bindx.audio.duplex

import java.util.Base64

/**
 * Decodes a `data:audio/wav;base64,` token stream as the bytes arrive.
 * Complete base64 quartets are returned immediately. [finish] pads a 2- or 3-character tail
 * so the last samples of a NO_PADDING stream are not dropped.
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
        val body = if (finish) padTail(text) else text
        val keep = if (finish) body.length else body.length - body.length % 4
        pending.clear()
        if (!finish && keep < body.length) pending.append(body.substring(keep))
        if (keep <= 0) return ByteArray(0)
        return try {
            Base64.getDecoder().decode(body.substring(0, keep))
        } catch (_: IllegalArgumentException) {
            ByteArray(0)
        }
    }

    private fun padTail(text: String): String = when (text.length % 4) {
        2 -> text + "=="
        3 -> text + "="
        else -> text
    }
}

/**
 * Strips the 44-byte RIFF header from one hub TTS response and forwards PCM16.
 * Each response has its own header, so each request gets a new extractor.
 * A later [push] is PCM and is returned as-is. A non-RIFF stream yields nothing.
 */
class WavPcmExtractor {
    private val header = java.io.ByteArrayOutputStream()
    private var ready = false
    private var failed = false
    var sampleRate: Int = 0
        private set

    fun push(chunk: ByteArray): ByteArray {
        if (chunk.isEmpty() || failed) return ByteArray(0)
        if (ready) return chunk
        header.write(chunk)
        val all = header.toByteArray()
        if (all.size < 44) return ByteArray(0)
        if (all[0] != 'R'.code.toByte() || all[1] != 'I'.code.toByte() ||
            all[2] != 'F'.code.toByte() || all[3] != 'F'.code.toByte()
        ) {
            failed = true
            header.reset()
            return ByteArray(0)
        }
        val rate = (all[24].toInt() and 0xFF) or
            ((all[25].toInt() and 0xFF) shl 8) or
            ((all[26].toInt() and 0xFF) shl 16) or
            ((all[27].toInt() and 0xFF) shl 24)
        if (rate <= 0) {
            failed = true
            header.reset()
            return ByteArray(0)
        }
        sampleRate = rate
        ready = true
        header.reset()
        return if (all.size == 44) ByteArray(0) else all.copyOfRange(44, all.size)
    }
}
