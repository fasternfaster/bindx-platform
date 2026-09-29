package org.bindx.runtime.storage

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import org.bindx.core.Modality
import org.json.JSONObject

/**
 * Reads architecture / tensor metadata from a weight file. Does not inspect filenames.
 */
internal object WeightFileInspector {
    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian
    private const val GGUF_TYPE_STRING = 8
    private const val GGUF_TYPE_ARRAY = 9
    private const val MAX_KV = 256
    private const val MAX_STRING = 4096
    private const val MAX_SAFETENSORS_HEADER = 1_000_000
    private val LITERTLM_MAGIC = "LITERTLM".toByteArray(StandardCharsets.US_ASCII)

    /**
     * Structured weight file metadata including primary modality and multi-modality capability sets.
     */
    data class WeightFileInfo(
        val primaryModality: String = Modality.TEXT_LLM,
        val modalities: Set<String> = emptySet(),
        val architecture: String? = null,
    )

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
    )

    /**
     * Returns the routing modality for the given file, or null if not determinable.
     * Handles .gguf, .safetensors, and .litertlm; returns null for all other extensions.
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
     * Supports .gguf, .safetensors, and .litertlm containers.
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
                    val modalities = mutableSetOf(Modality.TEXT_LLM)
                    if (hasVision) modalities.add(Modality.VISION)
                    if (hasAudio) modalities.add(Modality.STT)
                    return WeightFileInfo(
                        primaryModality = Modality.TEXT_LLM,
                        modalities = modalities,
                    )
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

    private fun inspectGguf(input: InputStream): GgufInfo? {
        val reader = LittleEndianReader(input)
        if (reader.readU32().toInt() != GGUF_MAGIC) return null
        reader.readU32() // version
        reader.readU64() // tensor count
        val kvCount = reader.readU64()
        if (kvCount < 0 || kvCount > MAX_KV) return null

        var architecture: String? = null
        var projectorType: String? = null
        var embeddingLength: Int? = null
        var projectionDim: Int? = null

        for (i in 0 until kvCount.toInt()) {
            val key = reader.readString() ?: return null
            val type = reader.readU32().toInt()
            when {
                key == "general.architecture" && type == GGUF_TYPE_STRING -> {
                    architecture = reader.readString() ?: return null
                }

                key == "clip.projector_type" && type == GGUF_TYPE_STRING -> {
                    projectorType = reader.readString() ?: return null
                }

                // clip.vision.projection_dim: projector output size; may be 0 in older conversions.
                key == "clip.vision.projection_dim" && (type == 4 || type == 5) -> {
                    projectionDim = reader.readU32().toInt()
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
            // Early exit once all four target fields are collected
            if (architecture != null && projectorType != null &&
                embeddingLength != null && projectionDim != null
            ) {
                break
            }
        }

        return GgufInfo(
            modality = ModelModalityClassifier.modalityFromArchitecture(architecture),
            architecture = architecture,
            projectorType = projectorType,
            embeddingLength = embeddingLength,
            projectionDim = projectionDim,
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
            val modalities = mutableSetOf(Modality.TEXT_LLM)
            if (hasVision) modalities.add(Modality.VISION)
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
        val hasLlm =
            fbStr.contains("prefill_decode") || fbStr.contains("embedder") ||
                fbStr.contains("tflite") || fbStr.contains("model_type")
        if (!hasVision && !hasAudio && !hasLlm) {
            return null
        }
        val modalities = mutableSetOf(Modality.TEXT_LLM)
        if (hasVision) modalities.add(Modality.VISION)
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
        val modalities = mutableSetOf(Modality.TEXT_LLM)
        if (hasVision) modalities.add(Modality.VISION)
        if (hasAudio) modalities.add(Modality.STT)
        return WeightFileInfo(
            primaryModality = Modality.TEXT_LLM,
            modalities = modalities,
        )
    }

    private class LittleEndianReader(
        private val input: InputStream,
    ) {
        fun readU32(): Long {
            val b = readExact(4)
            return (b[0].toLong() and 0xFF) or
                ((b[1].toLong() and 0xFF) shl 8) or
                ((b[2].toLong() and 0xFF) shl 16) or
                ((b[3].toLong() and 0xFF) shl 24)
        }

        fun readU64(): Long {
            val lo = readU32()
            val hi = readU32()
            return (hi shl 32) or lo
        }

        fun readString(): String? {
            val len = readU64()
            if (len < 0 || len > MAX_STRING) return null
            if (len == 0L) return ""
            return String(readExact(len.toInt()), StandardCharsets.UTF_8)
        }

        fun skipValue(type: Int): Boolean {
            return when (type) {
                0, 1, 7 -> {
                    skip(1)
                }

                2, 3 -> {
                    skip(2)
                }

                4, 5, 6 -> {
                    skip(4)
                }

                10, 11, 12 -> {
                    skip(8)
                }

                GGUF_TYPE_STRING -> {
                    val len = readU64()
                    if (len < 0 || len > MAX_STRING) false else skip(len.toInt())
                }

                GGUF_TYPE_ARRAY -> {
                    val elemType = readU32().toInt()
                    val count = readU64()
                    if (count < 0 || count > 10_000) return false
                    repeat(count.toInt()) { if (!skipValue(elemType)) return false }
                    true
                }

                else -> {
                    false
                }
            }
        }

        private fun skip(n: Int): Boolean {
            var remaining = n.toLong()
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                if (skipped <= 0) return false
                remaining -= skipped
            }
            return true
        }

        private fun readExact(n: Int): ByteArray {
            val buf = ByteArray(n)
            var offset = 0
            while (offset < n) {
                val r = input.read(buf, offset, n - offset)
                if (r < 0) throw java.io.EOFException()
                offset += r
            }
            return buf
        }
    }
}
