package org.bindx.chat.viewmodel

import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.GeneratedImage

/**
 * Spoke-side storage for TEXT_TO_IMAGE output (ENG-05.2 / ENG-05.2.1).
 *
 * The Hub now sends typed Lane 1 events instead of Base64 markdown on Lane 2:
 * - [DiffusionPreview] JPEG bytes -> a per-step file under `cacheDir/diffusion_previews/`
 *   (new file per step so `ImagePreviewCard`'s `remember(url)` reloads; older steps deleted).
 * - [GeneratedImage] -> copied from its read-only fd into Spoke-owned
 *   `filesDir/generated_images/`, so chat history keeps rendering after the Hub prunes or the
 *   fd is gone. The bubble stores `![alt](file:///...)`, never a data URI.
 *
 * File work is blocking; call from `Dispatchers.IO`.
 */
internal object GeneratedImageFiles {
    private const val TAG = "SpokeChat"
    const val PREVIEW_DIR = "diffusion_previews"
    const val IMAGE_DIR = "generated_images"

    /** Bubble label for one denoising step, e.g. `Generating… 40% (step 2/5)`. */
    fun progressLabel(progress: DiffusionProgress): String =
        "Generating\u2026 ${progress.percent}% (step ${progress.step}/${progress.totalSteps})"

    /** Keeps alt text safe for MarkdownParser's single-line `![alt](url)` image rule. */
    fun sanitizeAlt(alt: String): String =
        alt.replace(Regex("""[\[\]()\r\n]+"""), " ").replace(Regex("""\s+"""), " ").trim()
            .ifBlank { "image" }

    fun imageMarkdown(alt: String, file: File): String = "![${sanitizeAlt(alt)}](${fileUri(file)})"

    fun fileUri(file: File): String = "file://${file.absolutePath}"

    /** Writes one preview frame; returns the file, or null when the write failed. */
    fun writePreview(cacheDir: File, requestId: String, preview: DiffusionPreview): File? {
        val dir = File(cacheDir, PREVIEW_DIR)
        return try {
            if (!dir.exists()) dir.mkdirs()
            val ext = if (preview.mimeType.equals("image/png", ignoreCase = true)) "png" else "jpg"
            val file = File(dir, "${safeName(requestId)}_${preview.step}.$ext")
            file.writeBytes(preview.bytes)
            file
        } catch (e: Exception) {
            Log.w(TAG, "preview write failed: ${e.message}")
            null
        }
    }

    /** Deletes every preview file written for [requestId]. */
    fun deletePreviews(cacheDir: File, requestId: String) {
        val prefix = "${safeName(requestId)}_"
        File(cacheDir, PREVIEW_DIR).listFiles()?.forEach { f ->
            if (f.name.startsWith(prefix)) f.delete()
        }
    }

    /**
     * Copies the final image into [filesDir]/generated_images. Reads [GeneratedImage.imageFd]
     * when present (cross-app path), else [GeneratedImage.filePath] (same-UID / tests).
     * Always closes the fd. Returns the Spoke-owned file, or null when nothing was readable.
     */
    fun importFinal(filesDir: File, image: GeneratedImage, nowMs: Long = System.currentTimeMillis()): File? {
        val fd = image.imageFd
        try {
            val input: InputStream? = when {
                fd != null -> ParcelFileDescriptor.AutoCloseInputStream(fd)
                image.filePath.isNotBlank() && File(image.filePath).canRead() -> FileInputStream(image.filePath)
                else -> null
            }
            if (input == null) return null
            val dir = File(filesDir, IMAGE_DIR)
            if (!dir.exists()) dir.mkdirs()
            val ext = if (image.mimeType.equals("image/jpeg", ignoreCase = true)) "jpg" else "png"
            val dest = File(dir, "img_$nowMs.$ext")
            input.use { src -> dest.outputStream().use { src.copyTo(it) } }
            return dest.takeIf { it.length() > 0L }
        } catch (e: Exception) {
            Log.w(TAG, "final image import failed: ${e.message}")
            return null
        } finally {
            try {
                fd?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun safeName(id: String): String = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
}
