package org.bindx.runtime.engine

import java.io.File
import org.bindx.runtime.storage.LiveSpeechIn
import org.bindx.runtime.storage.ManifestPackGrouper

/**
 * Folder that holds a QNN image pack or an EPContext inpaint pack, resolved strictly via `bindx.json`.
 *
 * The catalog stores a storage-framework URI to one file in the pack, or to the folder.
 * Opening that URI yields `/proc/self/fd/N`, whose parent is not the pack. Decode the URI the
 * same way speech packs are decoded, then step up from a file to its folder.
 *
 * A directory URI cut off at `/document` does not name a pack. When the decoded path is not one,
 * look through the model library for a folder whose `bindx.json` manifest id matches.
 */
internal object DiffusionPackPath {
    fun directory(modelUri: String): String? {
        val path = LiveSpeechIn.decodeUriToPath(modelUri) ?: return null
        val file = File(path)
        val name = file.name
        val dir =
            if (name.endsWith(".bin", ignoreCase = true) || name.endsWith(".json", ignoreCase = true)) {
                file.parentFile
            } else {
                file
            } ?: return null
        val dirPath = dir.path
        if (dirPath.isBlank() || dirPath == File(EXTERNAL_ROOT).path) return null
        return dirPath
    }

    /**
     * Pack folder for this catalog row. [packsRoot] is only searched when [modelUri] does not
     * already decode to a pack (the shared `/document` URI).
     */
    fun resolve(
        modelUri: String,
        modelId: String = "",
        displayName: String = "",
        packsRoot: File = File(EXTERNAL_ROOT, "Documents/LLM Models"),
    ): String? {
        directory(modelUri)?.let { path ->
            val dir = File(path)
            if (isImagePack(dir)) return dir.path
        }
        if (!packsRoot.isDirectory) return null
        val packs = packsRoot.listFiles()?.filter { it.isDirectory && isImagePack(it) }.orEmpty()
        if (packs.isEmpty()) return null
        return packs.firstOrNull { matches(it, modelId) }?.path
            ?: packs.firstOrNull { matches(it, displayName) }?.path
    }

    fun isImagePack(dir: File): Boolean = isInpaintPack(dir) || isDiffusionPack(dir)

    fun isInpaintPack(dir: File): Boolean = ManifestPackGrouper.isInpaintPack(dir)

    fun isInpaintPack(context: android.content.Context, modelUri: String): Boolean = runCatching {
        val uri = android.net.Uri.parse(modelUri)
        ManifestPackGrouper.isInpaintPack(org.bindx.runtime.storage.SafPackAccessor.fromUri(context, uri))
    }.getOrDefault(false)

    fun isDiffusionPack(dir: File): Boolean = ManifestPackGrouper.isQnnDiffusionPack(dir)

    fun isDiffusionPack(context: android.content.Context, modelUri: String): Boolean = runCatching {
        val uri = android.net.Uri.parse(modelUri)
        ManifestPackGrouper.isQnnDiffusionPack(org.bindx.runtime.storage.SafPackAccessor.fromUri(context, uri))
    }.getOrDefault(false)

    private fun matches(dir: File, label: String): Boolean {
        if (label.isBlank()) return false
        if (sameName(dir.name, label)) return true
        return labelsIn(dir).any { sameName(it, label) }
    }

    private fun labelsIn(dir: File): List<String> {
        val json = ManifestPackGrouper.readManifestJson(dir) ?: return emptyList()
        val out = ArrayList<String>(4)
        for (key in listOf("id", "model_id", "modelId", "display_name", "displayName", "model_name", "name")) {
            val value = json.optString(key)
            if (value.isNotBlank()) out.add(value)
        }
        return out
    }

    private fun sameName(a: String, b: String): Boolean {
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val left = norm(a)
        val right = norm(b)
        return left.isNotEmpty() && left == right
    }

    private const val EXTERNAL_ROOT = "/sdcard"
}
