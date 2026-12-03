package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.client.BindXClient
import org.bindx.runtime.common.ui.AppIconImage
import org.bindx.runtime.common.ui.CompactSwitch

/** Model name, optional subtitle, enable switch, and optional rename/delete actions. */
@Composable
internal fun ModelTuningHeader(
    displayName: String,
    subtitle: String = "",
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onRename: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onOpenDetails: () -> Unit,
    isCloud: Boolean = false,
    onFavorite: (() -> Unit)? = null,
    favoriteSet: Boolean = false,
) {
    Row(
        modifier = Modifier.padding(end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Tune, contentDescription = null, tint = Color(0xFF00B0FF), modifier = Modifier.size(24.dp))
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                displayName,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = Color(0xFF9E9E9E),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(10.dp))

    Row(
        modifier = Modifier.fillMaxWidth().padding(end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CompactSwitch(
                checked = enabled,
                onCheckedChange = onEnabledChange,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (enabled) "Enabled" else "Disabled",
                fontSize = 13.sp,
                color = if (enabled) Color(0xFF81C784) else Color(0xFF9E9E9E),
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }

        Box(
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            ModelDetailsLink(onOpenDetails = onOpenDetails)
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (onFavorite != null) {
                IconButton(
                    onClick = onFavorite,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = if (favoriteSet) Icons.Filled.Star else Icons.Outlined.StarBorder,
                        contentDescription = if (favoriteSet) "Favorite" else "Set favorite",
                        tint = if (favoriteSet) Color(0xFFFFC107) else Color(0xFFB0BEC5),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (onRename != null) {
                IconButton(
                    onClick = onRename,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = "Rename Model",
                        tint = Color(0xFF00E676),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (onDelete != null) {
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = if (isCloud) "Remove API Model" else "Delete Model",
                        tint = Color(0xFFFF5252),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelDetailsLink(onOpenDetails: () -> Unit) {
    FilledTonalButton(
        onClick = onOpenDetails,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        modifier = Modifier.widthIn(max = 148.dp),
    ) {
        AppIconImage(packageName = BindXClient.BINDX_MANAGER_PACKAGE, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            "Model Details",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
