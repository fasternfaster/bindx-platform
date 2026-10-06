package org.bindx.chat.viewmodel.coordinators

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.runtime.snapshots.SnapshotStateList
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.engine.ConversationEngine

class AttachmentCoordinator(
    private val context: Context,
    private val pendingAttachments: SnapshotStateList<AttachmentItem>,
    private val filesDir: java.io.File = context.filesDir,
) {
    fun handlePickedUri(uri: Uri) {
        val mime = try {
            context.contentResolver?.getType(uri).orEmpty()
        } catch (_: Exception) {
            ""
        }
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
            context.contentResolver?.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx: Int = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx: Int = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIdx >= 0) fileName = cursor.getString(nameIdx)
                    if (sizeIdx >= 0) fileSize = cursor.getLong(sizeIdx)
                }
            }
            val textBuilder: StringBuilder = StringBuilder()
            context.contentResolver?.openInputStream(uri)?.use { stream ->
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
                try {
                    Toast.makeText(context, "Up to ${ConversationEngine.MAX_ATTACHMENTS} attachments.", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {}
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
            try {
                Toast.makeText(context, "Attached $fileName (${fileSize / 1024} KB)", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
        } catch (e: Exception) {
            try {
                Toast.makeText(context, "Could not read file: ${e.message}", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
        }
    }

    fun handleImageUri(
        uri: Uri,
        fromCamera: Boolean = false,
    ) {
        val name = displayName(uri)?.let(::cleanDisplayName)?.takeIf { it.isNotBlank() && !isGuidName(it) }
            ?: "Photo_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())}.jpg"
        val mime = try {
            context.contentResolver?.getType(uri)
        } catch (_: Exception) {
            null
        }?.takeIf { it.startsWith("image/") } ?: run {
            val ext = name.substringAfterLast('.', "").lowercase()
            when (ext) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                else -> "image/jpeg"
            }
        }
        val (kind, label) = resolveImageSource(uri, fromCamera)
        handleImageInternal(uri.toString(), name, mime, kind, label)
    }

    fun handleImageInternal(
        uriString: String,
        name: String,
        mimeType: String,
        sourceKind: String,
        sourceLabel: String?,
    ) {
        if (!ConversationEngine.canAddAttachment(pendingAttachments.size)) {
            try {
                Toast.makeText(context, "Up to ${ConversationEngine.MAX_ATTACHMENTS} attachments.", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
            return
        }
        val (finalUriString, sizeBytes) = persistImageLocally(uriString, name)
        pendingAttachments.add(
            AttachmentItem(
                name = name,
                mimeType = mimeType,
                uriString = finalUriString,
                sizeBytes = sizeBytes,
                sourceKind = sourceKind,
                sourceLabel = sourceLabel,
            ),
        )
    }

    fun persistImageLocally(uriString: String, originalName: String): Pair<String, Long> {
        val attachmentsDir = java.io.File(filesDir, "attachments").apply { mkdirs() }
        val isFile = uriString.startsWith("file://") || uriString.startsWith("/")
        val cleanPath = uriString.removePrefix("file://")
        if (isFile) {
            if (cleanPath.startsWith(attachmentsDir.absolutePath)) {
                val f = java.io.File(cleanPath)
                if (f.exists()) return "file://${f.absolutePath}" to f.length()
            }
        }
        val ext = originalName.substringAfterLast('.', "").takeIf { it.isNotBlank() } ?: "jpg"
        val destFile = java.io.File(attachmentsDir, "att_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.$ext")
        return try {
            val stream = if (isFile) {
                val f = java.io.File(cleanPath)
                if (f.exists() && f.canRead()) java.io.FileInputStream(f) else null
            } else {
                try {
                    context.contentResolver?.openInputStream(android.net.Uri.parse(uriString))
                } catch (_: Exception) {
                    null
                }
            }
            stream?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (destFile.exists() && destFile.length() > 0L) {
                applyExifOrientation(destFile)
                "file://${destFile.absolutePath}" to destFile.length()
            } else {
                destFile.delete()
                uriString to 0L
            }
        } catch (_: Exception) {
            destFile.delete()
            uriString to 0L
        }
    }

    /** Bakes EXIF rotation into the pixels so every renderer shows the photo upright. */
    private fun applyExifOrientation(file: java.io.File) {
        try {
            val orientation = android.media.ExifInterface(file.absolutePath).getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_NORMAL,
            )
            val matrix = android.graphics.Matrix()
            when (orientation) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                android.media.ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
                android.media.ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
                else -> return
            }
            val src = android.graphics.BitmapFactory.decodeFile(file.absolutePath) ?: return
            val rotated = android.graphics.Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
            file.outputStream().use { rotated.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
        } catch (_: Throwable) {
            // Non-image bytes or unavailable platform stubs: keep the copied file as-is.
        }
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
            if (!cursor.moveToFirst()) return null
            val candidates = listOf(OpenableColumns.DISPLAY_NAME, "_display_name", "document_display_name", "orig_display_name", "title")
                .mapNotNull { col -> cursor.getColumnIndex(col).takeIf { it >= 0 }?.let { runCatching { cursor.getString(it) }.getOrNull() } }
                .filter { it.isNotBlank() }
            return candidates.firstOrNull { !isGuidName(cleanDisplayName(it)) } ?: candidates.firstOrNull()
        }
        return null
    }

    
    /** Persist a dictation clip and stage it as a pending audio attachment (SPOKE-07.14). */
    fun attachDictationWav(wavBytes: ByteArray, displayName: String? = null): AttachmentItem? {
        if (wavBytes.size <= 44) return null
        if (!ConversationEngine.canAddAttachment(pendingAttachments.size)) {
            try {
                Toast.makeText(context, "Up to ${ConversationEngine.MAX_ATTACHMENTS} attachments.", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
            return null
        }
        return try {
            val dir = File(filesDir, "dictation").apply { mkdirs() }
            val stamp = System.currentTimeMillis()
            val file = File(dir, "dictation_${stamp}.wav")
            file.writeBytes(wavBytes)
            val n = pendingAttachments.count { it.sourceKind == "dictation" } + 1
            val label = displayName ?: if (n == 1) "dictation.wav" else "dictation_$n.wav"
            val item = AttachmentItem(
                name = label,
                mimeType = "audio/wav",
                uriString = file.toURI().toString(),
                sizeBytes = file.length(),
                sourceKind = "dictation",
                sourceLabel = "Dictation clip",
            )
            pendingAttachments.add(item)
            item
        } catch (e: Exception) {
            try {
                Toast.makeText(context, "Could not save dictation clip: ${e.message}", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
            null
        }
    }

    companion object {
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic")
        private val GUID_PREFIX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}_")

        /** Strips a cache-style `<uuid>_` prefix so users see the original file name. */
        fun cleanDisplayName(name: String): String = name.replaceFirst(GUID_PREFIX, "")

        /** True when the base name (sans extension) is only a UUID, i.e. not a user-meaningful name. */
        fun isGuidName(name: String): Boolean = GUID_ONLY.matches(name.substringBeforeLast('.'))
        private val GUID_ONLY = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    }
}
