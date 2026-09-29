package org.bindx.manager.ui.components

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun StorageFolderCard(
    selectedTreeUri: Uri?,
    onSelectFolder: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFF333333)),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Folder, contentDescription = null, tint = Color(0xFF7C4DFF), modifier = Modifier.size(28.dp))
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Model Storage Folder", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                Text(
                    if (selectedTreeUri != null) "Active: ${selectedTreeUri.path?.substringAfterLast(":")}" else "Tap to choose where models will be saved",
                    fontSize = 12.sp,
                    color = if (selectedTreeUri != null) Color(0xFF00E676) else Color(0xFFAAAAAA),
                )
            }
            Button(
                onClick = onSelectFolder,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C4DFF)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(if (selectedTreeUri != null) "Change" else "Select", fontSize = 12.sp)
            }
        }
    }
}
