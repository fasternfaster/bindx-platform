package org.bindx.chat.tools

import java.io.File
import java.io.InputStream

/** Reads the extracted text of one cached document. Missing text is null. */
internal fun interface DocumentLibrary {
    fun text(docId: String): String?

    /** Source file length. Negative when this library does not know it. */
    fun sourceBytes(docId: String): Long = -1L

    /** Total extracted line count, or negative when unavailable. */
    fun lineCount(docId: String): Int = text(docId)?.let { DocumentText.linesOf(it).size } ?: -1

    /** Streams a line range without loading the full extracted file into memory. */
    fun readLines(
        docId: String,
        startLine: Int,
        maxLines: Int,
        maxChars: Int,
        stopAtHeading: Boolean,
    ): DocumentText.Page? = text(docId)?.let {
        DocumentText.takeSequence(DocumentText.linesOf(it).asSequence(), startLine, maxLines, maxChars, stopAtHeading)
    }

    /** Streams a phrase search without loading the full extracted file into memory. */
    fun search(docId: String, query: String, hitCap: Int): DocumentText.SearchResult? = text(docId)?.let {
        DocumentText.searchSequence(DocumentText.linesOf(it).asSequence(), query, hitCap)
    }

    /** Reads up to [maxChars] of extracted text for tools-off inline paste. */
    fun pasteText(docId: String, maxChars: Int = DocumentText.PASTE_CAP): String? = text(docId)?.let {
        DocumentText.clipPaste(it, maxChars)
    }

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

    fun write(docId: String, kind: DocumentKind, bytes: ByteArray): Int =
        writeFromStream(docId, kind, bytes.inputStream())

    /**
     * Streams [input] to `source` and extracts text directly to `text.txt`.
     * PDFs are parsed with disk-backed PDFBox memory and written page-by-page so large files do not OOM.
     */
    fun writeFromStream(docId: String, kind: DocumentKind, input: InputStream): Int {
        val dir = folder(docId)
        dir.mkdirs()
        try {
            val sourceFile = File(dir, SOURCE)
            sourceFile.outputStream().use { out ->
                input.copyTo(out, STREAM_BUFFER_BYTES)
            }
            val textFile = File(dir, TEXT)
            val lineCount: Int
            if (kind == DocumentKind.PDF) {
                val scratch = File(dir, "tmp")
                lineCount = try {
                    PdfText.extractToFile(sourceFile, textFile, scratch)
                } finally {
                    scratch.deleteRecursively()
                }
            } else {
                val bytes = sourceFile.readBytes()
                val text = when (kind) {
                    DocumentKind.DOCX -> DocxText.extract(bytes, File(dir, IMAGES))
                    else -> DocumentText.extract(kind, bytes)
                }
                lineCount = DocumentText.linesOf(text).size
                textFile.writeText(text, Charsets.UTF_8)
            }
            File(dir, LINES).writeText(lineCount.toString(), Charsets.UTF_8)
            return lineCount
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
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

    override fun lineCount(docId: String): Int {
        val file = textFile(docId) ?: return -1
        if (!file.isFile) return -1
        val cached = cachedLineCount(docId)
        if (cached >= 0) return cached
        return file.bufferedReader(Charsets.UTF_8).useLines { it.count() }
    }

    override fun readLines(
        docId: String,
        startLine: Int,
        maxLines: Int,
        maxChars: Int,
        stopAtHeading: Boolean,
    ): DocumentText.Page? {
        val file = textFile(docId)?.takeIf { it.isFile } ?: return null
        return file.bufferedReader(Charsets.UTF_8).use { reader ->
            DocumentText.takeSequence(reader.lineSequence(), startLine, maxLines, maxChars, stopAtHeading)
        }
    }

    override fun search(docId: String, query: String, hitCap: Int): DocumentText.SearchResult? {
        val file = textFile(docId)?.takeIf { it.isFile } ?: return null
        return file.bufferedReader(Charsets.UTF_8).use { reader ->
            DocumentText.searchSequence(reader.lineSequence(), query, hitCap)
        }
    }

    override fun pasteText(docId: String, maxChars: Int): String? {
        val file = textFile(docId)?.takeIf { it.isFile } ?: return null
        val sb = StringBuilder()
        val buf = CharArray(8 * 1024)
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            while (sb.length <= maxChars) {
                val n = reader.read(buf, 0, minOf(buf.size, maxChars + 1 - sb.length))
                if (n < 0) break
                sb.append(buf, 0, n)
            }
        }
        return DocumentText.clipPaste(sb.toString(), maxChars)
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
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private val SAFE = Regex("[A-Za-z0-9-]{1,80}")
    }
}
