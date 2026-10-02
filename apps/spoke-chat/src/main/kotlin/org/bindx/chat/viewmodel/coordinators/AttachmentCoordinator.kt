package org.bindx.chat.viewmodel.coordinators

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.runtime.snapshots.SnapshotStateList
import java.io.BufferedReader
import java.io.InputStreamReader
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.engine.ConversationEngine

class AttachmentCoordinator(
    private val context: Context,
    private val pendingAttachments: SnapshotStateList<AttachmentItem>,
) {
    fun handlePickedUri(uri: Uri) {
        val mime = context.contentResolver.getType(uri).orEmpty()
        val name = displayName(uri).orEmpty()
        val extension = name.substringAfterLast('.', "").lowercase()
        if (mime.startsWith("image/") || extension in IMAGE_EXTENSIONS) {
            handleImageUri(uri)
        } else {
            handleDocumentUri(uri)
        }
    }

    fun handleDocumentUri(uri: Uri) {
        try {
            var fileName: String = "document.txt"
            var fileSize: Long = 0L
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx: Int = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx: Int = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIdx >= 0) fileName = cursor.getString(nameIdx)
                    if (sizeIdx >= 0) fileSize = cursor.getLong(sizeIdx)
                }
            }
            val textBuilder: StringBuilder = StringBuilder()
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BufferedReader(InputStreamReader(stream)).use { reader ->
                    var line: String? = reader.readLine()
                    var count: Int = 0
                    while (line != null && count < 500) {
                        textBuilder.append(line).append("\n")
                        line = reader.readLine()
                        count++
                    }
                }
            }
            if (!ConversationEngine.canAddAttachment(pendingAttachments.size)) {
                Toast.makeText(context, "Up to ${ConversationEngine.MAX_ATTACHMENTS} attachments.", Toast.LENGTH_SHORT).show()
                return
            }
            pendingAttachments.add(
                AttachmentItem(
                    name = fileName,
                    mimeType = "text/plain",
                    uriString = uri.toString(),
                    extractedText = textBuilder.toString(),
                    sizeBytes = fileSize,
                ),
            )
            Toast.makeText(context, "Attached $fileName (${fileSize / 1024} KB)", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Could not read file: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun handleImageUri(
        uri: Uri,
        fromCamera: Boolean = false,
    ) {
        val name = displayName(uri) ?: "Photo_${System.currentTimeMillis()}.jpg"
        val mime = context.contentResolver.getType(uri)?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
        val (kind, label) = resolveImageSource(uri, fromCamera)
        if (!ConversationEngine.canAddAttachment(pendingAttachments.size)) {
            Toast.makeText(context, "Up to ${ConversationEngine.MAX_ATTACHMENTS} attachments.", Toast.LENGTH_SHORT).show()
            return
        }
        pendingAttachments.add(
            AttachmentItem(
                name = name,
                mimeType = mime,
                uriString = uri.toString(),
                sourceKind = kind,
                sourceLabel = label,
            ),
        )
    }

    private fun resolveImageSource(
        uri: Uri,
        fromCamera: Boolean,
    ): Pair<String, String> {
        if (fromCamera) return "camera" to "Camera"
        val relative = queryRelativePath(uri)
        if (!relative.isNullOrBlank()) {
            val folder = relative.trim().trimEnd('/')
            return "gallery" to folder
        }
        val scheme = uri.scheme.orEmpty()
        val host = uri.host.orEmpty()
        return if (scheme == "content" && host.contains("media", ignoreCase = true)) {
            "gallery" to "Gallery"
        } else {
            "files" to "Files"
        }
    }

    private fun queryRelativePath(uri: Uri): String? = try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex("relative_path")
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    } catch (_: Exception) {
        null
    }

    private fun displayName(uri: Uri): String? {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIdx >= 0) {
                return cursor.getString(nameIdx)
            }
        }
        return null
    }

    companion object {
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic")
    }
}
