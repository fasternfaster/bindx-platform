package org.bindx.runtime.storage

import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.json.JSONObject

/**
 * Reads architecture / tensor metadata from a weight file. Does not inspect filenames.
 */
internal object WeightFileInspector {
    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian
    private const val GGUF_TYPE_FLOAT32 = 6
    private const val GGUF_TYPE_BOOL = 7
    private const val GGUF_TYPE_STRING = 8
    private const val GGUF_TYPE_ARRAY = 9
    private const val MAX_KV = 256
    private const val MAX_STRING = 262_144
    private const val MAX_ARRAY_COUNT = 1_000_000L
    private const val MAX_SAFETENSORS_HEADER = 1_000_000
    private val LITERTLM_MAGIC = "LITERTLM".toByteArray(StandardCharsets.US_ASCII)

    /** whisper.cpp legacy container magic: `GGML_FILE_MAGIC` 0x67676d6c ("ggml"; bytes `6c 6d 67 67`). */
    private const val GGML_FILE_MAGIC = 0x67676d6c
    private const val GGML_QNT_VERSION_FACTOR = 1000
    private const val GGML_FTYPE_MAX = 24 // GGML_FTYPE_MOSTLY_BF16

    /** [WeightFileInfo.architecture] for header-detected whisper.cpp GGML weights. */
    const val WHISPER_ARCHITECTURE = "whisper"

    /**
     * Structured weight file metadata including primary modality and multi-modality capability sets.
     */
    data class WeightFileInfo(
        val primaryModality: String = Modality.TEXT_LLM,
        val modalities: Set<String> = emptySet(),
        val architecture: String? = null,
        /** Header-derived tier when the format encodes a size class (Whisper `n_audio_layer`); null → size bands. */
        val tier: String? = null,
    )

    /**
     * whisper.cpp GGML hparams, read in loader order after [GGML_FILE_MAGIC]
     * (`whisper_model_load`: n_vocab … n_mels, ftype). All fields are int32 little-endian.
     */
    data class WhisperGgmlHeader(
        val nVocab: Int,
        val nAudioCtx: Int,
        val nAudioState: Int,
        val nAudioHead: Int,
        val nAudioLayer: Int,
        val nTextCtx: Int,
        val nTextState: Int,
        val nTextHead: Int,
        val nTextLayer: Int,
        val nMels: Int,
        val ftype: Int,
    ) {
        /**
         * True only for Whisper-shaped hparams, so other legacy GGML blobs stay unclassified:
         * 80/128 mel bins, encoder ctx ≤ 1500 frames, decoder ctx ≤ 1024, audio/text state equal
         * (the loader asserts it) and divisible by head counts, sane layer/head counts, a Whisper-sized
         * vocab, and a known ggml ftype.
         */
        fun isWhisperShaped(): Boolean {
            val baseFtype = if (ftype >= 0) ftype % GGML_QNT_VERSION_FACTOR else -1
            return nMels in setOf(80, 128) &&
                nAudioCtx in 1..1500 &&
                nTextCtx in 1..1024 &&
                nVocab in 50_000..60_000 &&
                nAudioState in 64..8192 &&
                nTextState == nAudioState &&
                nAudioHead in 1..64 && nAudioState % nAudioHead == 0 &&
                nTextHead in 1..64 && nTextState % nTextHead == 0 &&
                nAudioLayer in 1..64 &&
                nTextLayer in 1..64 &&
                baseFtype in 0..GGML_FTYPE_MAX
        }

        /** whisper.cpp model type from `n_audio_layer`: tiny 4 / base 6 → NANO, small 12, medium 24, large 32. */
        val tier: String
            get() =
                when {
                    nAudioLayer <= 6 -> ModelTier.NANO
                    nAudioLayer <= 12 -> ModelTier.SMALL
                    nAudioLayer <= 24 -> ModelTier.MEDIUM
                    else -> ModelTier.LARGE
                }
    }

