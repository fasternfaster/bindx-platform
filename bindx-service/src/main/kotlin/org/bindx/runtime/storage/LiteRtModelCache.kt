package org.bindx.runtime.storage

import android.content.Context
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * LiteRT cache byte total extracted from [SafModelLoader]. Behavior unchanged.
 */
internal object LiteRtModelCache {
    fun sizeBytes(
        context: Context,
        model: LocalModelEntity,
    ): Long {
        val clean = model.fileUriString.lowercase()
        val isLiteRt = clean.endsWith(".litertlm") || clean.endsWith(".tflite")
        if (!isLiteRt) return 0L

        val dirsToCheck =
            listOfNotNull(
                context.cacheDir?.let { java.io.File(it, "litert_cache") }?.takeIf { it.exists() && it.isDirectory },
                context.cacheDir?.takeIf { it.exists() && it.isDirectory },
                context.filesDir?.let { java.io.File(it, "litert_cache") }?.takeIf { it.exists() && it.isDirectory },
                context.filesDir?.takeIf { it.exists() && it.isDirectory },
            ).distinct()

        val rawFileName = ModelFolderUris.decodeUri(model.fileUriString).substringAfterLast('/')
        val baseName = rawFileName.substringBeforeLast('.')
        val searchTokens =
            listOf(
                model.modelId,
                baseName,
                model.displayName,
                model.displayName.replace(" ", "_"),
                model.displayName.replace(" ", "-"),
                model.displayName.filter { it.isLetterOrDigit() },
            ).filter { it.isNotBlank() && it.length >= 3 }.map { it.lowercase() }.distinct()

        var totalBytes = 0L
        val countedFiles = mutableSetOf<String>()

        for (dir in dirsToCheck) {
            val files = dir.listFiles() ?: continue
            for (file in files) {
                if (file.isDirectory) continue
                val fname = file.name.lowercase()
                if (fname.endsWith(".litertlm") || fname.endsWith(".tflite")) continue
                if (searchTokens.any { fname.contains(it) }) {
                    if (countedFiles.add(file.absolutePath)) {
                        totalBytes += file.length()
                    }
                }
            }
        }
        return totalBytes
    }
}
