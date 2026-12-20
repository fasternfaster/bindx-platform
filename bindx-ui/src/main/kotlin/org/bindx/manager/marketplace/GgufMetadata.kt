package org.bindx.manager.marketplace

import org.bindx.runtime.common.ui.ModalityTags

/**
 * Encoder flags from an mmproj GGUF header, and video from a chat template.
 * The bools are the keys llama.cpp writes: a missing key means that encoder is absent.
 */
internal data class ProjectorHeader(
    val vision: Boolean,
    val audio: Boolean,
    val genAudio: Boolean,
)

/** `general.architecture` and `general.type` from a weight GGUF. The rest of the metadata may be unread. */
internal data class ModelHeader(
    val architecture: String,
    val type: String,
)

/**
 * What a GGUF header says about the live-list RAM bound.
 * [TEXT_MODEL] is `general.type` = `model` and a text architecture this runtime opens.
 * [OTHER] is a header that finished, or that already cannot be that file.
 * [UNKNOWN] is a file that was not read far enough to decide.
 */
internal enum class WeightKind {
    TEXT_MODEL,
    OTHER,
    UNKNOWN,
}

/**
 * A decided GGUF header.
 * [unsupportedArchitecture] is set when [architecture] is not one this runtime opens and the
 * file is a model, or its type has not been read yet.
 */
internal data class WeightClass(
    val kind: WeightKind,
    val architecture: String = "",
    val unsupportedArchitecture: Boolean = false,
    val ramEstimateBytes: Long = 0L,
)

internal object GgufMetadata {
    private const val GGUF_MAGIC = 0x46554747
    private const val MAX_KV = 4096
    private const val MAX_STRING = 1_048_576
    private const val MAX_ARRAY = 1_000_000L
    private val VIDEO_CONTENT = Regex(
        """==\s*["']video["']|<\|\s*video(?:_pad)?\s*\|>""",
        RegexOption.IGNORE_CASE,
    )

    /** True when the template names a video content type or a video placeholder token. */
    fun seesVideo(chatTemplate: String): Boolean = VIDEO_CONTENT.containsMatchIn(chatTemplate)

    /**
     * Modalities for a result card and Model Details.
     * A parsed mmproj wins for vision, speech-in, and speech-out. A parsed weight header sets text.
     * Otherwise a parsed `.litertlm` header replaces [fallback].
     * When neither file can be read, [fallback] stays and a video template adds VIDEO.
     * A read mmproj adds VIDEO only when it has a vision encoder. LFM3-Audio shares the
     * family template, which names video, and its projector does not.
     */
    fun fileModalities(
        weightPath: String,
        header: ProjectorHeader?,
        chatTemplate: String?,
        litert: LitertSections?,
        fallback: List<String>,
        model: ModelHeader? = null,
    ): List<String> {
        if (header != null) return detailModalities(weightPath, header, chatTemplate, fallback, model)
        if (litert != null) {
            val tags = mutableListOf<String>()
            if (litert.text) tags += "TEXT_LLM"
            if (litert.vision) tags += "VISION"
            val video = litert.video || (litert.vision && !chatTemplate.isNullOrEmpty() && seesVideo(chatTemplate))
            if (video) tags += "VIDEO"
            if (litert.audio) tags += "STT"
            return ordered(tags)
        }
        return detailModalities(weightPath, null, chatTemplate, fallback, model)
    }

    /**
     * True when the weight header is the language-model file (`general.type` = `model`) and
     * [ModelHeader.architecture] is one this runtime opens as a text model.
     */
    fun isTextModel(header: ModelHeader?): Boolean {
        if (header == null) return false
        if (!header.type.equals("model", ignoreCase = true)) return false
        return ModalityCompatibility.isTextArchitecture(header.architecture)
    }

    /**
     * Modalities from an mmproj header. [header] null keeps [fallback], and a video template adds VIDEO.
     * A parsed mmproj replaces the fallback for the encoder bools. Text comes from [model].
     * When [model] was not read, a parsed mmproj still treats a non-projector weight as text.
     * Video frames use the vision encoder, so a parsed projector without one does not gain VIDEO
     * from a shared chat template.
     */
    fun detailModalities(
        weightPath: String,
        header: ProjectorHeader?,
        chatTemplate: String?,
        fallback: List<String>,
        model: ModelHeader? = null,
    ): List<String> {
        val templateSaysVideo = !chatTemplate.isNullOrEmpty() && seesVideo(chatTemplate)
        val text = weightIsText(weightPath, header, model)
        if (header == null) {
            val tags = fallback.toMutableList()
            if (templateSaysVideo && "VISION" in fallback) tags += "VIDEO"
            if (text) tags += "TEXT_LLM"
            return ordered(tags)
        }
        val tags = mutableListOf<String>()
        if (text) tags += "TEXT_LLM"
        if (header.vision) tags += "VISION"
        if (header.vision && templateSaysVideo) tags += "VIDEO"
        if (header.audio) tags += "STT"
        if (header.genAudio) tags += "TTS"
        return ordered(tags)
    }

