package org.bindx.manager.downloader

import androidx.documentfile.provider.DocumentFile

/**
 * Catalog ids whose download folder already holds a finished weight and `bindx.json`.
 * The daemon index is rebuilt on its own schedule, so the suite check mark reads the folder too.
 */
internal fun finishedCatalogDownloadIds(root: DocumentFile, catalogIds: Collection<String>): Set<String> {
    if (catalogIds.isEmpty()) return emptySet()
    val wanted = catalogIds.toSet()
    val found = mutableSetOf<String>()
    val children = runCatching { root.listFiles() }.getOrNull() ?: return emptySet()
    for (dir in children) {
        val id = dir.name ?: continue
        if (id !in wanted || !dir.isDirectory) continue
        val files = runCatching { dir.listFiles() }.getOrNull() ?: continue
        val manifest = files.any { file ->
            file.name.equals(ModelDownloadWorker.MANIFEST_FILE_NAME, ignoreCase = true) && file.length() > 0L
        }
        val weight = files.any { file ->
            val name = file.name ?: return@any false
            !file.isDirectory &&
                !name.equals(ModelDownloadWorker.MANIFEST_FILE_NAME, ignoreCase = true) &&
                !name.endsWith(".partial", ignoreCase = true) &&
                file.length() > 0L
        }
        if (manifest && weight) found += id
    }
    return found
}
