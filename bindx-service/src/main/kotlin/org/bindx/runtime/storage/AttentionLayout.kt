package org.bindx.runtime.storage

import java.io.File
import java.net.URLDecoder
import org.json.JSONObject

/**
 * KV geometry taken from a GGUF header or from `llm` in manifest.json.
 * The model name is not consulted.
 *
 * A layer with zero KV heads is a conv / recurrent layer: its state does not grow with context.
 * A layer marked by the sliding-window pattern caches only the window.
 * Every other layer is full attention. BindX leaves the KV cache at FP16.
 */
internal data class AttentionLayout(
    val kvHeadsPerLayer: List<Int>,
    val slidingWindowPerLayer: List<Boolean>,
    val headDim: Int,
    val swaHeadDim: Int,
    val slidingWindow: Int,
    val convKernel: Int,
    val embeddingLength: Int,
    val declaredContext: Int,
) {
    /** K and V, FP16, batch 1. Conv state is FP32 and stays flat. */
    fun kvBytes(nCtx: Int): Long {
        var bytes = 0L
        var convLayers = 0
        val tokens = nCtx.coerceAtLeast(0)
        for (i in kvHeadsPerLayer.indices) {
            val heads = kvHeadsPerLayer[i]
            if (heads <= 0) {
                convLayers++
                continue
            }
            val swa = slidingWindowPerLayer.getOrNull(i) == true && slidingWindow > 0
            val cells = if (swa) minOf(tokens, slidingWindow) else tokens
            val dim = if (swa) swaHeadDim else headDim
            bytes += 2L * heads * dim * 2L * cells
        }
        if (convKernel > 0 && embeddingLength > 0 && convLayers > 0) {
            bytes += convLayers.toLong() * convKernel * embeddingLength * 4L
        }
        return bytes
    }

    companion object {
        fun fromGguf(info: WeightFileInspector.GgufInfo): AttentionLayout? {
            if (info.architecture?.contains("clip", ignoreCase = true) == true) return null
            return fromCounts(
                blockCount = info.blockCount ?: return null,
                kvHeads = info.kvHeads,
                headCount = info.headCount,
                keyLength = info.keyLength,
                keyLengthSwa = info.keyLengthSwa,
                slidingWindow = info.slidingWindow,
                slidingWindowPattern = info.slidingWindowPattern,
                convKernel = info.shortconvLCache,
                embeddingLength = info.embeddingLength,
                declaredContext = info.contextLength ?: 0,
            )
        }

        fun fromManifest(json: JSONObject): AttentionLayout? {
            if (json.optInt("manifest_version", 0) < 1) return null
            val llm = json.optJSONObject("llm") ?: return null
            return fromCounts(
                blockCount = llm.optInt("block_count", 0),
                kvHeads = llm.intList("attention.head_count_kv"),
                headCount = llm.optInt("attention.head_count", 0).takeIf { it > 0 },
                keyLength = llm.optInt("attention.key_length", 0).takeIf { it > 0 },
                keyLengthSwa = llm.optInt("attention.key_length_swa", 0).takeIf { it > 0 },
                slidingWindow = llm.optInt("attention.sliding_window", 0).takeIf { it > 0 },
                slidingWindowPattern = llm.intList("attention.sliding_window_pattern"),
                convKernel = llm.optInt("shortconv.l_cache", 0).takeIf { it > 0 },
                embeddingLength = llm.optInt("embedding_length", 0).takeIf { it > 0 },
                declaredContext = llm.optInt("context_length", 0),
            )
        }

        private fun fromCounts(
            blockCount: Int,
            kvHeads: List<Int>?,
            headCount: Int?,
            keyLength: Int?,
            keyLengthSwa: Int?,
            slidingWindow: Int?,
            slidingWindowPattern: List<Int>?,
            convKernel: Int?,
            embeddingLength: Int?,
            declaredContext: Int,
        ): AttentionLayout? {
            if (blockCount <= 0 || kvHeads.isNullOrEmpty()) return null
            val heads = when {
                kvHeads.size == blockCount -> kvHeads
                kvHeads.size == 1 && kvHeads[0] > 0 -> List(blockCount) { kvHeads[0] }
                else -> return null
            }
            val dim = when {
                keyLength != null && keyLength > 0 -> keyLength

                headCount != null && headCount > 0 && embeddingLength != null &&
                    embeddingLength > 0 && embeddingLength % headCount == 0 -> embeddingLength / headCount

                else -> return null
            }
            val pattern = slidingWindowPattern?.takeIf { it.size == blockCount }
            val window = slidingWindow ?: 0
            val swa = List(blockCount) { i ->
                pattern != null && pattern[i] != 0 && heads[i] > 0 && window > 0
            }
            return AttentionLayout(
                kvHeadsPerLayer = heads,
                slidingWindowPerLayer = swa,
                headDim = dim,
                swaHeadDim = keyLengthSwa?.takeIf { it > 0 } ?: dim,
                slidingWindow = window,
                convKernel = convKernel ?: 0,
                embeddingLength = embeddingLength ?: 0,
                declaredContext = declaredContext.coerceAtLeast(0),
            )
        }

        private fun JSONObject.intList(key: String): List<Int>? {
            val arr = optJSONArray(key) ?: return optInt(key, 0).takeIf { it > 0 }?.let { listOf(it) }
            if (arr.length() == 0) return null
            return List(arr.length()) { arr.optInt(it, 0) }
        }
    }
}

