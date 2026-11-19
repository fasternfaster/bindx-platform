package org.bindx.chat.tools

import java.io.File

/** Reads the extracted text of one cached document. Missing text is null. */
internal fun interface DocumentLibrary {
    fun text(docId: String): String?

    /** Source file length. Negative when this library does not know it. */
    fun sourceBytes(docId: String): Long = -1L

    companion object {
        val EMPTY: DocumentLibrary = DocumentLibrary { null }
    }
}

/**
 * One attached document under `attachments/docs/<doc_id>/`.
 * `source` is the file bytes. `text.txt` is the extracted text beside it.
 * A DOCX also stores its images under `images/`.
 * A PDF stores one heading per page in `text.txt`.
 * The folder is removed when that attachment is removed. It is not aged out.
 */
internal class DocumentStore(filesDir: File) : DocumentLibrary {
    private val root = File(filesDir, "attachments/docs")

    fun write(docId: String, kind: DocumentKind, bytes: ByteArray): Int {
        val dir = folder(docId)
        dir.mkdirs()
        try {
            File(dir, SOURCE).writeBytes(bytes)
            val text: String
            val lineCount: Int
            if (kind == DocumentKind.PDF) {
                val pdf = PdfText.extract(bytes)
                text = pdf.text
                lineCount = pdf.lineCount
            } else {
                text = when (kind) {
                    DocumentKind.DOCX -> DocxText.extract(bytes, File(dir, IMAGES))
                    else -> DocumentText.extract(kind, bytes)
                }
                lineCount = DocumentText.linesOf(text).size
            }
            File(dir, TEXT).writeText(text, Charsets.UTF_8)
            File(dir, LINES).writeText(lineCount.toString(), Charsets.UTF_8)
            return lineCount
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
    }

    override fun sourceBytes(docId: String): Long {
        val dir = folderOrNull(docId) ?: return -1L
        val file = File(dir, SOURCE)
        if (!file.isFile) return -1L
        return file.length()
    }

    /** Line count written beside the text at conversion. Negative when it was not cached. */
    fun cachedLineCount(docId: String): Int {
        val dir = folderOrNull(docId) ?: return -1
        val file = File(dir, LINES)
        if (!file.isFile) return -1
        return file.readText(Charsets.UTF_8).trim().toIntOrNull() ?: -1
    }

    override fun text(docId: String): String? {
        val file = textFile(docId) ?: return null
        if (!file.isFile) return null
        return file.readText(Charsets.UTF_8)
    }

    fun exists(docId: String): Boolean = textFile(docId)?.isFile == true

    fun delete(docId: String) {
        val dir = folderOrNull(docId) ?: return
        dir.deleteRecursively()
    }

    fun deleteAll(docIds: Collection<String>) {
        docIds.forEach { delete(it) }
    }

    private fun textFile(docId: String): File? {
        val dir = folderOrNull(docId) ?: return null
        return File(dir, TEXT)
    }

    private fun folder(docId: String): File = folderOrNull(docId) ?: error("Bad document id.")

    /** A document id is the attachment id. Anything else is not a folder name. */
    private fun folderOrNull(docId: String): File? {
        if (!SAFE.matches(docId)) return null
        val dir = File(root, docId)
        if (dir.parentFile != root) return null
        return dir
    }

    companion object {
        private const val SOURCE = "source"
        private const val TEXT = "text.txt"
        private const val LINES = "lines"
        private const val IMAGES = "images"
        private val SAFE = Regex("[A-Za-z0-9-]{1,80}")
    }
}