    /** A read weight header decides text. An unread header keeps the non-projector weight as text. */
    private fun weightIsText(weightPath: String, header: ProjectorHeader?, model: ModelHeader?): Boolean {
        if (model != null) return isTextModel(model)
        return header != null && !isMmprojPath(weightPath)
    }

    /**
     * Reads one GGUF metadata section. Returns null when the bytes are not a clip mmproj
     * or when the metadata does not fit in [bytes].
     */
    fun parse(bytes: ByteArray): ProjectorHeader? = try {
        parseHeader(bytes)
    } catch (_: End) {
        null
    }

    /**
     * Reads `general.architecture` and `general.type`. Returns null until both keys have been seen.
     * Stops once they have, so a vocabulary that does not fit in [bytes] still yields a header.
     */
    fun parseModel(bytes: ByteArray): ModelHeader? = try {
        parseModelHeader(bytes)
    } catch (_: End) {
        null
    }

    /**
     * Class for the live-list RAM bound. Stops once the header cannot be a text model,
     * or once it is one, so a vocabulary array that does not fit in [bytes] is still decided.
     * A file with no tensors is [WeightKind.OTHER]. A short read that has not decided is [WeightKind.UNKNOWN].
     */
    fun classifyWeight(bytes: ByteArray): WeightKind = inspectWeight(bytes).kind

    /** Same read as [classifyWeight], keeping the architecture when the file is not a text model. */
    fun inspectWeight(bytes: ByteArray): WeightClass {
        if (bytes.isEmpty()) return WeightClass(WeightKind.UNKNOWN)
        val cursor = Cursor(bytes)
        val magic = cursor.u32() ?: return WeightClass(WeightKind.UNKNOWN)
        if (magic.toInt() != GGUF_MAGIC) return WeightClass(WeightKind.UNKNOWN)
        val version = cursor.u32() ?: return WeightClass(WeightKind.UNKNOWN)
        if (version < 2L || version > 3L) return WeightClass(WeightKind.UNKNOWN)
        val tensorCount = cursor.u64() ?: return WeightClass(WeightKind.UNKNOWN)
        if (tensorCount < 0L) return WeightClass(WeightKind.UNKNOWN)
        if (tensorCount == 0L) return WeightClass(WeightKind.OTHER)
        val kvCount = cursor.u64() ?: return WeightClass(WeightKind.UNKNOWN)
        if (kvCount < 0L || kvCount > MAX_KV) return WeightClass(WeightKind.UNKNOWN)

        var architecture: String? = null
        var fileType: String? = null
        var finished = true
        for (i in 0 until kvCount) {
            weightKind(architecture, fileType)?.let { return weightClass(it, architecture, fileType) }
            val key = cursor.string()
            if (key == null) {
                finished = false
                break
            }
            val valueType = cursor.u32()?.toInt()
            if (valueType == null) {
                finished = false
                break
            }
            when {
                key == "general.architecture" && valueType == 8 -> {
                    architecture = cursor.string()
                    if (architecture == null) {
                        finished = false
                        break
                    }
                }

                key == "general.type" && valueType == 8 -> {
                    fileType = cursor.string()
                    if (fileType == null) {
                        finished = false
                        break
                    }
                }

                else -> if (!cursor.skipValue(valueType)) {
                    finished = false
                    break
                }
            }
        }
        weightKind(architecture, fileType)?.let { return weightClass(it, architecture, fileType) }
        return if (finished) {
            weightClass(WeightKind.OTHER, architecture, fileType)
        } else {
            WeightClass(WeightKind.UNKNOWN)
        }
    }

    private fun weightClass(kind: WeightKind, architecture: String?, fileType: String?): WeightClass {
        val name = architecture?.trim().orEmpty()
        val modelFile = fileType == null || fileType.equals("model", ignoreCase = true)
        val unsupported = kind == WeightKind.OTHER &&
            name.isNotEmpty() &&
            modelFile &&
            !ModalityCompatibility.isTextArchitecture(name)
        return WeightClass(kind, name, unsupported)
    }

    /** A decided class, or null while architecture or type is still unread. */
    private fun weightKind(architecture: String?, fileType: String?): WeightKind? {
        if (fileType != null && !fileType.equals("model", ignoreCase = true)) return WeightKind.OTHER
        if (!architecture.isNullOrBlank() && !ModalityCompatibility.isTextArchitecture(architecture)) {
            return WeightKind.OTHER
        }
        if (fileType != null && !architecture.isNullOrBlank() &&
            fileType.equals("model", ignoreCase = true) &&
            ModalityCompatibility.isTextArchitecture(architecture)
        ) {
            return WeightKind.TEXT_MODEL
        }
        return null
    }

