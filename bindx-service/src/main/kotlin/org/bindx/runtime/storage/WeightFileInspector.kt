package org.bindx.runtime.storage

import org.bindx.core.Modality
import org.json.JSONObject
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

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
        val projectionDim: Int?
    )

    /**
     * Returns the routing modality for the given file, or null if not determinable.
     * Handles both .gguf and .safetensors; returns null for all other extensions.
     */
    fun inspect(input: InputStream, fileName: String): String? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return try {
            when (ext) {
                "gguf" -> inspectGguf(input)?.modality
                "safetensors" -> inspectSafetensors(input)
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Returns structured GGUF metadata by reading the KV section of the file header.
     * Reads at most [MAX_KV] pairs; stops early when all four target keys are found.
     * Returns null for non-.gguf files or if the header is unreadable.
     */
    fun inspectGgufInfo(input: InputStream, fileName: String): GgufInfo? {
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
            ) break
        }

        return GgufInfo(
            modality = ModelModalityClassifier.modalityFromArchitecture(architecture),
            architecture = architecture,
            projectorType = projectorType,
            embeddingLength = embeddingLength,
            projectionDim = projectionDim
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
        val keys = header.keys().asSequence().map { it.lowercase() }.toList()
        if (keys.any { it.contains("diffusion") || it.startsWith("unet") || it.contains("vae") }) {
            return Modality.TEXT_TO_IMAGE
        }
        return null
    }

    private class LittleEndianReader(private val input: InputStream) {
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
                0, 1, 7 -> skip(1)
                2, 3 -> skip(2)
                4, 5, 6 -> skip(4)
                10, 11, 12 -> skip(8)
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
                else -> false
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
