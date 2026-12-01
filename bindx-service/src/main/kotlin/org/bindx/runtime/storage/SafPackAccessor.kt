package org.bindx.runtime.storage

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File
import java.io.InputStream

/**
 * Read-only accessor for a multi-file model pack directory backed by either a directly
 * readable filesystem directory or an Android Storage Access Framework (SAF) tree/document URI.
 */
class SafPackAccessor private constructor(
    private val context: Context?,
    private val dirFile: File?,
    private val treeUri: Uri?,
    private val baseDocId: String?,
) {
    data class Entry(
        val name: String,
        val relPath: String,
    )

    companion object {
        private val KNOWN_FILE_EXTENSIONS = setOf(
            "json",
            "onnx",
            "bin",
            "gguf",
            "litertlm",
            "tflite",
            "txt",
            "safetensors",
            "vocab",
            "model",
        )

        internal fun forDirectory(
            context: Context?,
            dir: File,
        ): SafPackAccessor = SafPackAccessor(context, dir.takeIf { it.isDirectory && it.canRead() }, null, null)

        fun fromUri(
            context: Context,
            packUri: Uri?,
        ): SafPackAccessor {
            if (packUri == null) {
                return SafPackAccessor(context, null, null, null)
            }

            // Direct readable filesystem path first (zero-overhead for local/test/debug paths).
            val rawUri = packUri.toString()
            val directPath = packUri.path
            val directDir = directPath?.takeIf { packUri.scheme == "file" || packUri.scheme == null }
                ?.let { p -> File(p).let { if (it.isDirectory) it else it.parentFile } }
                ?.takeIf { it.isDirectory && it.canRead() }
            if (directDir != null) {
                return SafPackAccessor(context, directDir, null, null)
            }

            val canon = ModelFolderUris.getCanonicalPath(rawUri)
            var canonDir: File? = null
            if (canon.isNotBlank()) {
                for (prefix in listOf("/sdcard", "/storage/emulated/0")) {
                    val candidate = File("$prefix/$canon").let { if (it.isDirectory) it else it.parentFile }
                    if (candidate != null && candidate.isDirectory && candidate.canRead()) {
                        canonDir = candidate
                        break
                    }
                }
            }

            if (DocumentsContract.isTreeUri(packUri)) {
                val rawDocId = runCatching { DocumentsContract.getDocumentId(packUri) }
                    .getOrElse { DocumentsContract.getTreeDocumentId(packUri) }
                val baseDocId = if (isDocumentFile(context, packUri, rawDocId)) {
                    rawDocId.substringBeforeLast('/', rawDocId)
                } else {
                    rawDocId
                }
                return SafPackAccessor(context, canonDir, packUri, baseDocId)
            }

            return SafPackAccessor(context, canonDir, null, null)
        }

        private fun isDocumentFile(
            context: Context,
            treeUri: Uri,
            docId: String,
        ): Boolean {
            val mime = runCatching {
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                context.contentResolver.query(
                    docUri,
                    arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()
            if (mime != null) {
                return mime != DocumentsContract.Document.MIME_TYPE_DIR
            }
            val ext = docId.substringAfterLast('/', docId).substringAfterLast('.', "").lowercase()
            return ext in KNOWN_FILE_EXTENSIONS
        }

        internal fun normalizeRelPath(relPath: String): String? {
            val trimmed = relPath.trim().replace('\\', '/').trim('/')
            if (trimmed.isEmpty()) return ""
            val parts = trimmed.split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.any { it == ".." }) return null
            return parts.joinToString("/")
        }
    }

    fun resolveReadableFile(relPath: String): File? {
        val clean = normalizeRelPath(relPath) ?: return null
        val base = dirFile ?: return null
        val target = if (clean.isEmpty()) base else File(base, clean)
        return target.takeIf { it.exists() && it.canRead() }
    }

    private fun resolveSafUri(clean: String): Uri? {
        val tree = treeUri ?: return null
        val base = baseDocId ?: return null
        val docId = if (clean.isEmpty()) base else "$base/$clean"
        return DocumentsContract.buildDocumentUriUsingTree(tree, docId)
    }

    fun resolveUri(relPath: String): Uri? {
        val clean = normalizeRelPath(relPath) ?: return null
        resolveReadableFile(clean)?.let { return Uri.fromFile(it) }
        return resolveSafUri(clean)
    }

    fun exists(relPath: String): Boolean {
        if (resolveReadableFile(relPath) != null) return true
        return runCatching { openInputStream(relPath)?.use { true } == true }.getOrDefault(false)
    }

    fun openInputStream(relPath: String): InputStream? {
        val clean = normalizeRelPath(relPath) ?: return null
        resolveReadableFile(clean)?.let { file ->
            if (file.isFile) {
                runCatching { return file.inputStream() }
            }
        }
        val uri = resolveSafUri(clean) ?: return null
        return runCatching { context?.contentResolver?.openInputStream(uri) }.getOrNull()
    }

    fun openFileDescriptor(relPath: String): ParcelFileDescriptor? {
        val clean = normalizeRelPath(relPath) ?: return null
        resolveReadableFile(clean)?.let { file ->
            if (file.isFile) {
                runCatching {
                    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                }
            }
        }
        val uri = resolveSafUri(clean) ?: return null
        return runCatching { context?.contentResolver?.openFileDescriptor(uri, "r") }.getOrNull()
    }

    fun readText(relPath: String): String? =
        openInputStream(relPath)?.use { it.bufferedReader().readText() }

    fun listFiles(relDir: String = ""): List<Entry> {
        val clean = normalizeRelPath(relDir) ?: return emptyList()
        if (dirFile != null) {
            val target = if (clean.isEmpty()) dirFile else File(dirFile, clean)
            if (target.exists() && target.isDirectory && target.canRead()) {
                val entries = target.listFiles().orEmpty()
                    .filter { it.isFile }
                    .map { f ->
                        val rp = if (clean.isEmpty()) f.name else "$clean/${f.name}"
                        Entry(name = f.name, relPath = rp)
                    }
                if (entries.isNotEmpty() || treeUri == null) return entries
            } else if (treeUri == null) {
                return emptyList()
            }
        }

        val tree = treeUri ?: return emptyList()
        val base = baseDocId ?: return emptyList()
        val dirDocId = if (clean.isEmpty()) base else "$base/$clean"
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirDocId)
        val result = mutableListOf<Entry>()
        runCatching {
            context?.contentResolver?.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0) ?: continue
                    val mime = cursor.getString(1)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val rp = if (clean.isEmpty()) name else "$clean/$name"
                    result.add(Entry(name = name, relPath = rp))
                }
            }
        }
        return result
    }

    fun fileSize(relPath: String): Long? {
        val clean = normalizeRelPath(relPath) ?: return null
        resolveReadableFile(clean)?.let { file ->
            if (file.isFile) return file.length()
        }
        val uri = resolveSafUri(clean) ?: return null
        return runCatching {
            context?.contentResolver?.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }.getOrNull()
    }

    fun stageFile(context: Context, packKey: String, relPath: String): File? {
        val clean = normalizeRelPath(relPath) ?: return null
        resolveReadableFile(clean)?.let { file ->
            if (file.isFile && runCatching { file.inputStream().use { true } }.getOrDefault(false)) {
                return file
            }
        }
        val stageDir = File(context.cacheDir, "saf_pack_stage/${sha256Prefix16(packKey)}")
        val target = File(stageDir, clean)
        val expectedSize = fileSize(clean)
        if (target.isFile && expectedSize != null && expectedSize > 0L && target.length() == expectedSize) {
            return target
        }
        val input = openInputStream(clean) ?: return null
        return runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, ".${target.name}.tmp")
            input.use { src ->
                tmp.outputStream().use { dst -> src.copyTo(dst) }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            target.takeIf { it.isFile }
        }.getOrNull()
    }

    fun stageDirectoryFiles(context: Context, packKey: String, relDir: String): File? {
        val clean = normalizeRelPath(relDir) ?: return null
        val entries = listFiles(clean)
        if (entries.isEmpty()) return null
        var dir: File? = null
        for (entry in entries) {
            val staged = stageFile(context, packKey, entry.relPath) ?: return null
            if (dir == null) dir = staged.parentFile
        }
        return dir
    }

    private fun sha256Prefix16(value: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
