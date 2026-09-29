package org.bindx.manager.ui.components

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import org.bindx.manager.ui.model.InstalledFileInfo

@Composable
fun DeleteModelDialog(
    target: InstalledFileInfo,
    onDismiss: () -> Unit,
    onConfirmDelete: (InstalledFileInfo) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete Model File?", fontWeight = FontWeight.Bold, color = Color.White) },
        text = {
            Text(
                "Are you sure you want to delete '${target.name}' (${target.sizeBytes / (1024 * 1024)} MB)? This will immediately reclaim storage space.",
                color = Color(0xFFCCCCCC),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirmDelete(target) },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252)),
            ) {
                Text("Delete", color = Color.White)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.White)
            }
        },
    )
}
