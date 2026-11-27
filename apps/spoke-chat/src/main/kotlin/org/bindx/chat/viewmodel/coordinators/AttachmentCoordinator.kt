package org.bindx.chat.viewmodel.coordinators

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.runtime.snapshots.SnapshotStateList
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.engine.ConversationEngine
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.bindx.chat.tools.DocumentKind
import org.bindx.chat.tools.DocumentStore
import org.bindx.chat.tools.DocumentText
import org.bindx.runtime.common.attachment.ImageAttachmentHelper
import org.bindx.runtime.common.attachment.ImageAttachmentPicker
import org.bindx.runtime.common.attachment.VideoClipFrames

class AttachmentCoordinator(
    private val context: Context,
    private val pendingAttachments: SnapshotStateList<AttachmentItem>,
    private val filesDir: File = context.filesDir,
) {
    suspend fun handlePickedUri(uri: Uri) {
        val mime = try {
            context.contentResolver?.getType(uri).orEmpty()
        } catch (_: Exception) {
            ""
        }
        val name = ImageAttachmentHelper.resolveDisplayName(context, uri).orEmpty()
        val extension = name.substringAfterLast('.', "").lowercase()
        if (mime.startsWith("image/") || extension in ImageAttachmentHelper.IMAGE_EXTENSIONS) {
            handleImageUri(uri)
        } else if (VideoClipFrames.isVideo(mime, name)) {
            handleVideoUri(uri, name)
        } else {
            handleDocumentUri(uri)
        }
    }

    data class VideoPromptRequest(
        val uri: Uri,
        val name: String,
        val durationMs: Long,
    )

    var videoPromptRequest: VideoPromptRequest? = null
        private set

    fun clearVideoPrompt() {
        videoPromptRequest = null
    }

    /** Stages one video clip. */
    fun handleVideoUri(uri: Uri, name: String, config: org.bindx.runtime.common.attachment.VideoSamplingConfig? = null) {
        if (!ConversationEngine.canAddAttachment(pendingAttachments.size)) {
            try {
                Toast.makeText(context, "Up to " + ConversationEngine.MAX_ATTACHMENTS + " attachments.", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
            return
        }
        if (pendingAttachments.any { it.mimeType.startsWith("video/") }) {
            try {
                Toast.makeText(context, "One video per message.", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
            return
        }
        try {
            val clip = VideoClipFrames.probe(context, uri)
            if (config == null) {
                val defaultFrames = VideoClipFrames.sampleTimesUs(clip.durationMs).size
                val estSec = org.bindx.runtime.common.attachment.VideoLatencyEstimator.estimateLatencySeconds(defaultFrames)
                if (estSec > org.bindx.runtime.common.attachment.VideoLatencyEstimator.SHEET_TRIGGER_ESTIMATED_SECONDS) {
                    videoPromptRequest = VideoPromptRequest(uri, name.ifBlank { "video" }, clip.durationMs)
                    return
                }
            }
            pendingAttachments.add(
                AttachmentItem(
                    name = name.ifBlank { "video" },
                    mimeType = "video/mp4",
                    uriString = uri.toString(),
                    videoSamplingStartMs = config?.startMs,
                    videoSamplingEndMs = config?.endMs,
                    videoSamplingFps = config?.fps,
                ),
            )
        } catch (e: Exception) {
            try {
                Toast.makeText(context, e.message ?: "Could not read the video.", Toast.LENGTH_LONG).show()
            } catch (_: Exception) {}
        }
    }

    suspend fun handleDocumentUri(uri: Uri) {
        try {
            var fileName = "document.txt"
            var fileSize = 0L
            withContext(Dispatchers.IO) {
                context.contentResolver?.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIdx: Int = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx: Int = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (cursor.moveToFirst()) {
                        if (nameIdx >= 0) fileName = cursor.getString(nameIdx)
                        if (sizeIdx >= 0) fileSize = cursor.getLong(sizeIdx)
                    }
                }
            }
            val mime = try {
                context.contentResolver?.getType(uri).orEmpty()
            } catch (_: Exception) {
                ""
            }
            val kind = DocumentText.kind(fileName, mime)
            if (kind != null) {
                stageCachedDocumentFromUri(uri, fileName, kind, fileSize)
                return
            }
            // Bounded read: a binary file has no line breaks, so a line read could pull the whole file into the prompt.
            val head: ByteArray = withContext(Dispatchers.IO) {
                context.contentResolver?.openInputStream(uri)?.use { stream ->
                    val buffer = ByteArray(MAX_TEXT_BYTES)
                    var filled = 0
                    while (filled < buffer.size) {
                        val n = stream.read(buffer, filled, buffer.size - filled)
                        if (n < 0) break
                        filled += n
                    }
                    buffer.copyOf(filled)
                } ?: ByteArray(0)
            }
            if (head.any { it == 0.toByte() }) {
                try {
                    Toast.makeText(context, "$fileName is not a text file and cannot be attached.", Toast.LENGTH_LONG).show()
                } catch (_: Exception) {}
                return
            }
            val textBuilder: StringBuilder = StringBuilder(String(head, Charsets.UTF_8))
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

    private suspend fun stageCachedDocumentFromUri(
        uri: Uri,
        fileName: String,
        kind: DocumentKind,
        fileSize: Long,
    ): Boolean {
        if (!ConversationEngine.canAddAttachment(pendingAttachments.size)) {
            showToast("Up to ${ConversationEngine.MAX_ATTACHMENTS} attachments.", Toast.LENGTH_SHORT)
            return false
        }
        if (fileSize >= LARGE_FILE_TOAST_BYTES) {
            showToast("Reading $fileName\u2026", Toast.LENGTH_SHORT)
        }
        val id = UUID.randomUUID().toString()
        val store = DocumentStore(filesDir)
        var actualBytes = fileSize
        val lineCount = try {
            withContext(Dispatchers.IO) {
                if (kind == DocumentKind.PDF) PDFBoxResourceLoader.init(context)
                val stream = context.contentResolver?.openInputStream(uri)
                    ?: error("Could not open file stream.")
                val lines = stream.use { store.writeFromStream(id, kind, it) }
                if (actualBytes <= 0L) actualBytes = store.sourceBytes(id).coerceAtLeast(0L)
                lines
            }
        } catch (t: Throwable) {
            val detail = if (t is OutOfMemoryError) {
                "File is too large to process in memory."
            } else {
                t.message ?: "Unknown error"
            }
            showToast("Could not read file: $detail", Toast.LENGTH_LONG)
            return false
        }
        pendingAttachments.add(
            AttachmentItem(
                id = id,
                name = fileName,
                mimeType = kind.mime,
                docId = id,
                lineCount = lineCount,
                sizeBytes = actualBytes,
            ),
        )
        showToast("Attached $fileName (${formatSize(actualBytes)})", Toast.LENGTH_SHORT)
        return true
    }

    private fun showToast(message: String, length: Int) {
        try {
            Toast.makeText(context, message, length).show()
        } catch (_: Exception) {}
    }

    private fun formatSize(bytes: Long): String =
        if (bytes >= 1024L * 1024L) "${bytes / (1024L * 1024L)} MB" else "${bytes / 1024L} KB"

    /**
     * Caches a TXT, Markdown, CSV, HTML, DOCX, or PDF file and stages it.
     * The prompt receives an index line, not the file body.
     */
    internal fun stageCachedDocument(
        fileName: String,
        kind: DocumentKind,
        bytes: ByteArray,
        fileSize: Long = bytes.size.toLong(),
    ): Boolean {
        if (!ConversationEngine.canAddAttachment(pendingAttachments.size)) {
            try {
                Toast.makeText(context, "Up to ${ConversationEngine.MAX_ATTACHMENTS} attachments.", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
            return false
        }
        val id = UUID.randomUUID().toString()
        if (kind == DocumentKind.PDF) PDFBoxResourceLoader.init(context)
        val lineCount = try {
            DocumentStore(filesDir).write(id, kind, bytes)
        } catch (e: Exception) {
            try {
                Toast.makeText(context, "Could not read file: ${e.message}", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
            return false
        }
        pendingAttachments.add(
            AttachmentItem(
                id = id,
                name = fileName,
                mimeType = kind.mime,
                docId = id,
                lineCount = lineCount,
                sizeBytes = if (fileSize > 0L) fileSize else bytes.size.toLong(),
            ),
        )
        try {
            Toast.makeText(context, "Attached $fileName (${fileSize / 1024} KB)", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {}
        return true
    }

    fun handleImageUri(
        uri: Uri,
        fromCamera: Boolean = false,
    ) {
        val name = ImageAttachmentHelper.resolveImageName(context, uri)
        val mime = ImageAttachmentHelper.inferMimeType(context, uri, name)
        val (kind, label) = ImageAttachmentHelper.resolveImageSource(context, uri, fromCamera)
        handleImageInternal(uri.toString(), name, mime, kind, label)
    }

    /**
     * Stages every image from one multi-select pick in a single pass (`VIS-01.4`), capped at the per-turn limit by
     * the shared [ImageAttachmentPicker]. Copies run off the main thread; a "staged N of 10" note shows when the
     * pick did not fully fit.
     */
    suspend fun handleImageUris(uris: List<Uri>) {
        val plan = ImageAttachmentPicker.plan(uris, pendingAttachments.size, ConversationEngine.MAX_ATTACHMENTS)
        withContext(Dispatchers.IO) { plan.accepted.forEach { handleImageUri(it) } }
        val note = plan.message ?: return
        withContext(Dispatchers.Main) {
            try {
                Toast.makeText(context, note, Toast.LENGTH_LONG).show()
            } catch (_: Exception) {}
        }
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

    fun persistImageLocally(uriString: String, originalName: String): Pair<String, Long> = ImageAttachmentHelper.persistImageLocally(context, filesDir, uriString, originalName)

    /** Persist a dictation clip and stage it as a pending audio attachment (STT-03.14). */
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
            val file = File(dir, "dictation_$stamp.wav")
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
        /** Most bytes of a text attachment that go into the prompt (about 16k tokens). */
        const val MAX_TEXT_BYTES: Int = 64 * 1024
        private const val LARGE_FILE_TOAST_BYTES: Long = 5L * 1024L * 1024L

        /** Strips a cache-style `<uuid>_` prefix so users see the original file name. */
        fun cleanDisplayName(name: String): String = ImageAttachmentHelper.cleanDisplayName(name)

        /** True when the base name (sans extension) is only a UUID, i.e. not a user-meaningful name. */
        fun isGuidName(name: String): Boolean = ImageAttachmentHelper.isGuidName(name)
    }
}
