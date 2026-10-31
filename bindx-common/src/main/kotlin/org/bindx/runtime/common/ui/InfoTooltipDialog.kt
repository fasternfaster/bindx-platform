package org.bindx.runtime.common.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Reusable info icon button that displays a subtle (i) icon and opens an [InfoTooltipDialog] on tap.
 * Used across the BindX UI to keep screens uncluttered while leaving helpful explanations accessible.
 */
@Composable
fun InfoIconButton(
    title: String,
    infoText: String,
    modifier: Modifier = Modifier,
    iconTint: Color = Color(0xFF94A3B8),
    iconSize: Dp = 16.dp,
    touchTargetSize: Dp = 28.dp,
    confirmText: String = "Got it",
) {
    var showDialog by remember { mutableStateOf(false) }

    IconButton(
        onClick = { showDialog = true },
        modifier = modifier.size(touchTargetSize),
    ) {
        Icon(
            imageVector = Icons.Default.Info,
            contentDescription = "$title info",
            tint = iconTint,
            modifier = Modifier.size(iconSize),
        )
    }

    if (showDialog) {
        InfoTooltipDialog(
            title = title,
            infoText = infoText,
            onDismiss = { showDialog = false },
            confirmText = confirmText,
        )
    }
}

/**
 * Common, reusable explanation dialog for tooltips and contextual feature info.
 */
@Composable
fun InfoTooltipDialog(
    title: String,
    infoText: String,
    onDismiss: () -> Unit,
    confirmText: String = "Got it",
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = Color(0xFF38BDF8),
                modifier = Modifier.size(26.dp),
            )
        },
        title = {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        },
        text = {
            Text(
                text = infoText,
                fontSize = 13.sp,
                color = Color(0xFFCBD5E1),
                lineHeight = 18.sp,
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(confirmText, color = Color.White)
            }
        },
        containerColor = Color(0xFF1E293B),
    )
}
