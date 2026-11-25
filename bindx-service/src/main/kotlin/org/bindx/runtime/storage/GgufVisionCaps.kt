package org.bindx.runtime.storage

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * Vision token/patch geometry extracted from a GGUF mmproj or base weight file header.
 * Never inspects filenames or model names; reads `clip.vision.*` and `clip.projector_type` metadata.
 */
internal object GgufVisionCaps {
    private const val PREFS_NAME = "gguf_vision_caps"

    data class VisionGeometry(
        val patchPx: Int,
        val minTokens: Int,
        val maxTokens: Int,
        val imageSize: Int = 0,
    ) {
        val isDynamicTokenBudget: Boolean
            get() = patchPx > 0 && maxTokens > 0
    }

    private data class Cached(val length: Long, val modified: Long, val value: VisionGeometry?)

    private val cache = ConcurrentHashMap<String, Cached>()

    fun fromGgufInfo(info: WeightFileInspector.GgufInfo): VisionGeometry? {
        val patchSize = info.visionPatchSize?.takeIf { it > 0 } ?: return null
        val mergeSize = (
            info.visionSpatialMergeSize?.takeIf { it > 0 }
                ?: when (info.projectorType?.lowercase()) {
                    "gemma4v" -> 3
                    "qwen2vl", "qwen25vl", "qwen3vl", "ling3vl", "lfm3vl", "sensenova_u1" -> 2
                    else -> 1
                }
            )
        val patchPx = patchSize * mergeSize
        val patchArea = patchPx.toLong() * patchPx.toLong()
        if (patchArea <= 0L) return null

        val minPixels = info.visionImageMinPixels?.takeIf { it > 0L }
        val maxPixels = info.visionImageMaxPixels?.takeIf { it > 0L }
        if (minPixels != null || maxPixels != null) {
            val minTokens = ((minPixels ?: patchArea) / patchArea).toInt().coerceAtLeast(1)
            val maxTokens = ((maxPixels ?: (minPixels ?: patchArea)) / patchArea).toInt().coerceAtLeast(minTokens)
            return VisionGeometry(
                patchPx = patchPx,
                minTokens = minTokens,
                maxTokens = maxTokens,
                imageSize = info.visionImageSize ?: 0,
            )
        }

        return when (info.projectorType?.lowercase()) {
            "gemma4v", "gemma4uv" -> VisionGeometry(
                patchPx = patchPx,
                minTokens = 70,
                maxTokens = 1120,
                imageSize = info.visionImageSize ?: 0,
            )
            "qwen2vl", "qwen25vl", "qwen3vl", "ling3vl" -> VisionGeometry(
                patchPx = patchPx,
                minTokens = 8,
                maxTokens = 4096,
                imageSize = info.visionImageSize ?: 0,
            )
            else -> VisionGeometry(
                patchPx = 0,
                minTokens = 0,
                maxTokens = 0,
                imageSize = info.visionImageSize ?: 0,
            ).takeIf { it.imageSize > 0 }
        }
    }

    @Synchronized
    fun inspect(context: Context, model: LocalModelEntity): VisionGeometry? {
        val webApi = model.isCloud || model.fileUriString.startsWith("webapi://")
        if (webApi) return null
        val targetUri = model.pairedProjectorUriString?.takeIf { it.isNotBlank() } ?: model.fileUriString
        if (targetUri.isBlank()) return null
        return inspectUri(context, targetUri)
    }

    @Synchronized
    fun inspectUri(context: Context, uriString: String): VisionGeometry? {
        val prefs = runCatching { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
        val file = plainFile(uriString)
        if (file != null) {
            val len = file.length()
            val mod = file.lastModified()
            val hit = cache[uriString]
            if (hit != null && hit.length == len && hit.modified == mod) {
                return hit.value
            }
            val plainKey = plainPrefsKey(uriString)
            val rawPlain = prefs?.getString(plainKey, null)
            if (rawPlain != null) {
                val parts = rawPlain.split('|', limit = 3)
                if (parts.size == 3 && parts[0].toLongOrNull() == len && parts[1].toLongOrNull() == mod) {
                    val persisted = decodePrefs(parts[2])
                    cache[uriString] = Cached(len, mod, persisted)
                    return persisted
                }
            }
            val value = read(context, uriString)
            cache[uriString] = Cached(len, mod, value)
            prefs?.edit()?.putString(plainKey, "$len|$mod|${encodePrefs(value)}")?.apply()
            return value
        }
        cache[uriString]?.let { return it.value }
        if (prefs != null && prefs.contains(uriString)) {
            val persisted = decodePrefs(prefs.getString(uriString, null))
            cache[uriString] = Cached(-1L, -1L, persisted)
            return persisted
        }
        val value = read(context, uriString)
        cache[uriString] = Cached(-1L, -1L, value)
        prefs?.edit()?.putString(uriString, encodePrefs(value))?.apply()
        return value
    }

    private fun plainPrefsKey(uriString: String): String = "file:$uriString"

    private fun read(context: Context, uriString: String): VisionGeometry? {
        val opened = open(context, uriString) ?: return null
        val info = opened.first.use {
            WeightFileInspector.inspectGgufInfo(it, opened.second)
        } ?: return null
        return fromGgufInfo(info)
    }

    private fun encodePrefs(value: VisionGeometry?): String = if (value == null) {
        "none"
    } else {
        "${value.patchPx},${value.minTokens},${value.maxTokens},${value.imageSize}"
    }

    private fun decodePrefs(raw: String?): VisionGeometry? {
        if (raw.isNullOrBlank() || raw == "none") return null
        val parts = raw.split(',')
        if (parts.size != 4) return null
        return VisionGeometry(
            patchPx = parts[0].toIntOrNull() ?: return null,
            minTokens = parts[1].toIntOrNull() ?: return null,
            maxTokens = parts[2].toIntOrNull() ?: return null,
            imageSize = parts[3].toIntOrNull() ?: return null,
        )
    }

    private fun plainFile(uriString: String): File? = when {
        uriString.startsWith("content://") -> null
        uriString.startsWith("file://") -> Uri.parse(uriString).path?.let { File(it) }?.takeIf { it.isFile }
        else -> File(uriString).takeIf { it.isFile }
    }

    private fun open(context: Context, uriString: String): Pair<InputStream, String>? {
        val name = uriString.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('\\')
        if (!name.endsWith(".gguf", ignoreCase = true)) return null
        return try {
            val stream = when {
                uriString.startsWith("content://") || uriString.startsWith("file://") ->
                    context.contentResolver.openInputStream(Uri.parse(uriString))
                else -> File(uriString).takeIf { it.isFile }?.inputStream()
            } ?: return null
            stream to name
        } catch (_: Exception) {
            null
        }
    }
}
