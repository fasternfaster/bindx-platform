package org.bindx.runtime.common.attachment

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Shared image attachment metadata and local persistence utility used by
 * Spoke Chat (`AttachmentCoordinator`) and Model Manager Vision Playground (`ENG-13.2`).
 */
data class ImageAttachmentMeta(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val mimeType: String,
    val uriString: String,
    val sizeBytes: Long = 0L,
    val sourceKind: String = "gallery",
    val sourceLabel: String? = "Gallery",
)

object ImageAttachmentHelper {
    const val MAX_ATTACHMENTS = 10

    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic")
    private val GUID_PREFIX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}_")
    private val GUID_ONLY = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val GUID_SUBSTRING = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val HEX_HASH_ONLY = Regex("^[0-9a-fA-F]{16,}$")

    /** Strips a cache-style `<uuid>_` prefix so users see the original file name. */
    fun cleanDisplayName(name: String): String = name.replaceFirst(GUID_PREFIX, "")

    /** True when the base name (sans extension) is only a UUID, contains a cache UUID, or is a long hex hash. */
    fun isGuidName(name: String): Boolean {
        val base = name.substringBeforeLast('.')
        return GUID_ONLY.matches(base) || GUID_SUBSTRING.containsMatchIn(base) || HEX_HASH_ONLY.matches(base)
    }

    fun canAddAttachment(currentCount: Int, maxAttachments: Int = MAX_ATTACHMENTS): Boolean = currentCount < maxAttachments

    fun inferMimeType(context: Context, uri: Uri, fileName: String): String {
        val resolved = try {
            context.contentResolver?.getType(uri)
        } catch (_: Exception) {
            null
        }?.takeIf { it.startsWith("image/") }
        if (resolved != null) return resolved
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }
    }

    fun resolveDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver?.query(uri, null, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                val candidates = listOf(
                    OpenableColumns.DISPLAY_NAME,
                    "_display_name",
                    "document_display_name",
                    "orig_display_name",
                    "title",
                )
                    .mapNotNull { col ->
                        cursor.getColumnIndex(col).takeIf { it >= 0 }?.let {
                            runCatching { cursor.getString(it) }.getOrNull()
                        }
                    }
                    .filter { it.isNotBlank() }
                candidates.firstOrNull { !isGuidName(cleanDisplayName(it)) } ?: candidates.firstOrNull()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun resolveImageName(context: Context, uri: Uri): String = resolveDisplayName(context, uri)
        ?.let(::cleanDisplayName)
        ?.takeIf { it.isNotBlank() && !isGuidName(it) }
        ?: "Photo_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"

    fun resolveImageSource(context: Context, uri: Uri, fromCamera: Boolean = false): Pair<String, String> {
        if (fromCamera) return "camera" to "Camera"
        val relative = queryRelativePath(context, uri)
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

    private fun queryRelativePath(context: Context, uri: Uri): String? = try {
        context.contentResolver?.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex("relative_path")
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    } catch (_: Exception) {
        null
    }

    fun persistImageLocally(
        context: Context,
        filesDir: File,
        uriString: String,
        originalName: String,
    ): Pair<String, Long> {
        val attachmentsDir = File(filesDir, "attachments").apply { mkdirs() }
        val isFile = uriString.startsWith("file://") || uriString.startsWith("/")
        val cleanPath = uriString.removePrefix("file://")
        if (isFile && cleanPath.startsWith(attachmentsDir.absolutePath)) {
            val f = File(cleanPath)
            if (f.exists()) return "file://${f.absolutePath}" to f.length()
        }
        val ext = originalName.substringAfterLast('.', "").takeIf { it.isNotBlank() } ?: "jpg"
        val destFile = File(attachmentsDir, "att_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.$ext")
        return try {
            val stream = if (isFile) {
                val f = File(cleanPath)
                if (f.exists() && f.canRead()) FileInputStream(f) else null
            } else {
                try {
                    context.contentResolver?.openInputStream(Uri.parse(uriString))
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

    fun stagePickedImage(
        context: Context,
        filesDir: File,
        uri: Uri,
        fromCamera: Boolean = false,
    ): ImageAttachmentMeta {
        val name = resolveImageName(context, uri)
        val mime = inferMimeType(context, uri, name)
        val (kind, label) = resolveImageSource(context, uri, fromCamera)
        val (finalUriString, sizeBytes) = persistImageLocally(context, filesDir, uri.toString(), name)
        return ImageAttachmentMeta(
            name = name,
            mimeType = mime,
            uriString = finalUriString,
            sizeBytes = sizeBytes,
            sourceKind = kind,
            sourceLabel = label,
        )
    }

    /** Bakes EXIF rotation into the pixels so every renderer shows the photo upright. */
    fun applyExifOrientation(file: File) {
        try {
            val orientation = ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)

                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)

                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)

                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)

                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)

                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }

                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }

                else -> return
            }
            val src = BitmapFactory.decodeFile(file.absolutePath) ?: return
            val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
            file.outputStream().use { rotated.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        } catch (_: Throwable) {
            // Non-image bytes or unavailable platform stubs: keep the copied file as-is.
        }
    }
}
