package org.bindx.chat.viewmodel.coordinators

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.runtime.snapshots.SnapshotStateList
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.routing.ModalityIntentRouter
import org.bindx.chat.routing.RoutingDecision
import org.bindx.client.BindXClient
import java.io.BufferedReader
import java.io.InputStreamReader

class AttachmentCoordinator(
    private val context: Context,
    private val pendingAttachments: SnapshotStateList<AttachmentItem>,
    private val hubClientProvider: () -> BindXClient?,
    private val onMissingCapability: (String, String) -> Unit
) {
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
            pendingAttachments.add(
                AttachmentItem(
                    name = fileName,
                    mimeType = "text/plain",
                    uriString = uri.toString(),
                    extractedText = textBuilder.toString(),
                    sizeBytes = fileSize
                )
            )
            Toast.makeText(context, "Attached $fileName (${fileSize / 1024} KB)", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Could not read file: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun handleImageUri(uri: Uri) {
        val decision = ModalityIntentRouter.analyze("", hasImageAttachment = true, hubClient = hubClientProvider())
        when (decision) {
            is RoutingDecision.MissingCapability -> onMissingCapability(decision.requiredModality, decision.reason)
            else -> pendingAttachments.add(
                AttachmentItem(
                    name = "Photo_${System.currentTimeMillis()}.jpg",
                    mimeType = "image/jpeg",
                    uriString = uri.toString()
                )
            )
        }
    }
}
