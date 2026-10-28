package org.bindx.chat.viewmodel.coordinators

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.runtime.snapshots.SnapshotStateList
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.engine.ConversationEngine
import org.bindx.runtime.common.attachment.ImageAttachmentHelper
import org.bindx.runtime.common.attachment.ImageAttachmentPicker

class AttachmentCoordinator(
    private val context: Context,
    private val pendingAttachments: SnapshotStateList<AttachmentItem>,
    private val filesDir: File = context.filesDir,
) {
    fun handlePickedUri(uri: Uri) {
        val mime = try {
            context.contentResolver?.getType(uri).orEmpty()
        } catch (_: Exception) {
            ""
        }
        val name = ImageAttachmentHelper.resolveDisplayName(context, uri).orEmpty()
        val extension = name.substringAfterLast('.', "").lowercase()
        if (mime.startsWith("image/") || extension in ImageAttachmentHelper.IMAGE_EXTENSIONS) {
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
        /** Strips a cache-style `<uuid>_` prefix so users see the original file name. */
        fun cleanDisplayName(name: String): String = ImageAttachmentHelper.cleanDisplayName(name)

        /** True when the base name (sans extension) is only a UUID, i.e. not a user-meaningful name. */
        fun isGuidName(name: String): Boolean = ImageAttachmentHelper.isGuidName(name)
    }
}