/** GGUF header, or `llm` in the folder manifest when the header has no layer counts. */
internal data class ModelWeightHeader(
    val layout: AttentionLayout?,
    val weightBytes: Long,
    val declaredContext: Int,
) {
    companion object {
        val EMPTY = ModelWeightHeader(null, 0L, 0)

        fun read(fileUri: String): ModelWeightHeader {
            if (fileUri.isBlank()) return EMPTY
            val file = resolveFile(fileUri)
            if (file != null && file.isFile && file.name.endsWith(".gguf", ignoreCase = true)) {
                val info = try {
                    file.inputStream().buffered().use { WeightFileInspector.inspectGgufInfo(it, file.name) }
                } catch (_: Exception) {
                    null
                }
                val layout = info?.let { AttentionLayout.fromGguf(it) }
                if (layout != null || (info?.contextLength ?: 0) > 0) {
                    return ModelWeightHeader(
                        layout = layout,
                        weightBytes = file.length(),
                        declaredContext = layout?.declaredContext?.takeIf { it > 0 } ?: info?.contextLength ?: 0,
                    )
                }
            }
            val dir = when {
                file == null -> null
                file.isDirectory -> file
                else -> file.parentFile
            } ?: return EMPTY
            val manifest = File(dir, ManifestPackGrouper.MANIFEST_FILE)
            if (!manifest.isFile) return EMPTY
            val json = try {
                JSONObject(manifest.readText())
            } catch (_: Exception) {
                return EMPTY
            }
            val layout = AttentionLayout.fromManifest(json) ?: return EMPTY
            val weightName = json.optJSONObject("entry_points")?.optString("weights").orEmpty()
            val weight = weightName.takeIf { it.isNotBlank() }?.let { File(dir, it) }?.takeIf { it.isFile }
            return ModelWeightHeader(
                layout = layout,
                weightBytes = weight?.length() ?: 0L,
                declaredContext = layout.declaredContext,
            )
        }

        private fun resolveFile(uri: String): File? {
            val decoded = try {
                URLDecoder.decode(uri, "UTF-8")
            } catch (_: Exception) {
                uri
            }
            if (decoded.startsWith("file://") || decoded.startsWith("/")) {
                val path = decoded.removePrefix("file://")
                val direct = File(path)
                if (direct.exists()) return direct
            }
            val canon = ModelFolderUris.getCanonicalPath(decoded)
            if (canon.isBlank()) return null
            val bare = File(canon)
            if (bare.exists()) return bare
            for (prefix in listOf("/storage/emulated/0", "/sdcard")) {
                val nested = File(prefix, canon)
                if (nested.exists()) return nested
            }
            return null
        }
    }
}
