package org.bindx.chat.tools

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.IOException

/** The one SAF tree the user picked. The model never sees this URI. */
internal object SafWorkspace {
    private const val FLAGS =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    fun held(context: Context, uriString: String): Boolean {
        if (uriString.isBlank()) return false
        return context.contentResolver.persistedUriPermissions.any { grant ->
            grant.uri.toString() == uriString && grant.isReadPermission
        }
    }

    fun take(context: Context, uri: Uri): Boolean = try {
        context.contentResolver.takePersistableUriPermission(uri, FLAGS)
        true
    } catch (_: SecurityException) {
        false
    }

    fun release(context: Context, uriString: String) {
        if (uriString.isBlank()) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(Uri.parse(uriString), FLAGS)
        }
    }

    fun open(context: Context, uriString: String): WorkspaceEntry? {
        if (!held(context, uriString)) return null
        val doc = DocumentFile.fromTreeUri(context, Uri.parse(uriString)) ?: return null
        if (!doc.exists() || !doc.isDirectory) return null
        return SafWorkspaceEntry(doc, context.contentResolver)
    }

    fun displayName(context: Context, uri: Uri): String =
        DocumentFile.fromTreeUri(context, uri)?.name?.takeIf { it.isNotBlank() } ?: "Folder"
}

internal class SafWorkspaceEntry(
    private val file: DocumentFile,
    private val resolver: ContentResolver,
) : WorkspaceEntry {
    override val name: String get() = file.name.orEmpty()
    override val isDirectory: Boolean get() = file.isDirectory

    override fun children(): List<WorkspaceEntry> =
        file.listFiles().mapNotNull { child ->
            if (child.name.isNullOrEmpty()) null else SafWorkspaceEntry(child, resolver)
        }

    override fun child(name: String): WorkspaceEntry? {
        val found = file.findFile(name) ?: return null
        return SafWorkspaceEntry(found, resolver)
    }

    override fun byteLength(): Long = file.length()

    override fun readBytes(maxBytes: Int): ByteArray {
        val input = resolver.openInputStream(file.uri) ?: throw IOException("no stream")
        input.use { stream ->
            val buf = ByteArray(maxBytes)
            var off = 0
            while (off < maxBytes) {
                val n = stream.read(buf, off, maxBytes - off)
                if (n < 0) break
                off += n
            }
            return if (off == buf.size) buf else buf.copyOf(off)
        }
    }

    override fun writeText(text: String): Boolean {
        val output = resolver.openOutputStream(file.uri, "wt") ?: return false
        output.use { stream -> stream.write(text.toByteArray(Charsets.UTF_8)) }
        return true
    }

    override fun addFile(name: String): WorkspaceEntry? {
        // The display name is the segment the model asked for, extension included.
        val created = file.createFile("text/plain", name) ?: return null
        return SafWorkspaceEntry(created, resolver)
    }

    override fun addDirectory(name: String): WorkspaceEntry? {
        val created = file.createDirectory(name) ?: return null
        return SafWorkspaceEntry(created, resolver)
    }
}