    /**
     * Structured GGUF header metadata used for projector pairing.
     *
     * [architecture]     raw `general.architecture` value (e.g. "gemma4", "clip", "llama").
     * [projectorType]    `clip.projector_type` topology tag (e.g. "mlp", "ldp", "resampler").
     *                    Non-null only in mmproj files. NOT a model-family identifier.
     * [embeddingLength]  First `*.embedding_length` value encountered in the KV section.
     *                    For base models this is `<arch>.embedding_length`; for mmproj files
     *                    it may be the vision encoder's internal embedding size.
     * [projectionDim]    `clip.vision.projection_dim` — the projector's output embedding size,
     *                    which must equal the base model's [embeddingLength] for compatibility.
     *                    May be 0 in older conversions; treat 0 as "unknown, skip check".
     * [modality]         Routing modality derived from [architecture] via
     *                    [ModelModalityClassifier.modalityFromArchitecture].
     */
    data class GgufInfo(
        val modality: String?,
        val architecture: String?,
        val projectorType: String?,
        val embeddingLength: Int?,
        val projectionDim: Int?,
        /**
         * `clip.has_audio_encoder` of an mmproj: true when the projector also carries an audio encoder
         * (Gemma 4 / Gemma 3n style), so the paired model hears speech. Null when the key is absent.
         */
        val hasAudioEncoder: Boolean? = null,
        /** `clip.has_vision_encoder` of an mmproj: true when it sees images. Null when the key is absent. */
        val hasVisionEncoder: Boolean? = null,
        /**
         * `clip.has_gen_audio_encoder` of an mmproj: true when it carries a speech-out decoder
         * (LFM3-Audio / LFM3-Omni), so the paired model can speak. Null when the key is absent.
         */
        val hasGenAudioEncoder: Boolean? = null,
        /** `general.tags` (e.g. "lfm3-omni", "image-text-to-text"), lowercase; empty when absent. */
        val tags: List<String> = emptyList(),
        /** The model's own recommended sampling (`general.sampling.temp` / `.top_k`); null when absent. */
        val samplingTemp: Float? = null,
        val samplingTopK: Int? = null,
        /** `<arch>.context_length`: the context the model was trained for. Null when absent. */
        val contextLength: Int? = null,
        /** `<arch>.block_count`. Null when absent. */
        val blockCount: Int? = null,
        /** `<arch>.expert_count`. Non-null and > 0 for Mixture-of-Experts GGUFs. */
        val expertCount: Int? = null,
        /** `<arch>.attention.head_count`. Null when absent. A scalar, not a per-layer list. */
        val headCount: Int? = null,
        /**
         * `<arch>.attention.head_count_kv`. One entry per layer when the file stores an array
         * (0 on a conv layer). A one-element list when the file stores a scalar.
         */
        val kvHeads: List<Int>? = null,
        /** `<arch>.attention.key_length`. Null when the file leaves it implied by the embedding. */
        val keyLength: Int? = null,
        /** `<arch>.attention.key_length_swa`. Null when sliding-window layers share [keyLength]. */
        val keyLengthSwa: Int? = null,
        /** `<arch>.attention.sliding_window`, in tokens. Null when absent. */
        val slidingWindow: Int? = null,
        /**
         * `<arch>.attention.sliding_window_pattern`. 1 marks a sliding-window layer.
         * Null when the file has no per-layer pattern.
         */
        val slidingWindowPattern: List<Int>? = null,
        /** `<arch>.shortconv.l_cache`. Null when the file has no short conv. */
        val shortconvLCache: Int? = null,
        /** `clip.vision.patch_size` (e.g. 14 or 16). Null when absent. */
        val visionPatchSize: Int? = null,
        /** `clip.vision.spatial_merge_size` or `clip.vision.proj_scale_factor`. Null when absent. */
        val visionSpatialMergeSize: Int? = null,
        /** `clip.vision.preproc.image_size` or `clip.vision.image_size`. Null when absent. */
        val visionImageSize: Int? = null,
        /** `clip.vision.image_min_pixels`. Null when absent. */
        val visionImageMinPixels: Long? = null,
        /** `clip.vision.image_max_pixels`. Null when absent. */
        val visionImageMaxPixels: Long? = null,
        /** `clip.audio.projector_type` for mixed vision+audio mmproj files (e.g. `gemma4a`). */
        val audioProjectorType: String? = null,
    ) {
        /** Modality capability: tags declaring video comprehension or any-to-any omni processing. */
        val seesVideo: Boolean
            get() = tags.any {
                it.equals("video", ignoreCase = true) ||
                    it.equals("video-text-to-text", ignoreCase = true) ||
                    it.equals("any-to-any", ignoreCase = true) ||
                    it.equals("omni", ignoreCase = true) ||
                    it.equals("lfm3-omni", ignoreCase = true) ||
                    it.equals("lfm3-vl", ignoreCase = true)
            }

        /** True when the GGUF header declares routed MoE experts (`<arch>.expert_count > 0`). */
        val isMoe: Boolean
            get() = (expertCount ?: 0) > 0
    }

