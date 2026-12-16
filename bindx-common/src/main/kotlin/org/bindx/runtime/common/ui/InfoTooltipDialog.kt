package org.bindx.runtime.common.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
    iconTint: Color = Color.Unspecified,
    iconSize: Dp = 16.dp,
    touchTargetSize: Dp = 28.dp,
    confirmText: String = "Got it",
) {
    var showDialog by remember { mutableStateOf(false) }
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val resolvedTint = if (iconTint != Color.Unspecified) {
        iconTint
    } else if (isLight) {
        Color(0xFF5A6675)
    } else {
        Color(0xFF94A3B8)
    }

    IconButton(
        onClick = { showDialog = true },
        modifier = modifier.size(touchTargetSize),
    ) {
        Icon(
            imageVector = Icons.Default.Info,
            contentDescription = "$title info",
            tint = resolvedTint,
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

/** The same (i) icon, with the caller handling the tap (e.g. reopening a tutorial). */
@Composable
fun InfoIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconTint: Color = Color.Unspecified,
    iconSize: Dp = 16.dp,
    touchTargetSize: Dp = 28.dp,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val resolvedTint = if (iconTint != Color.Unspecified) {
        iconTint
    } else if (isLight) {
        Color(0xFF5A6675)
    } else {
        Color(0xFF94A3B8)
    }
    IconButton(onClick = onClick, modifier = modifier.size(touchTargetSize)) {
        Icon(imageVector = Icons.Default.Info, contentDescription = contentDescription, tint = resolvedTint, modifier = Modifier.size(iconSize))
    }
}

/**
 * Small "(i) label" text link that opens an [InfoTooltipDialog]: for an explanation at the end of a section
 * (e.g. "About results" under a table) instead of inline text.
 */
@Composable
fun InfoTextLink(
    label: String,
    title: String,
    infoText: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    confirmText: String = "Got it",
) {
    var showDialog by remember { mutableStateOf(false) }
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val resolvedColor = if (color != Color.Unspecified) {
        color
    } else if (isLight) {
        Color(0xFF5A6675)
    } else {
        Color(0xFF94A3B8)
    }
    Row(
        modifier = modifier
            .clickable { showDialog = true }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(imageVector = Icons.Default.Info, contentDescription = null, tint = resolvedColor, modifier = Modifier.size(13.dp))
        Text(text = label, color = resolvedColor, fontSize = 11.sp, maxLines = 1)
    }
    if (showDialog) {
        InfoTooltipDialog(title = title, infoText = infoText, onDismiss = { showDialog = false }, confirmText = confirmText)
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
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val containerColor = if (isLight) Color(0xFFFDFEFE) else Color(0xFF1E293B)
    val titleColor = if (isLight) Color(0xFF141820) else Color.White
    val bodyColor = if (isLight) Color(0xFF424E5C) else Color(0xFFCBD5E1)
    val iconColor = if (isLight) Color(0xFF1565C0) else Color(0xFF38BDF8)
    val buttonColor = if (isLight) Color(0xFF1565C0) else Color.White

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(26.dp),
            )
        },
        title = {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = titleColor,
            )
        },
        text = {
            // Scrolls when the explanation is longer than the dialog.
            Text(
                text = infoText,
                fontSize = 13.sp,
                color = bodyColor,
                lineHeight = 18.sp,
                modifier = Modifier
                    .verticalScrollWithIndicator(rememberScrollState())
                    .padding(end = 12.dp),
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(confirmText, color = buttonColor, fontWeight = FontWeight.SemiBold)
            }
        },
        containerColor = containerColor,
    )
}
