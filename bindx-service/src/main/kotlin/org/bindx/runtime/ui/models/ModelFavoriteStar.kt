package org.bindx.runtime.ui.models

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.commonModalityColor
import org.bindx.runtime.common.ui.commonModalityFace
import org.bindx.runtime.common.ui.commonModalityIcon

private val FavoriteYellow = Color(0xFFFFC107)

@Composable
internal fun FavoriteStarIcon(filled: Boolean, modifier: Modifier = Modifier) {
    Icon(
        imageVector = if (filled) Icons.Filled.Star else Icons.Outlined.StarBorder,
        contentDescription = if (filled) "Favorite" else "Set favorite",
        tint = if (filled) FavoriteYellow else Color(0xFFB0BEC5),
        modifier = modifier.size(18.dp),
    )
}

/** Outline until this model is the favorite of at least one of its modalities, then filled. */
@Composable
internal fun ModelFavoriteStarButton(
    filled: Boolean,
    onClick: () -> Unit,
    label: String? = null,
) {
    if (label == null) {
        IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
            FavoriteStarIcon(filled)
        }
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 20.dp)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FavoriteStarIcon(filled)
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
internal fun ModelFavoriteDialog(
    tags: List<String>,
    checked: Set<String>,
    onChecked: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set favorite") },
        text = {
            androidx.compose.foundation.layout.Column {
                Text(
                    "Choose the modalities this favorite applies to.",
                    color = Color(0xFFCCCCCC),
                    fontSize = 13.sp,
                )
                tags.forEach { tag ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = tag in checked,
                            onCheckedChange = { on -> onChecked(tag, on) },
                        )
                        Icon(
                            painter = painterResource(commonModalityIcon(tag)),
                            contentDescription = null,
                            tint = commonModalityColor(tag),
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(commonModalityFace(tag).first, color = Color.White, fontSize = 14.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )
}