    private fun parseHeader(bytes: ByteArray): ProjectorHeader? {
        val cursor = Cursor(bytes)
        val magic = cursor.u32() ?: return null
        if (magic.toInt() != GGUF_MAGIC) return null
        val version = cursor.u32() ?: return null
        if (version < 2L || version > 3L) return null
        cursor.u64() ?: return null
        val kvCount = cursor.u64() ?: return null
        if (kvCount < 0L || kvCount > MAX_KV) return null

        var architecture: String? = null
        var fileType: String? = null
        var vision = false
        var audio = false
        var genAudio = false
        var sawClipKey = false
        for (i in 0 until kvCount) {
            val key = cursor.string() ?: return null
            val type = cursor.u32()?.toInt() ?: return null
            when {
                key == "general.architecture" && type == 8 -> architecture = cursor.string() ?: return null

                key == "general.type" && type == 8 -> fileType = cursor.string() ?: return null

                key == "clip.has_vision_encoder" && type == 7 -> {
                    sawClipKey = true
                    vision = cursor.u8() != 0
                }

                key == "clip.has_audio_encoder" && type == 7 -> {
                    sawClipKey = true
                    audio = cursor.u8() != 0
                }

                key == "clip.has_gen_audio_encoder" && type == 7 -> {
                    sawClipKey = true
                    genAudio = cursor.u8() != 0
                }

                else -> if (!cursor.skipValue(type)) return null
            }
        }
        val clip = architecture?.contains("clip", ignoreCase = true) == true ||
            fileType.equals("mmproj", ignoreCase = true) ||
            sawClipKey
        if (!clip) return null
        return ProjectorHeader(vision, audio, genAudio)
    }

    private fun parseModelHeader(bytes: ByteArray): ModelHeader? {
        val cursor = Cursor(bytes)
        val magic = cursor.u32() ?: return null
        if (magic.toInt() != GGUF_MAGIC) return null
        val version = cursor.u32() ?: return null
        if (version < 2L || version > 3L) return null
        cursor.u64() ?: return null
        val kvCount = cursor.u64() ?: return null
        if (kvCount < 0L || kvCount > MAX_KV) return null

        var architecture: String? = null
        var fileType: String? = null
        for (i in 0 until kvCount) {
            if (architecture != null && fileType != null) break
            val key = cursor.string() ?: return modelHeader(architecture, fileType)
            val type = cursor.u32()?.toInt() ?: return modelHeader(architecture, fileType)
            when {
                key == "general.architecture" && type == 8 -> architecture = cursor.string()
                key == "general.type" && type == 8 -> fileType = cursor.string()
                else -> if (!cursor.skipValue(type)) return modelHeader(architecture, fileType)
            }
        }
        return modelHeader(architecture, fileType)
    }

    private fun modelHeader(architecture: String?, type: String?): ModelHeader? {
        if (architecture.isNullOrBlank() || type.isNullOrBlank()) return null
        return ModelHeader(architecture, type)
    }

    fun isMmprojPath(path: String): Boolean {
        val leaf = path.substringAfterLast('/').lowercase()
        return "mmproj" in leaf && (leaf.endsWith(".gguf") || ".gguf.part" in leaf || ".gguf-split-" in leaf)
    }

    private fun ordered(tags: Collection<String>): List<String> = tags.mapNotNull { ModalityTags.canonical(it) }.distinct().sortedBy { ModalityTags.ORDER.indexOf(it) }

    private class Cursor(private val bytes: ByteArray) {
        private var pos = 0

        fun u8(): Int {
            if (pos >= bytes.size) throw End()
            return bytes[pos++].toInt() and 0xFF
        }

        fun u32(): Long? = try {
            val b0 = u8().toLong()
            val b1 = u8().toLong()
            val b2 = u8().toLong()
            val b3 = u8().toLong()
            b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        } catch (_: End) {
            null
        }

        fun u64(): Long? {
            val lo = u32() ?: return null
            val hi = u32() ?: return null
            return (hi shl 32) or lo
        }

        fun string(): String? {
            val len = u64() ?: return null
            if (len < 0L || len > MAX_STRING) return null
            if (len == 0L) return ""
            return take(len)?.decodeToString()
        }

        fun skipValue(type: Int): Boolean {
            return try {
                when (type) {
                    0, 1, 7 -> skip(1)

                    2, 3 -> skip(2)

                    4, 5, 6 -> skip(4)

                    10, 11, 12 -> skip(8)

                    8 -> {
                        val len = u64() ?: return false
                        if (len < 0L || len > MAX_STRING) return false
                        skip(len)
                    }

                    9 -> skipArray()

                    else -> false
                }
            } catch (_: End) {
                false
            }
        }

        private fun skipArray(): Boolean {
            val elem = u32()?.toInt() ?: return false
            val count = u64() ?: return false
            if (count < 0L || count > MAX_ARRAY) return false
            val width = when (elem) {
                0, 1, 7 -> 1
                2, 3 -> 2
                4, 5, 6 -> 4
                10, 11, 12 -> 8
                else -> 0
            }
            if (width > 0) return skip(width.toLong() * count)
            var left = count
            while (left > 0L) {
                if (!skipValue(elem)) return false
                left--
            }
            return true
        }

        private fun skip(n: Long): Boolean {
            if (n < 0L || pos.toLong() + n > bytes.size) return false
            pos += n.toInt()
            return true
        }

        private fun take(n: Long): ByteArray? {
            if (!skip(n)) return null
            val start = pos - n.toInt()
            return bytes.copyOfRange(start, pos)
        }
    }

    private class End : Exception()
}
