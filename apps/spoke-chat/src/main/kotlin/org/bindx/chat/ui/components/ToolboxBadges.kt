package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.HomeRepairService
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.ToolboxCategory

/**
 * One line of badges under the toolbox icon. Tools turns Workspace, Web, and Code
 * on or off together. Each of those toggles its own category.
 */
@Composable
fun ToolboxBadgePopup(
    settings: SpokeToolSettings,
    onSettingsChange: (SpokeToolSettings) -> Unit,
    onDismiss: () -> Unit,
    warning: String? = null,
) {
    val density = LocalDensity.current
    Popup(
        popupPositionProvider = ToolboxBadgePosition(density),
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Column {
            if (warning != null) {
                Text(
                    text = warning,
                    color = Color(0xFFFFB74D),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val allOn = SpokeTools.allCategoriesOn(settings)
                ToolboxBadge(
                    icon = Icons.Filled.HomeRepairService,
                    label = "Tools",
                    on = allOn,
                    onClick = { onSettingsChange(SpokeTools.withAllCategories(settings, !allOn)) },
                )
                ToolboxCategory.entries.forEach { category ->
                    val icon = when (category) {
                        ToolboxCategory.WORKSPACE -> Icons.Filled.Folder
                        ToolboxCategory.WEB -> Icons.Filled.Public
                        ToolboxCategory.CODE -> Icons.Filled.Terminal
                    }
                    val on = SpokeTools.categoryOn(settings, category)
                    ToolboxBadge(
                        icon = icon,
                        label = category.title,
                        on = on,
                        onClick = { onSettingsChange(SpokeTools.withCategory(settings, category, !on)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolboxBadge(
    icon: ImageVector,
    label: String,
    on: Boolean,
    onClick: () -> Unit,
) {
    val ink = if (on) Color(0xFF80D8FF) else Color(0xFF9E9E9E)
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (on) Color(0xFF16384A) else Color(0xFF1A1A1A),
        border = BorderStroke(1.dp, if (on) Color(0xFF4FC3F7) else Color(0xFF555555)),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(label, color = if (on) Color.White else Color(0xFFB0BEC5), fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** Puts the badge line under the toolbox icon and keeps it inside the window. */
private class ToolboxBadgePosition(private val density: Density) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val margin = with(density) { 8.dp.roundToPx() }
        val gap = with(density) { 4.dp.roundToPx() }
        val y = (anchorBounds.bottom + gap).coerceAtMost(windowSize.height - popupContentSize.height - margin)
        val preferred = anchorBounds.left
        val maxX = (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin)
        return IntOffset(preferred.coerceIn(margin, maxX), y.coerceAtLeast(margin))
    }
}
