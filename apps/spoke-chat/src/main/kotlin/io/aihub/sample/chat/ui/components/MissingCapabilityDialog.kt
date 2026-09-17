package io.aihub.sample.chat.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Composable
fun MissingCapabilityDialog(
    modality: String,
    reason: String,
    onAddToWishlist: () -> Unit,
    onDismiss: () -> Unit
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
                color = Color.White
            )
        },
        text = {
            Text(
                text = "$reason\n\nWould you like to add this capability to your AI Hub wish list?",
                fontSize = 14.sp,
                color = Color(0xFFB0BEC5),
                lineHeight = 20.sp
            )
        },
        confirmButton = {
            Button(
                onClick = onAddToWishlist,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFA000))
            ) {
                Text("Add to AI Hub Wishlist", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.LightGray)
            }
        },
        containerColor = Color(0xFF1E1E1E)
    )
}
