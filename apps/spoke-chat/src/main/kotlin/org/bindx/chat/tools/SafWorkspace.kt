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

    /**
     * Folder under the picked volume, such as `Documents/Notes`.
     * The internal-storage root is left off. Blank when [uriString] is blank or the
     * pick is the volume root. A tree this cannot map is returned decoded.
     */
    fun folderPath(uriString: String): String {
        if (uriString.isBlank()) return ""
        val docId = treeDocumentId(uriString) ?: return uriString
        return absolutePath(docId)
    }

    private fun treeDocumentId(uriString: String): String? {
        val marker = "/tree/"
        val start = uriString.indexOf(marker)
        if (start < 0) return null
        val encoded = uriString.substring(start + marker.length).substringBefore('/').substringBefore('?')
        if (encoded.isBlank()) return null
        return percentDecode(encoded)
    }

    private fun absolutePath(docId: String): String {
        val colon = docId.indexOf(':')
        if (colon < 0) return docId
        val volume = docId.substring(0, colon)
        val relative = docId.substring(colon + 1)
        if (volume == "raw") {
            val absolute = when {
                relative.startsWith("/") -> relative
                relative.isEmpty() -> ""
                else -> "/$relative"
            }
            return stripPrimaryRoot(absolute)
        }
        if (volume == "home") {
            val trimmed = relative.trim('/')
            return if (trimmed.isEmpty()) "Home" else "Home/$trimmed"
        }
        if (volume != "primary" && !SD_VOLUME.matches(volume)) return docId
        return relative.trim('/')
    }

    private fun stripPrimaryRoot(path: String): String {
        if (path == PRIMARY_ROOT) return ""
        val prefix = "$PRIMARY_ROOT/"
        return if (path.startsWith(prefix)) path.removePrefix(prefix) else path
    }

    private fun percentDecode(raw: String): String {
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '%' && i + 2 < raw.length) {
                val hex = raw.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    bytes.write(hex)
                    i += 3
                    continue
                }
            }
            bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return bytes.toByteArray().toString(Charsets.UTF_8)
    }

    private const val PRIMARY_ROOT = "/storage/emulated/0"
    private val SD_VOLUME = Regex("^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}$")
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
