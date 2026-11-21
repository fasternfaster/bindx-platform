package org.bindx.manager.downloader

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject

/**
 * Writes a confirmed Hugging Face repo into the sidecar beside the weight
 * so the next Model Details open does not search again.
 */
internal object RepoSidecar {
    fun merge(existing: String?, repo: String, downloadUrl: String, modelId: String, fileName: String): String {
        val fresh = existing.isNullOrBlank()
        val obj = if (fresh) JSONObject() else JSONObject(existing)
        obj.put("hf_repo", repo)
        obj.put("download_url", downloadUrl)
        if (!obj.has("id") && modelId.isNotBlank()) obj.put("id", modelId)
        if (fresh) {
            obj.put("manifest_version", 1)
            if (fileName.isNotBlank()) {
                obj.put("entry_points", JSONObject().put("model", fileName))
            }
        }
        return obj.toString()
    }

    fun save(
        context: Context,
        treeUri: Uri,
        modelId: String,
        fileName: String,
        repo: String,
        downloadUrl: String,
    ): Boolean {
        if (repo.isBlank() || downloadUrl.isBlank() || fileName.isBlank()) return false
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return false
        val named = root.findFile(modelId)?.takeIf { it.isDirectory }
        val folder = when {
            named != null && (named.findFile(fileName) != null || named.findFile("bindx.json") != null) -> named
            else -> findWeight(root, fileName, 0)?.parentFile
        } ?: return false
        return write(context, folder, modelId, fileName, repo, downloadUrl)
    }

    private fun write(
        context: Context,
        folder: DocumentFile,
        modelId: String,
        fileName: String,
        repo: String,
        downloadUrl: String,
    ): Boolean {
        val stem = fileName.substringBeforeLast('.')
        val existing = folder.findFile("bindx.json")
            ?: stem.takeIf { it.isNotBlank() }?.let { folder.findFile("$it.json") }
        val target = existing ?: folder.createFile("application/json", "bindx.json") ?: return false
        // A failed read must not replace a sidecar we could not see.
        val current = if (existing != null) {
            runCatching {
                context.contentResolver.openInputStream(target.uri)?.use { it.bufferedReader().readText() }
            }.getOrNull() ?: return false
        } else {
            null
        }
        val merged = runCatching {
            merge(current, repo, downloadUrl, modelId, fileName)
        }.getOrNull() ?: return false
        return runCatching {
            context.contentResolver.openOutputStream(target.uri, "wt")?.use { stream ->
                stream.write(merged.toByteArray(Charsets.UTF_8))
            } != null
        }.getOrDefault(false)
    }

    private fun findWeight(dir: DocumentFile, fileName: String, depth: Int): DocumentFile? {
        if (depth > 4) return null
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return null
        children.firstOrNull { !it.isDirectory && it.name.equals(fileName, ignoreCase = true) }?.let { return it }
        for (child in children) {
            if (!child.isDirectory) continue
            findWeight(child, fileName, depth + 1)?.let { return it }
        }
        return null
    }
}
