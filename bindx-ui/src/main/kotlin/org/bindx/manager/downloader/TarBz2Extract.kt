package org.bindx.manager.downloader

import java.io.InputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/**
 * Unpacks a sherpa-onnx `.tar.bz2` into the model folder.
 * One shared top directory is removed. Paths that leave the folder are skipped.
 */
internal object TarBz2Extract {
    fun isArchiveName(path: String): Boolean {
        val leaf = path.substringAfterLast('/').substringAfterLast('\\')
        return leaf.endsWith(".tar.bz2", ignoreCase = true)
    }

    /**
     * [open] is called twice: once to learn the layout, then once to write.
     * [write] must read [source] to the end of that archive entry.
     */
    fun extract(open: () -> InputStream, write: (relativePath: String, source: InputStream) -> Unit): List<String> {
        val names = mutableListOf<String>()
        open().use { raw ->
            TarArchiveInputStream(BZip2CompressorInputStream(raw)).use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) names += entry.name
                    entry = tar.nextEntry
                }
            }
        }
        val prefix = commonDirectoryPrefix(names)
        val written = mutableListOf<String>()
        open().use { raw ->
            TarArchiveInputStream(BZip2CompressorInputStream(raw)).use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val relative = safeRelativePath(entry.name, prefix)
                        if (relative != null) {
                            write(relative, tar)
                            written += relative
                        }
                    }
                    entry = tar.nextEntry
                }
            }
        }
        return written
    }

    /** `"pack/"` when every file lives under that one directory. */
    internal fun commonDirectoryPrefix(names: List<String>): String {
        val files = names.map { it.replace('\\', '/').trim('/') }.filter { it.isNotEmpty() }
        if (files.isEmpty() || files.any { '/' !in it }) return ""
        val top = files.first().substringBefore('/')
        if (top.isEmpty() || files.any { it.substringBefore('/') != top }) return ""
        return "$top/"
    }

    /** Path inside the model folder, or null when the entry would escape it. */
    internal fun safeRelativePath(rawName: String, stripPrefix: String): String? {
        val slashName = rawName.replace('\\', '/').trim('/')
        if (slashName.isEmpty()) return null
        val prefix = stripPrefix.trim('/')
        val stripped = if (prefix.isNotEmpty() && (slashName == prefix || slashName.startsWith("$prefix/"))) {
            slashName.removePrefix(prefix).trim('/')
        } else {
            slashName
        }
        if (stripped.isEmpty()) return null
        val parts = stripped.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || it.contains(':') || it.contains('\u0000') }) {
            return null
        }
        return parts.joinToString("/")
    }
}
