package org.bindx.manager.marketplace

/**
 * Section names from a `.litertlm` header. The file starts with `LITERTLM`, a version,
 * and the end offset of a FlatBuffer section table. Each TFLite section stores `model_type`
 * as one of these strings. An optional `litertlm_manifest.json` repeats the same table and
 * is not required.
 *
 * The names are the ones `schema/model_info/model_info.cc` uses to classify a section.
 */
internal data class LitertSections(
    val text: Boolean,
    val vision: Boolean,
    val audio: Boolean,
    val video: Boolean,
)

internal object LitertLmHeader {
    private val TEXT = listOf(
        "tf_lite_prefill_decode_hw",
        "tf_lite_prefill_decode",
        "tf_lite_artisan_text_decoder",
        "tf_lite_text_encoder",
        "tf_lite_embedder",
        "tf_lite_prefill",
        "tf_lite_decode",
    )
    private const val VISION = "tf_lite_vision_encoder"
    private const val AUDIO_HW = "tf_lite_audio_encoder_hw"
    private const val AUDIO = "tf_lite_audio_encoder"
    private const val VIDEO = "tf_lite_video_encoder"

    /**
     * Null when [bytes] is not a version-1 header, the header does not fit in [bytes],
     * or none of the known section names are present. A null result keeps the pipeline tags.
     */
    fun parse(bytes: ByteArray): LitertSections? {
        if (bytes.size < 32) return null
        if (!isMagic(bytes)) return null
        val major = u32(bytes, 8) ?: return null
        if (major != 1L) return null
        val end = u64(bytes, 24) ?: return null
        if (end < 32L || end > bytes.size.toLong()) return null
        val limit = end.toInt()
        val text = TEXT.any { containsToken(bytes, 32, limit, it) }
        val vision = containsToken(bytes, 32, limit, VISION)
        val audio = containsToken(bytes, 32, limit, AUDIO_HW) || containsToken(bytes, 32, limit, AUDIO)
        val video = containsToken(bytes, 32, limit, VIDEO)
        if (!text && !vision && !audio && !video) return null
        return LitertSections(text, vision, audio, video)
    }

    private fun isMagic(bytes: ByteArray): Boolean {
        val magic = "LITERTLM".encodeToByteArray()
        for (i in magic.indices) {
            if (bytes[i] != magic[i]) return false
        }
        return true
    }

    private fun containsToken(bytes: ByteArray, start: Int, end: Int, token: String): Boolean {
        val needle = token.encodeToByteArray()
        val last = end - needle.size
        var i = start
        while (i <= last) {
            if (equalsIgnoreCase(bytes, i, needle) && bounded(bytes, end, i, needle.size)) return true
            i++
        }
        return false
    }

    private fun equalsIgnoreCase(bytes: ByteArray, at: Int, needle: ByteArray): Boolean {
        for (n in needle.indices) {
            val found = bytes[at + n].toInt() and 0xFF
            val want = needle[n].toInt() and 0xFF
            val folded = if (found in 'A'.code..'Z'.code) found + 32 else found
            if (folded != want) return false
        }
        return true
    }

    /** A longer name such as `tf_lite_audio_encoder_hw` is its own token, not `tf_lite_audio_encoder`. */
    private fun bounded(bytes: ByteArray, end: Int, at: Int, length: Int): Boolean {
        val before = at == 0 || !isIdent(bytes[at - 1])
        val afterAt = at + length
        val after = afterAt >= end || !isIdent(bytes[afterAt])
        return before && after
    }

    private fun isIdent(b: Byte): Boolean {
        val c = b.toInt() and 0xFF
        return c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c == '_'.code
    }

    private fun u32(bytes: ByteArray, at: Int): Long? {
        if (at + 4 > bytes.size) return null
        val b0 = bytes[at].toLong() and 0xFF
        val b1 = bytes[at + 1].toLong() and 0xFF
        val b2 = bytes[at + 2].toLong() and 0xFF
        val b3 = bytes[at + 3].toLong() and 0xFF
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun u64(bytes: ByteArray, at: Int): Long? {
        val lo = u32(bytes, at) ?: return null
        val hi = u32(bytes, at + 4) ?: return null
        return (hi shl 32) or lo
    }
}
