package org.bindx.runtime.storage

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream

/**
 * Zero-copy SAF FD-symlink bridge for TensorFold directory packs (`ENG-01.9.2`).
 *
 * When [modelUri] points to a `file://` path that `:inference_worker` can read directly,
 * returns that directory path as-is. When [modelUri] is a `content://` SAF URI whose
 * POSIX path is blocked by Scoped Storage, opens read-only FDs for each file in the pack
 * (including `tokenizer-compat/`) and creates `/proc/self/fd/<fd>` symlinks inside
 * `cacheDir/tensorfold_saf/<modelId>` so `libtensorfold_vulkan.so` can `open()`/`mmap()`
 * with zero byte copying.
 */
internal class SafTensorFoldBridge(
    private val context: Context,
) {
    companion object {
        private const val TAG = "SafTensorFoldBridge"

        private fun canOpenForRead(file: File): Boolean {
            if (!file.isFile) return false
            return runCatching { FileInputStream(file).use { it.read() } >= -1 }.getOrDefault(false)
        }

        internal fun isDirectlyReadable(dirPath: String?): Boolean {
            if (dirPath.isNullOrBlank()) return false
            val dir = File(dirPath)
            if (!dir.isDirectory) return false
            if (!canOpenForRead(File(dir, "config.json"))) return false
            val tok = File(dir, "tokenizer.json").takeIf { it.isFile }
                ?: File(dir, "tokenizer-compat/tokenizer.json")
            if (!canOpenForRead(tok)) return false
            val firstShard = dir.listFiles()?.firstOrNull {
                it.isFile && it.name.endsWith(".safetensors", ignoreCase = true)
            } ?: return false
            return canOpenForRead(firstShard)
        }
    }

    private val openFds = mutableListOf<ParcelFileDescriptor>()

    fun resolveReadableDirectory(
        modelId: String,
        modelUri: String,
    ): String? {
        closeAll()
        val directPath = TensorFoldPackPath.directory(modelUri)
        if (isDirectlyReadable(directPath)) {
            return directPath
        }
        if (!modelUri.startsWith("content://", ignoreCase = true)) {
            return directPath
        }
        val uri = runCatching { Uri.parse(modelUri) }.getOrNull() ?: return null
        val rootDoc = resolvePackDocumentDir(uri) ?: return null
        val safeId = modelId.replace(Regex("[^a-zA-Z0-9._-]+"), "_").ifBlank { "tensorfold" }
        val stageDir = File(context.cacheDir, "tensorfold_saf/$safeId")
        stageDir.deleteRecursively()
        stageDir.mkdirs()

        return try {
            stageDocumentDir(rootDoc, stageDir, depth = 0)
            if (File(stageDir, "config.json").exists()) {
                Log.i(TAG, "Staged ${openFds.size} SAF FD symlinks for $modelId at ${stageDir.absolutePath}")
                stageDir.absolutePath
            } else {
                closeAll()
                null
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed staging SAF FD symlinks for $modelId: ${t.message}", t)
            closeAll()
            null
        }
    }

    private fun resolvePackDocumentDir(uri: Uri): DocumentFile? {
        val treeDoc = runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull()
        if (treeDoc != null && treeDoc.isDirectory) {
            val treeId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            if (!treeId.isNullOrBlank() && !docId.isNullOrBlank() && docId.startsWith(treeId)) {
                val rel = docId.removePrefix(treeId).trimStart('/')
                val relDir = if (rel.endsWith(".json", ignoreCase = true) || rel.endsWith(".safetensors", ignoreCase = true)) {
                    rel.substringBeforeLast('/', "")
                } else {
                    rel
                }
                var cursor: DocumentFile? = treeDoc
                for (segment in relDir.split('/').filter { it.isNotBlank() }) {
                    cursor = cursor?.findFile(segment)
                }
                if (cursor != null && cursor.isDirectory && cursor.findFile("config.json") != null) {
                    return cursor
                }
            }
            val targetName = TensorFoldPackPath.directory(uri.toString())?.let { File(it).name }
            if (!targetName.isNullOrBlank()) {
                treeDoc.findFile(targetName)?.takeIf { it.isDirectory }?.let { return it }
            }
            if (treeDoc.findFile("config.json") != null) return treeDoc
        }
        val doc = DocumentFile.fromSingleUri(context, uri)
        if (doc != null && doc.isDirectory) return doc
        return doc?.parentFile
    }

    private fun stageDocumentDir(
        dir: DocumentFile,
        targetDir: File,
        depth: Int,
    ) {
        if (depth > 2) return
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            if (child.isDirectory) {
                if (name.equals("tokenizer-compat", ignoreCase = true)) {
                    val subTarget = File(targetDir, name)
                    subTarget.mkdirs()
                    stageDocumentDir(child, subTarget, depth + 1)
                }
                continue
            }
            val pfd = context.contentResolver.openFileDescriptor(child.uri, "r") ?: continue
            openFds.add(pfd)
            val linkPath = File(targetDir, name).absolutePath
            Os.symlink("/proc/self/fd/${pfd.fd}", linkPath)
        }
    }

    fun closeAll() {
        for (pfd in openFds) {
            runCatching { pfd.close() }
        }
        openFds.clear()
    }
}
