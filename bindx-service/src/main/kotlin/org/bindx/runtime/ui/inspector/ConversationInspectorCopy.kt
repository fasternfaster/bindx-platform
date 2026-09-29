package org.bindx.runtime.ui.inspector

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.ui.components.AppIconImage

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
