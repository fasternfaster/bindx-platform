package org.bindx.runtime.ui.inspector

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.privacy.AuditDeletion

/** SPOKE-03.10: Inspector history deletion hooks. Null outside the Hub app (previews, tests). */
internal class InspectorAuditActions(
    val deleteLogs: (List<InferenceAuditLog>) -> Unit,
    val clearAll: () -> Unit,
)

internal val LocalInspectorAuditActions = compositionLocalOf<InspectorAuditActions?> { null }

@Composable
internal fun rememberInspectorAuditActions(): InspectorAuditActions? {
    val app = LocalContext.current.applicationContext as? BindXApplication ?: return null
    val scope = rememberCoroutineScope()
    return remember(app, scope) {
        InspectorAuditActions(
            deleteLogs = { logs ->
                scope.launch(Dispatchers.IO) {
                    runCatching { AuditDeletion.deleteLogs(app, app.database, logs) }
                }
            },
            clearAll = {
                scope.launch(Dispatchers.IO) {
                    runCatching { AuditDeletion.clearAll(app, app.database) }
                }
            },
        )
    }
}

/** Trash icon that asks for confirmation before running [onConfirm]. */
@Composable
internal fun InspectorDeleteButton(
    contentDescription: String,
    confirmTitle: String,
    confirmText: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    buttonSize: Dp = 28.dp,
    iconSize: Dp = 16.dp,
    tint: Color = Color(0xFFEF9A9A),
) {
    var confirming by remember { mutableStateOf(false) }
    IconButton(onClick = { confirming = true }, modifier = modifier.size(buttonSize)) {
        Icon(
            Icons.Default.DeleteOutline,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(confirmTitle) },
            text = { Text(confirmText) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    onConfirm()
                }) { Text("Delete", color = Color(0xFFEF5350)) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text("Cancel") }
            },
        )
    }
}
