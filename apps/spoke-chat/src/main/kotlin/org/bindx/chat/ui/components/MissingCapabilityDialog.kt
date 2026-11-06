package org.bindx.chat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun MissingCapabilityDialog(
    modality: String,
    reason: String,
    isManagerInstalled: Boolean = false,
    onDownloadModel: () -> Unit = {},
    onAddToWishlist: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(Icons.Default.Extension, contentDescription = null, tint = Color(0xFFFFA000))
        },
        title = {
            Text(
                text = "Capability Required: $modality",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        },
        text = {
            Text(
                text = "$reason\n\nDownload a compatible model via Model Manager, or request it in BindX Hub.",
                fontSize = 14.sp,
                color = Color(0xFFB0BEC5),
                lineHeight = 20.sp,
            )
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isManagerInstalled) {
                    Button(
                        onClick = onDownloadModel,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C4DFF)),
                    ) {
                        Text("Download Model", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
                Button(
                    onClick = onAddToWishlist,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFA000)),
                ) {
                    Text("Add to Wishlist", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.LightGray)
            }
        },
        containerColor = Color(0xFF1E1E1E),
    )
}
