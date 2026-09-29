package org.bindx.manager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun RecipeSetupDialog(
    callingApp: String,
    purpose: String,
    suggestedModelId: String,
    hasFolder: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("$callingApp Setup", fontWeight = FontWeight.Bold, color = Color.White)
        },
        text = {
            Column {
                Text(
                    "\"$callingApp\" needs an on-device language model for:",
                    fontSize = 13.sp,
                    color = Color(0xFFDDDDDD),
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "• $purpose",
                    fontSize = 12.sp,
                    color = Color(0xFF00E676),
                    fontWeight = FontWeight.Medium,
                )
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    color = Color(0xFF1E1E1E),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("Recommended Model:", fontSize = 11.sp, color = Color(0xFFAAAAAA))
                        Text("📦 $suggestedModelId", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
                        Text("⚡ Optimized for on-device offline processing", fontSize = 11.sp, color = Color(0xFF00B0FF))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C4DFF)),
            ) {
                Text(if (hasFolder) "Download & Continue" else "Select Folder First")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.White)
            }
        },
    )
}