    /**
     * Returns the routing modality for the given file, or null if not determinable.
     * Handles .gguf, .safetensors, .litertlm, and whisper.cpp GGML .bin (header-validated);
     * returns null for all other extensions.
     */
    fun inspect(
        input: InputStream,
        fileName: String,
    ): String? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return try {
            when (ext) {
                "gguf" -> {
                    inspectGguf(input)?.modality
                        ?: if (fileName.contains("sd", ignoreCase = true) || fileName.contains("diffusion", ignoreCase = true) ||
                            fileName.contains("turbo", ignoreCase = true)
                        ) {
                            Modality.TEXT_TO_IMAGE
                        } else {
                            null
                        }
                }

                "safetensors" -> {
                    inspectSafetensors(input)
                }

                "litertlm", "tflite" -> {
                    inspectWeightFile(input, fileName)?.primaryModality
                }

                "bin" -> {
                    inspectWhisperGgml(input)?.let { Modality.STT }
                }

                else -> {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Inspects a weight file or bundle for modality and capability metadata.
     * Supports .gguf, .safetensors, .litertlm, and whisper.cpp GGML .bin containers.
     */
    fun inspectWeightFile(
        input: InputStream,
        fileName: String,
    ): WeightFileInfo? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return try {
            when (ext) {
                "litertlm", "tflite" -> {
                    inspectLiteRtLm(input)
                }

                "gguf" -> {
                    inspectGguf(input)?.let {
                        val mod =
                            it.modality
                                ?: if (fileName.contains("sd", ignoreCase = true) || fileName.contains("diffusion", ignoreCase = true) ||
                                    fileName.contains("turbo", ignoreCase = true)
                                ) {
                                    Modality.TEXT_TO_IMAGE
                                } else {
                                    Modality.TEXT_LLM
                                }
                        WeightFileInfo(
                            primaryModality = mod,
                            modalities = setOf(mod),
                            architecture = it.architecture,
                        )
                    }
                }

                "safetensors" -> {
                    inspectSafetensors(input)?.let {
                        WeightFileInfo(
                            primaryModality = it,
                            modalities = setOf(it),
                        )
                    }
                }

                // .bin is shared with QNN/Genie context binaries; only a Whisper-shaped GGML header classifies.
                "bin" -> {
                    inspectWhisperGgml(input)?.let {
                        WeightFileInfo(
                            primaryModality = Modality.STT,
                            modalities = setOf(Modality.STT),
                            architecture = WHISPER_ARCHITECTURE,
                            tier = it.tier,
                        )
                    }
                }

                else -> {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Inspects a local weight file.
     * Leverages ZipFile central directory scanning for ZIP-based containers without deflating.
     */
    fun inspect(file: File): WeightFileInfo? {
        if (!file.exists() || !file.isFile) return null
        val ext = file.extension.lowercase()
        if (ext == "litertlm" || ext == "tflite") {
            try {
                ZipFile(file).use { zip ->
                    val entries =
                        zip
                            .entries()
                            .asSequence()
                            .map { it.name.lowercase() }
                            .toList()
                    return liteRtBundleInfo(entries)
                }
            } catch (_: ZipException) {
                // Not a ZIP archive; fall through to binary stream inspection
            } catch (_: Exception) {
                // ignore
            }
        }
        return try {
            file.inputStream().buffered().use { inspectWeightFile(it, file.name) }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Returns structured GGUF metadata by reading the KV section of the file header.
     * Reads at most [MAX_KV] pairs; stops early when all four target keys are found.
     * Returns null for non-.gguf files or if the header is unreadable.
     */
    fun inspectGgufInfo(
        input: InputStream,
        fileName: String,
    ): GgufInfo? {
        if (!fileName.endsWith(".gguf", ignoreCase = true)) return null
        return try {
            inspectGguf(input)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * The chat templates a weights GGUF ships: `tokenizer.chat_templates`, lowercased (e.g. `["tts", "asr"]`).
     * A second pass on purpose. The key sits after `tokenizer.ggml.model`, where [inspectGguf] stops so a folder
     * scan never walks a 128k vocabulary, and nothing else local reads it: the live Hub card takes the template
     * from the repository's API record instead. Every other value is skipped, so the vocabulary costs a seek per
     * string rather than a parse. Empty when the key is absent or the header cannot be read (SPEC STT-05.2).
     */
    fun chatTemplates(input: InputStream, fileName: String): List<String> {
        if (!fileName.endsWith(".gguf", ignoreCase = true)) return emptyList()
        return try {
            val reader = LittleEndianReader(input)
            if (reader.readU32().toInt() != GGUF_MAGIC) return emptyList()
            reader.readU32() // version
            reader.readU64() // tensor count
            val kvCount = reader.readU64()
            if (kvCount < 0 || kvCount > MAX_KV) return emptyList()
            for (i in 0 until kvCount.toInt()) {
                val key = reader.readString() ?: return emptyList()
                val type = reader.readU32().toInt()
                if (key == "tokenizer.chat_templates" && type == GGUF_TYPE_ARRAY) {
                    return reader.readStringArray()?.map { it.lowercase() } ?: emptyList()
                }
                if (!reader.skipValue(type)) return emptyList()
            }
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** The default chat template and the named `tool_use` template, when the GGUF header can be read. */
    data class ChatTemplateSources(
        val defaultTemplate: String,
        val toolUseTemplate: String,
    )

    /**
     * Reads `tokenizer.chat_template` and `tokenizer.chat_template.tool_use` from the GGUF KV section.
     * Other values are skipped by length, so the tensor data is not loaded.
     * Null when the file is not a readable GGUF. Empty strings when the header is readable and the keys are absent.
     */
    fun chatTemplateSources(input: InputStream, fileName: String): ChatTemplateSources? {
        if (!fileName.endsWith(".gguf", ignoreCase = true)) return null
        return try {
            val reader = LittleEndianReader(input)
            if (reader.readU32().toInt() != GGUF_MAGIC) return null
            reader.readU32() // version
            reader.readU64() // tensor count
            val kvCount = reader.readU64()
            if (kvCount < 0 || kvCount > MAX_KV) return null
            var defaultTemplate: String? = null
            var toolUseTemplate: String? = null
            for (i in 0 until kvCount.toInt()) {
                val key = reader.readString() ?: return null
                val type = reader.readU32().toInt()
                when {
                    key == "tokenizer.chat_template" && type == GGUF_TYPE_STRING -> {
                        defaultTemplate = reader.readString() ?: return null
                    }
                    key == "tokenizer.chat_template.tool_use" && type == GGUF_TYPE_STRING -> {
                        toolUseTemplate = reader.readString() ?: return null
                    }
                    else -> if (!reader.skipValue(type)) return null
                }
                if (defaultTemplate != null && toolUseTemplate != null) break
            }
            ChatTemplateSources(defaultTemplate.orEmpty(), toolUseTemplate.orEmpty())
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads the whisper.cpp GGML header (magic + 11 int32 hparams, 48 bytes). Returns null when the
     * magic differs (GGUF, QNN context binaries, random bytes), the file is truncated, or the hparams
     * are not Whisper-shaped ([WhisperGgmlHeader.isWhisperShaped]).
     */
    fun inspectWhisperGgml(input: InputStream): WhisperGgmlHeader? = try {
        val reader = LittleEndianReader(input)
        if (reader.readU32().toInt() != GGML_FILE_MAGIC) {
            null
        } else {
            val f = IntArray(11) { reader.readU32().toInt() }
            WhisperGgmlHeader(
                nVocab = f[0],
                nAudioCtx = f[1],
                nAudioState = f[2],
                nAudioHead = f[3],
                nAudioLayer = f[4],
                nTextCtx = f[5],
                nTextState = f[6],
                nTextHead = f[7],
                nTextLayer = f[8],
                nMels = f[9],
                ftype = f[10],
            ).takeIf { it.isWhisperShaped() }
        }
    } catch (_: Exception) {
        null
    }

    private fun inspectGguf(input: InputStream): GgufInfo? {
        val reader = LittleEndianReader(input)
        if (reader.readU32().toInt() != GGUF_MAGIC) return null
        reader.readU32() // version
        reader.readU64() // tensor count
        val kvCount = reader.readU64()
        if (kvCount < 0 || kvCount > MAX_KV) return null

        var architecture: String? = null
        var projectorType: String? = null
        var audioProjectorType: String? = null
        var embeddingLength: Int? = null
        var projectionDim: Int? = null
        var hasAudioEncoder: Boolean? = null
        var hasVisionEncoder: Boolean? = null
        var hasGenAudioEncoder: Boolean? = null
        var tags: List<String> = emptyList()
        var samplingTemp: Float? = null
        var samplingTopK: Int? = null
        var contextLength: Int? = null
        var blockCount: Int? = null
        var expertCount: Int? = null
        var headCount: Int? = null
        var kvHeads: List<Int>? = null
        var keyLength: Int? = null
        var keyLengthSwa: Int? = null
        var slidingWindow: Int? = null
        var slidingWindowPattern: List<Int>? = null
        var shortconvLCache: Int? = null
        var visionPatchSize: Int? = null
        var visionSpatialMergeSize: Int? = null
        var visionSpatialMergeExplicit = false
        var visionImageSize: Int? = null
        var visionPreprocImageSize: Int? = null
        var visionImageMinPixels: Long? = null
        var visionImageMaxPixels: Long? = null

        for (i in 0 until kvCount.toInt()) {
            val key = reader.readString() ?: return null
            // Tokenizer blobs follow the hparams. Stop before them.
            if (architecture != null &&
                architecture?.contains("clip", ignoreCase = true) != true &&
                key.startsWith("tokenizer.")
            ) {
                break
            }
            val type = reader.readU32().toInt()
            val arch = architecture
            when {
                key == "general.architecture" && type == GGUF_TYPE_STRING -> {
                    architecture = reader.readString() ?: return null
                }

                key == "clip.projector_type" && type == GGUF_TYPE_STRING -> {
                    projectorType = reader.readString() ?: return null
                }

                key == "clip.audio.projector_type" && type == GGUF_TYPE_STRING -> {
                    audioProjectorType = reader.readString() ?: return null
                }

                key == "clip.has_audio_encoder" && type == GGUF_TYPE_BOOL -> {
                    hasAudioEncoder = reader.readU8() != 0
                }

                key == "clip.has_vision_encoder" && type == GGUF_TYPE_BOOL -> {
                    hasVisionEncoder = reader.readU8() != 0
                }

                key == "clip.has_gen_audio_encoder" && type == GGUF_TYPE_BOOL -> {
                    hasGenAudioEncoder = reader.readU8() != 0
                }

                key == "general.tags" && type == GGUF_TYPE_ARRAY -> {
                    tags = reader.readStringArray()?.map { it.lowercase() } ?: return null
                }

                key == "general.sampling.temp" && type == GGUF_TYPE_FLOAT32 -> {
                    samplingTemp = Float.fromBits(reader.readU32().toInt())
                }

                key == "general.sampling.top_k" && (type == 4 || type == 5) -> {
                    samplingTopK = reader.readU32().toInt()
                }

                // clip.vision.projection_dim: projector output size; may be 0 in older conversions.
                key == "clip.vision.projection_dim" && (type == 4 || type == 5) -> {
                    projectionDim = reader.readU32().toInt()
                }

                key == "clip.vision.patch_size" && (type == 4 || type == 5) -> {
                    visionPatchSize = reader.readU32().toInt()
                }

                key == "clip.vision.patch_size" && (type == 10 || type == 11) -> {
                    visionPatchSize = reader.readU64().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }

                key == "clip.vision.spatial_merge_size" && (type == 4 || type == 5) -> {
                    visionSpatialMergeSize = reader.readU32().toInt()
                    visionSpatialMergeExplicit = true
                }

                key == "clip.vision.spatial_merge_size" && (type == 10 || type == 11) -> {
                    visionSpatialMergeSize = reader.readU64().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    visionSpatialMergeExplicit = true
                }

                key == "clip.vision.proj_scale_factor" && (type == 4 || type == 5) -> {
                    val v = reader.readU32().toInt()
                    if (!visionSpatialMergeExplicit) visionSpatialMergeSize = v
                }

                key == "clip.vision.proj_scale_factor" && (type == 10 || type == 11) -> {
                    val v = reader.readU64().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    if (!visionSpatialMergeExplicit) visionSpatialMergeSize = v
                }

                key == "clip.vision.preproc.image_size" && (type == 4 || type == 5) -> {
                    visionPreprocImageSize = reader.readU32().toInt()
                }

                key == "clip.vision.preproc.image_size" && (type == 10 || type == 11) -> {
                    visionPreprocImageSize = reader.readU64().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }

                key == "clip.vision.image_size" && (type == 4 || type == 5) -> {
                    visionImageSize = reader.readU32().toInt()
                }

                key == "clip.vision.image_size" && (type == 10 || type == 11) -> {
                    visionImageSize = reader.readU64().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }

                key == "clip.vision.image_min_pixels" && (type == 4 || type == 5) -> {
                    visionImageMinPixels = reader.readU32()
                }

                key == "clip.vision.image_min_pixels" && (type == 10 || type == 11) -> {
                    visionImageMinPixels = reader.readU64()
                }

                key == "clip.vision.image_max_pixels" && (type == 4 || type == 5) -> {
                    visionImageMaxPixels = reader.readU32()
                }

                key == "clip.vision.image_max_pixels" && (type == 10 || type == 11) -> {
                    visionImageMaxPixels = reader.readU64()
                }

                // <arch>.context_length precedes <arch>.embedding_length in llama.cpp conversions.
                contextLength == null && key.endsWith(".context_length") && (type == 4 || type == 5) -> {
                    contextLength = reader.readU32().toInt()
                }

                contextLength == null && key.endsWith(".context_length") && (type == 10 || type == 11) -> {
                    contextLength = reader.readU64().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }

                arch != null && key == "$arch.block_count" && (type == 4 || type == 5) -> {
                    blockCount = reader.readU32().toInt()
                }

                arch != null && key == "$arch.block_count" && (type == 10 || type == 11) -> {
                    blockCount = reader.readU64().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }

                expertCount == null && key.endsWith(".expert_count") && (type == 4 || type == 5) -> {
                    expertCount = reader.readU32().toInt()
                }

                expertCount == null && key.endsWith(".expert_count") && (type == 10 || type == 11) -> {
                    expertCount = reader.readU64().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }

                arch != null && key == "$arch.attention.head_count" && (type == 4 || type == 5) -> {
                    headCount = reader.readU32().toInt()
                }

                arch != null && key == "$arch.attention.head_count_kv" && (type == 4 || type == 5) -> {
                    kvHeads = listOf(reader.readU32().toInt())
                }

                arch != null && key == "$arch.attention.head_count_kv" && type == GGUF_TYPE_ARRAY -> {
                    kvHeads = reader.readLayerInts() ?: return null
                }

                arch != null && key == "$arch.attention.key_length" && (type == 4 || type == 5) -> {
                    keyLength = reader.readU32().toInt()
                }

                arch != null && key == "$arch.attention.key_length_swa" && (type == 4 || type == 5) -> {
                    keyLengthSwa = reader.readU32().toInt()
                }

                arch != null && key == "$arch.attention.sliding_window" && (type == 4 || type == 5) -> {
                    slidingWindow = reader.readU32().toInt()
                }

                arch != null && key == "$arch.attention.sliding_window_pattern" && type == GGUF_TYPE_ARRAY -> {
                    slidingWindowPattern = reader.readLayerInts() ?: return null
                }

                arch != null && key == "$arch.shortconv.l_cache" && (type == 4 || type == 5) -> {
                    shortconvLCache = reader.readU32().toInt()
                }

                // <arch>.embedding_length: read the first occurrence; no need to know arch first.
                // For base models this is the LLM hidden size. For mmproj files this is the
                // vision encoder's internal embedding (only projectionDim is used for matching).
                embeddingLength == null && key.endsWith(".embedding_length") && (type == 4 || type == 5) -> {
                    embeddingLength = reader.readU32().toInt()
                }

                embeddingLength == null && key.endsWith(".embedding_length") && (type == 10 || type == 11) -> {
                    embeddingLength = reader.readU64().toInt()
                }

                else -> {
                    if (!reader.skipValue(type)) return null
                }
            }
            // Early exit once target fields are collected. A clip file is read to the end of its
            // key/values unless the audio-encoder flag has been seen, so an audio projector is never missed.
            // An audio projector is also read until its speech-out flag (it follows the audio keys).
            val isClip = architecture?.contains("clip", ignoreCase = true) == true
            if (isClip && hasVisionEncoder == false) {
                val audioSettled = hasAudioEncoder == false || (hasAudioEncoder == true && hasGenAudioEncoder != null)
                if (projectorType != null && embeddingLength != null && projectionDim != null && audioSettled) {
                    break
                }
            }
        }

        return GgufInfo(
            modality = ModelModalityClassifier.modalityFromArchitecture(architecture),
            architecture = architecture,
            projectorType = projectorType,
            audioProjectorType = audioProjectorType,
            embeddingLength = embeddingLength,
            projectionDim = projectionDim,
            hasAudioEncoder = hasAudioEncoder,
            hasVisionEncoder = hasVisionEncoder,
            hasGenAudioEncoder = hasGenAudioEncoder,
            tags = tags,
            samplingTemp = samplingTemp,
            samplingTopK = samplingTopK,
            contextLength = contextLength,
            blockCount = blockCount,
            expertCount = expertCount,
            headCount = headCount,
            kvHeads = kvHeads,
            keyLength = keyLength,
            keyLengthSwa = keyLengthSwa,
            slidingWindow = slidingWindow,
            slidingWindowPattern = slidingWindowPattern,
            shortconvLCache = shortconvLCache,
            visionPatchSize = visionPatchSize,
            visionSpatialMergeSize = visionSpatialMergeSize,
            visionImageSize = visionPreprocImageSize ?: visionImageSize,
            visionImageMinPixels = visionImageMinPixels,
            visionImageMaxPixels = visionImageMaxPixels,
        )
    }

    private fun inspectSafetensors(input: InputStream): String? {
        val lenBuf = ByteArray(8)
        if (input.read(lenBuf) != 8) return null
        val headerLen = ByteBuffer.wrap(lenBuf).order(ByteOrder.LITTLE_ENDIAN).long
        if (headerLen <= 0 || headerLen > MAX_SAFETENSORS_HEADER) return null
        val headerBytes = ByteArray(headerLen.toInt())
        var offset = 0
        while (offset < headerBytes.size) {
            val n = input.read(headerBytes, offset, headerBytes.size - offset)
            if (n <= 0) return null
            offset += n
        }
        val header = JSONObject(String(headerBytes, StandardCharsets.UTF_8))
        val keys =
            header
                .keys()
                .asSequence()
                .map { it.lowercase() }
                .toList()
        if (keys.any { it.contains("diffusion") || it.startsWith("unet") || it.contains("vae") }) {
            return Modality.TEXT_TO_IMAGE
        }
        return null
    }

    fun inspectGgufUri(context: Context, uriString: String): GgufInfo? {
        if (uriString.isBlank()) return null
        return runCatching {
            val uri = Uri.parse(uriString)
            val leaf = uri.lastPathSegment?.substringAfterLast('/') ?: uriString.substringAfterLast('/')
            when (uri.scheme) {
                "file", null -> {
                    val path = uri.path ?: uriString
                    val file = File(path)
                    if (!file.isFile) return null
                    FileInputStream(file).buffered().use { inspectGgufInfo(it, leaf) }
                }
                "content" -> {
                    context.contentResolver.openInputStream(uri)?.buffered()?.use { inspectGgufInfo(it, leaf) }
                }
                else -> null
            }
        }.getOrNull()
    }

    private fun inspectLiteRtLm(input: InputStream): WeightFileInfo? {
        val header = ByteArray(64)
        var totalRead = 0
        while (totalRead < header.size) {
            val r = input.read(header, totalRead, header.size - totalRead)
            if (r <= 0) break
            totalRead += r
        }
        if (totalRead < 16) return null

        // 1. ZIP archive container (PK\x03\x04)
        if (header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() && header[3] == 0x04.toByte()
        ) {
            return inspectZipStream(header, totalRead, input)
        }

        // 2. Google ODML "LITERTLM" binary container format
        var isLiteRtLmMagic = totalRead >= 8
        if (isLiteRtLmMagic) {
            for (i in 0 until 8) {
                if (header[i] != LITERTLM_MAGIC[i]) {
                    isLiteRtLmMagic = false
                    break
                }
            }
        }

        if (isLiteRtLmMagic) {
            val metaLen =
                if (totalRead >= 32) {
                    ByteBuffer.wrap(header, 24, 8).order(ByteOrder.LITTLE_ENDIAN).long
                } else {
                    0L
                }
            val readLen = if (metaLen in 1..10_000_000) minOf(metaLen.toInt(), 512 * 1024) else 65536
            val metaBuf = ByteArray(readLen)
            var metaRead = 0
            while (metaRead < metaBuf.size) {
                val r = input.read(metaBuf, metaRead, metaBuf.size - metaRead)
                if (r <= 0) break
                metaRead += r
            }
            val metaStr = String(metaBuf, 0, metaRead, StandardCharsets.ISO_8859_1).lowercase()
            val hasVision =
                metaStr.contains("vision_encoder") || metaStr.contains("image_preprocessor") ||
                    metaStr.contains("visual") || metaStr.contains("vision_adapter") || metaStr.contains("end_of_vision")
            val hasAudio =
                metaStr.contains("audio_encoder") || metaStr.contains("audio_adapter") ||
                    metaStr.contains("audio_preprocessor") || metaStr.contains("end_of_audio")
            val hasVideo =
                metaStr.contains("video") || (hasVision && hasAudio)
            val modalities = mutableSetOf(Modality.TEXT_LLM)
            if (hasVision) modalities.add(Modality.VISION)
            if (hasVideo) modalities.add(Lfm3Family.VIDEO_TAG)
            if (hasAudio) modalities.add(Modality.STT)
            return WeightFileInfo(
                primaryModality = Modality.TEXT_LLM,
                modalities = modalities,
            )
        }

        // 3. Fallback: FlatBuffer / raw binary format (e.g. TFL3 or TFLite subgraphs)
        val fallbackBuf = ByteArray(65536)
        System.arraycopy(header, 0, fallbackBuf, 0, totalRead)
        var fbRead = totalRead
        while (fbRead < fallbackBuf.size) {
            val r = input.read(fallbackBuf, fbRead, fallbackBuf.size - fbRead)
            if (r <= 0) break
            fbRead += r
        }
        val fbStr = String(fallbackBuf, 0, fbRead, StandardCharsets.ISO_8859_1).lowercase()
        val hasVision =
            fbStr.contains("vision_encoder") || fbStr.contains("image_preprocessor") ||
                fbStr.contains("visual") || fbStr.contains("vision_adapter")
        val hasAudio =
            fbStr.contains("audio_encoder") || fbStr.contains("audio_adapter") ||
                fbStr.contains("audio_preprocessor")
        val hasVideo =
            fbStr.contains("video") || (hasVision && hasAudio)
        val hasLlm =
            fbStr.contains("prefill_decode") || fbStr.contains("embedder") ||
                fbStr.contains("tflite") || fbStr.contains("model_type")
        if (!hasVision && !hasAudio && !hasLlm) {
            return null
        }
        val modalities = mutableSetOf(Modality.TEXT_LLM)
        if (hasVision) modalities.add(Modality.VISION)
        if (hasVideo) modalities.add(Lfm3Family.VIDEO_TAG)
        if (hasAudio) modalities.add(Modality.STT)
        return WeightFileInfo(
            primaryModality = Modality.TEXT_LLM,
            modalities = modalities,
        )
    }

    private fun inspectZipStream(
        initialHeader: ByteArray,
        initialLen: Int,
        input: InputStream,
    ): WeightFileInfo {
        val combined =
            SequenceInputStream(
                ByteArrayInputStream(initialHeader, 0, initialLen),
                input,
            )
        val entries = mutableListOf<String>()
        try {
            ZipInputStream(combined).use { zis ->
                var entry = zis.nextEntry
                var count = 0
                while (entry != null && count < 1000) {
                    entries.add(entry.name.lowercase())
                    count++
                    entry = zis.nextEntry
                }
            }
        } catch (_: Exception) {
            // ignore
        }
        return liteRtBundleInfo(entries)
    }

    private class LittleEndianReader(
        rawInput: InputStream,
    ) {
        private val input: InputStream =
            if (rawInput is java.io.BufferedInputStream) rawInput else java.io.BufferedInputStream(rawInput, 64 * 1024)
        private val scratch = ByteArray(8)

        fun readU32(): Long {
            readExactInto(scratch, 4)
            return (scratch[0].toLong() and 0xFF) or
                ((scratch[1].toLong() and 0xFF) shl 8) or
                ((scratch[2].toLong() and 0xFF) shl 16) or
                ((scratch[3].toLong() and 0xFF) shl 24)
        }

        fun readU8(): Int {
            val b = input.read()
            if (b < 0) throw java.io.EOFException()
            return b and 0xFF
        }

        fun readU64(): Long {
            readExactInto(scratch, 8)
            return (scratch[0].toLong() and 0xFF) or
                ((scratch[1].toLong() and 0xFF) shl 8) or
                ((scratch[2].toLong() and 0xFF) shl 16) or
                ((scratch[3].toLong() and 0xFF) shl 24) or
                ((scratch[4].toLong() and 0xFF) shl 32) or
                ((scratch[5].toLong() and 0xFF) shl 40) or
                ((scratch[6].toLong() and 0xFF) shl 48) or
                ((scratch[7].toLong() and 0xFF) shl 56)
        }

        fun readString(): String? {
            val len = readU64()
            if (len < 0 || len > MAX_STRING) return null
            if (len == 0L) return ""
            return String(readExact(len.toInt()), StandardCharsets.UTF_8)
        }

        /**
         * A short GGUF array of uint32 or bool, one entry per layer.
         * An array longer than a layer stack is skipped and returned empty.
         * Null only when the bytes cannot be skipped.
         */
        fun readLayerInts(): List<Int>? {
            val elemType = readU32().toInt()
            val count = readU64()
            if (count < 0 || count > MAX_ARRAY_COUNT) return null
            if (count > 512L) {
                return if (skipArrayPayload(elemType, count)) emptyList() else null
            }
            val n = count.toInt()
            return when (elemType) {
                4, 5 -> List(n) { readU32().toInt() }
                7, 0, 1 -> List(n) { if (readU8() != 0) 1 else 0 }
                10, 11 -> List(n) { readU64().coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
                else -> if (skipArrayPayload(elemType, count)) emptyList() else null
            }
        }

        private fun skipArrayPayload(elemType: Int, count: Long): Boolean {
            return when (elemType) {
                0, 1, 7 -> skip(count)

                2, 3 -> skip(count * 2L)

                4, 5, 6 -> skip(count * 4L)

                10, 11, 12 -> skip(count * 8L)

                else -> {
                    var i = 0L
                    while (i < count) {
                        if (!skipValue(elemType)) return false
                        i++
                    }
                    true
                }
            }
        }

        /** A GGUF array of strings; null when the array holds another type or is too long. */
        fun readStringArray(): List<String>? {
            val elemType = readU32().toInt()
            val count = readU64()
            if (elemType != GGUF_TYPE_STRING || count < 0 || count > MAX_ARRAY_COUNT) return null
            return (0 until count.toInt()).map { readString() ?: return null }
        }

        fun skipValue(type: Int): Boolean {
            return when (type) {
                0, 1, 7 -> {
                    skip(1L)
                }

                2, 3 -> {
                    skip(2L)
                }

                4, 5, 6 -> {
                    skip(4L)
                }

                10, 11, 12 -> {
                    skip(8L)
                }

                GGUF_TYPE_STRING -> {
                    val len = readU64()
                    if (len < 0 || len > MAX_STRING) false else skip(len)
                }

                GGUF_TYPE_ARRAY -> {
                    val elemType = readU32().toInt()
                    val count = readU64()
                    if (count < 0 || count > MAX_ARRAY_COUNT) return false
                    when (elemType) {
                        0, 1, 7 -> skip(count)

                        2, 3 -> skip(count * 2L)

                        4, 5, 6 -> skip(count * 4L)

                        10, 11, 12 -> skip(count * 8L)

                        GGUF_TYPE_STRING -> {
                            var i = 0L
                            while (i < count) {
                                val len = readU64()
                                if (len < 0 || len > MAX_STRING) return false
                                if (len > 0L && !skip(len)) return false
                                i++
                            }
                            true
                        }

                        else -> {
                            var i = 0L
                            while (i < count) {
                                if (!skipValue(elemType)) return false
                                i++
                            }
                            true
                        }
                    }
                }

                else -> {
                    false
                }
            }
        }

        private fun skip(n: Long): Boolean {
            var remaining = n
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                if (skipped <= 0) {
                    val b = input.read()
                    if (b < 0) return false
                    remaining -= 1
                } else {
                    remaining -= skipped
                }
            }
            return true
        }

        private fun readExact(n: Int): ByteArray {
            val buf = ByteArray(n)
            readExactInto(buf, n)
            return buf
        }

        private fun readExactInto(buf: ByteArray, n: Int) {
            var offset = 0
            while (offset < n) {
                val r = input.read(buf, offset, n - offset)
                if (r < 0) throw java.io.EOFException()
                offset += r
            }
        }
    }

    /** Text plus the vision / audio parts a LiteRT bundle lists among its entries. */
    private fun liteRtBundleInfo(entries: List<String>): WeightFileInfo {
        val hasVision =
            entries.any {
                it.contains("vision_encoder") || it.contains("image_preprocessor") ||
                    it.contains("visual") || it.contains("vision_adapter")
            }
        val hasAudio =
            entries.any {
                it.contains("audio_encoder") || it.contains("audio_preprocessor") ||
                    it.contains("audio_adapter")
            }
        val hasVideo =
            entries.any { it.contains("video") } || (hasVision && hasAudio)
        val modalities = mutableSetOf(Modality.TEXT_LLM)
        if (hasVision) modalities.add(Modality.VISION)
        if (hasVideo) modalities.add(Lfm3Family.VIDEO_TAG)
        if (hasAudio) modalities.add(Modality.STT)
        return WeightFileInfo(
            primaryModality = Modality.TEXT_LLM,
            modalities = modalities,
        )
    }
}
