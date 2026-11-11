package org.bindx.runtime.common.folder

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

@Composable
fun SharedFolderDialog(
    otherApp: String,
    label: String,
    adding: Boolean,
    onUse: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (adding) "Add this model folder?" else "Use the same model folder?") },
        text = {
            Text(
                if (adding) {
                    "$otherApp uses $label. Add that folder here? Folders already on this app stay."
                } else {
                    "$otherApp uses $label. Use that folder here too?"
                },
            )
        },
        confirmButton = {
            TextButton(onClick = onUse) { Text(if (adding) "Add folder" else "Use this folder") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Not now") }
        },
    )
}
