package androidx.documentfile.provider

import android.net.Uri
import java.io.ByteArrayOutputStream

/**
 * In-memory test fake for [DocumentFile] residing in `androidx.documentfile.provider`
 * to access package-private constructor cleanly without mock reflection.
 */
class FakeDocumentFile(
    private val docName: String,
    private val isDirectoryDoc: Boolean,
    var lengthBytes: Long = 0L,
) : DocumentFile(null) {

    val children = mutableListOf<FakeDocumentFile>()
    val outputStream = ByteArrayOutputStream()
    var isDeleted = false

    override fun createFile(mimeType: String, displayName: String): DocumentFile? {
        val file = FakeDocumentFile(displayName, false)
        children.add(file)
        return file
    }

    override fun createDirectory(displayName: String): DocumentFile? {
        val dir = FakeDocumentFile(displayName, true)
        children.add(dir)
        return dir
    }

    override fun getUri(): Uri = Uri.EMPTY
    override fun getName(): String = docName
    override fun getType(): String? = if (isDirectoryDoc) null else "application/octet-stream"
    override fun isDirectory(): Boolean = isDirectoryDoc
    override fun isFile(): Boolean = !isDirectoryDoc
    override fun isVirtual(): Boolean = false
    override fun lastModified(): Long = 0L
    override fun length(): Long = if (outputStream.size() > 0) outputStream.size().toLong() else lengthBytes
    override fun canRead(): Boolean = true
    override fun canWrite(): Boolean = true
    override fun delete(): Boolean {
        isDeleted = true
        return true
    }
    override fun exists(): Boolean = !isDeleted
    override fun listFiles(): Array<DocumentFile> = children.filter { !it.isDeleted }.toTypedArray()
    override fun findFile(displayName: String): DocumentFile? = children.firstOrNull { it.name == displayName && !it.isDeleted }
    override fun renameTo(displayName: String): Boolean = true
}
