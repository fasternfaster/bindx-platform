package org.bindx.manager.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height

@Composable
fun DownloadStopDialog(
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Stop this download?", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Pause keeps what has already downloaded. The next download continues it. Cancel deletes that partial.",
                    color = Color(0xFFCBD5E1),
                    fontSize = 13.sp,
                )
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(onClick = onPause, modifier = Modifier.fillMaxWidth()) {
                    Text("Pause", color = Color(0xFF80D8FF), fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancel download", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold)
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Keep going", color = Color(0xFF90A4AE))
            }
        },
        containerColor = Color(0xFF1E293B),
    )
}
