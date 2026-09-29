package org.bindx.runtime.ui.inspector

import android.content.Context
import android.widget.Toast
import org.bindx.runtime.data.db.InferenceAuditLog

internal fun copyInspectorTranscript(
    context: Context,
    logs: List<InferenceAuditLog>,
    sessionTitle: String? = null,
    sessionId: String? = null,
    startTimestamp: Long? = null,
) {
    val formatted = formatInspectorTranscript(
        logs = logs,
        sessionTitle = sessionTitle,
        sessionId = sessionId,
        startTimestamp = startTimestamp,
    )
    if (formatted.isBlank()) {
        Toast.makeText(context, "No messages to copy", Toast.LENGTH_SHORT).show()
        return
    }
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
    val clip = android.content.ClipData.newPlainText("Conversation Transcript", formatted)
    clipboard?.setPrimaryClip(clip)
    Toast.makeText(context, "Conversation copied to clipboard", Toast.LENGTH_SHORT).show()
}
