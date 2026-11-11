package org.bindx.manager.downloader

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.bindx.manager.ui.model.OptionalFile

/** The other voice filename for a `.safetensors` or `.bin` package path. */
internal fun alternatePackagePath(path: String): String? {
    val slash = path.lastIndexOf('/')
    val leaf = if (slash >= 0) path.substring(slash + 1) else path
    val dir = if (slash >= 0) path.substring(0, slash + 1) else ""
    val altLeaf = when {
        leaf.endsWith(".safetensors", ignoreCase = true) -> leaf.dropLast(".safetensors".length) + ".bin"
        leaf.endsWith(".bin", ignoreCase = true) -> leaf.dropLast(".bin".length) + ".safetensors"
        else -> return null
    }
    return dir + altLeaf
}

/**
 * True when [path] is already stored at [sizeBytes], or the matching voice file of the other
 * extension is stored with a size greater than zero.
 * [storedBytes] returns a negative number when the relative path is absent.
 */
internal fun optionalFilePresent(path: String, sizeBytes: Long, storedBytes: (String) -> Long): Boolean {
    val exact = storedBytes(path)
    if (sizeBytes > 0L && exact >= sizeBytes) return true
    val alt = alternatePackagePath(path) ?: return false
    return storedBytes(alt) > 0L
}

internal fun presentOptionalPaths(files: List<OptionalFile>, storedBytes: (String) -> Long): Set<String> =
    files.filter { optionalFilePresent(it.path, it.sizeBytes, storedBytes) }.map { it.path }.toSet()

/** Add voices when every optional file lives under voices/. Otherwise Add files. */
internal fun optionalAddLabel(paths: Collection<String>): String {
    if (paths.isNotEmpty() && paths.all { it.startsWith("voices/") }) return "Add voices"
    return "Add files"
}

internal data class OptionalFolderScan(val folderFound: Boolean, val present: Set<String>)

/** Reads the catalog model folder under the selected tree. A missing folder is not a miss to re-download. */
internal fun scanOptionalFolder(
    context: Context,
    treeUri: Uri,
    modelId: String,
    files: List<OptionalFile>,
): OptionalFolderScan {
    val root = DocumentFile.fromTreeUri(context, treeUri) ?: return OptionalFolderScan(false, emptySet())
    val dir = root.findFile(modelId)?.takeIf { it.isDirectory } ?: return OptionalFolderScan(false, emptySet())
    val present = presentOptionalPaths(files) { relative ->
        val doc = ModelDownloadWorker.findNestedDocumentFile(dir, relative) ?: return@presentOptionalPaths -1L
        if (doc.isDirectory) -1L else ModelDownloadWorker.storedBytes(context, doc)
    }
    return OptionalFolderScan(true, present)
}
