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

        private const val Q2_PACK_FILE = "experts_q2.bin"

        fun stageDir(context: Context, modelId: String): File {
            val safeId = modelId.replace(Regex("[^a-zA-Z0-9._-]+"), "_").ifBlank { "tensorfold" }
            return File(context.cacheDir, "tensorfold_saf/$safeId")
        }

        fun q2PackFile(context: Context, modelId: String): File =
            File(stageDir(context, modelId), Q2_PACK_FILE)

        fun q2PackSizeBytes(context: Context, modelId: String): Long =
            q2PackFile(context, modelId).takeIf { it.isFile }?.length() ?: 0L

        fun clearQ2Pack(context: Context, modelId: String): Boolean {
            val dir = stageDir(context, modelId)
            val mainDeleted = !File(dir, Q2_PACK_FILE).exists() || File(dir, Q2_PACK_FILE).delete()
            val tmpFile = File(dir, "$Q2_PACK_FILE.tmp")
            if (tmpFile.exists()) tmpFile.delete()
            return mainDeleted
        }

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
        val stageDir = stageDir(context, modelId)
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
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        if (!docId.isNullOrBlank()) {
            val parentDocId = if (docId.endsWith(".json", ignoreCase = true) || docId.endsWith(".safetensors", ignoreCase = true)) {
                docId.substringBeforeLast('/')
            } else {
                docId
            }
            val dirUri = runCatching { DocumentsContract.buildDocumentUriUsingTree(uri, parentDocId) }.getOrNull()
            if (dirUri != null) {
                DocumentFile.fromTreeUri(context, dirUri)?.takeIf { it.isDirectory }?.let { return it }
            }
        }
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        val treeUri = if (!treeId.isNullOrBlank() && !uri.authority.isNullOrBlank()) {
            DocumentsContract.buildTreeDocumentUri(uri.authority, treeId)
        } else {
            uri
        }
        val treeDoc = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
        if (treeDoc != null && treeDoc.isDirectory) {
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
        val parent = doc?.parentFile
        if (parent == null) {
            Log.w(TAG, "resolvePackDocumentDir returned null for $uri")
        }
        return parent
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
            val targetFile = File(targetDir, name)
            val isSymlink = runCatching {
                android.system.OsConstants.S_ISLNK(Os.lstat(targetFile.absolutePath).st_mode)
            }.getOrDefault(false)
            if (isSymlink) {
                targetFile.delete()
            }
            if (name.endsWith(".safetensors", ignoreCase = true)) {
                if (targetFile.exists()) {
                    targetFile.delete()
                }
                val pfd = context.contentResolver.openFileDescriptor(child.uri, "r") ?: continue
                openFds.add(pfd)
                Os.symlink("/proc/self/fd/${pfd.fd}", targetFile.absolutePath)
            } else {
                val expectedLen = child.length()
                if (expectedLen <= 0L || !targetFile.isFile || targetFile.length() != expectedLen) {
                    context.contentResolver.openInputStream(child.uri)?.use { input ->
                        targetFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                }
            }
        }
    }

    fun closeAll() {
        for (pfd in openFds) {
            runCatching { pfd.close() }
        }
        openFds.clear()
    }
}
