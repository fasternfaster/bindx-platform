package org.bindx.runtime.engine

import java.io.File
import org.bindx.runtime.storage.LiveSpeechIn
import org.json.JSONObject

/**
 * Folder that holds a QNN image pack or an inpaint pack.
 *
 * The catalog stores a storage-framework URI to one file in the pack, or to the folder.
 * Opening that URI yields `/proc/self/fd/N`, whose parent is not the pack. Decode the URI the
 * same way speech packs are decoded, then step up from a file to its folder.
 *
 * A directory URI cut off at `/document` does not name a pack. When the decoded path is not one,
 * look through the model library for a folder whose manifest id matches.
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

    fun isInpaintPack(dir: File): Boolean {
        val kind = File(dir, "kind.txt")
        if (!kind.isFile) return false
        return try {
            kind.readText().trim().equals("inpaint", ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    /** bindx.json or metadata.json names the three QNN stage binaries. */
    fun isDiffusionPack(dir: File): Boolean {
        val text = readText(File(dir, "bindx.json")) ?: readText(File(dir, "metadata.json")) ?: return false
        val lower = text.lowercase()
        val at = lower.indexOf("\"entry_points\"").takeIf { it >= 0 }
            ?: lower.indexOf("\"model_files\"").takeIf { it >= 0 }
            ?: return false
        val body = lower.substring(at)
        return body.contains("text_encoder") && body.contains("unet") && body.contains("vae") && body.contains(".bin")
    }

    private fun matches(dir: File, label: String): Boolean {
        if (label.isBlank()) return false
        if (sameName(dir.name, label)) return true
        return labelsIn(dir).any { sameName(it, label) }
    }

    private fun labelsIn(dir: File): List<String> {
        val out = ArrayList<String>(4)
        for (name in listOf("bindx.json", "metadata.json")) {
            val text = readText(File(dir, name)) ?: continue
            val json = try {
                JSONObject(text)
            } catch (_: Exception) {
                continue
            }
            for (key in listOf("id", "model_id", "modelId", "display_name", "displayName", "model_name", "name")) {
                val value = json.optString(key)
                if (value.isNotBlank()) out.add(value)
            }
        }
        return out
    }

    private fun sameName(a: String, b: String): Boolean {
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val left = norm(a)
        val right = norm(b)
        return left.isNotEmpty() && left == right
    }

    private fun readText(file: File): String? {
        if (!file.isFile) return null
        return try {
            file.readText().takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private const val EXTERNAL_ROOT = "/sdcard"
}
