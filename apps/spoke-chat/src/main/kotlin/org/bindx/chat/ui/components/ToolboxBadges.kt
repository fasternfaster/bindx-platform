package org.bindx.chat.ui.components

import org.bindx.chat.ui.theme.LocalSpokeColors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Web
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
import org.bindx.chat.tools.ApiScopeToggle
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.ToolboxCategory

/**
 * Quick-toggle badges under the toolbox icon. Reflects effective state for [localModel],
 * and toggling a badge ON overrides `API`-only locks and unlocks core category tools.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolboxBadgePopup(
    settings: SpokeToolSettings,
    onSettingsChange: (SpokeToolSettings) -> Unit,
    onDismiss: () -> Unit,
    localModel: Boolean = false,
    warning: String? = null,
    onRequestWebAccessExplainer: (() -> Unit)? = null,
    onWorkspaceFolderWarningClick: (() -> Unit)? = null,
) {
    val density = LocalDensity.current
    Popup(
        popupPositionProvider = ToolboxBadgePosition(density),
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Column {
            val spoke = LocalSpokeColors.current
            if (warning != null) {
                Text(
                    text = warning,
                    color = spoke.accentAmber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            if (SpokeTools.isWorkspaceAccessActive(settings, localModel) && settings.workspaceUri.isBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = spoke.accentAmberContainer,
                    border = BorderStroke(1.dp, spoke.accentAmber),
                    modifier = Modifier
                        .padding(bottom = 6.dp)
                        .clickable(enabled = onWorkspaceFolderWarningClick != null) {
                            onWorkspaceFolderWarningClick?.invoke()
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = spoke.accentAmber,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "No workspace folder selected — tap to choose",
                            color = spoke.accentAmber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val masterOn = SpokeTools.isQuickToolsActive(settings, localModel)
                ToolboxBadge(
                    icon = Icons.Filled.HomeRepairService,
                    label = "Tools",
                    on = masterOn,
                    onClick = {
                        onSettingsChange(SpokeTools.withQuickMasterToggle(settings, localModel))
                    },
                )
                ToolboxCategory.entries.forEach { category ->
                    val icon = when (category) {
                        ToolboxCategory.WORKSPACE -> Icons.Filled.Folder
                        ToolboxCategory.WEB -> Icons.Filled.Public
                        ToolboxCategory.CODE -> Icons.Filled.Terminal
                        ToolboxCategory.CANVAS -> Icons.Filled.Web
                    }
                    val on = SpokeTools.isQuickCategoryActive(settings, category, localModel)
                    ToolboxBadge(
                        icon = icon,
                        label = category.title,
                        on = on,
                        onClick = {
                            if (category == ToolboxCategory.WEB && !on && !settings.webAccessExplained) {
                                if (onRequestWebAccessExplainer != null) {
                                    onRequestWebAccessExplainer()
                                } else {
                                    onSettingsChange(
                                        SpokeTools.withQuickCategoryToggle(settings, ToolboxCategory.WEB, localModel)
                                            .copy(webAccessExplained = true),
                                    )
                                }
                            } else {
                                onSettingsChange(SpokeTools.withQuickCategoryToggle(settings, category, localModel))
                            }
                        },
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
    val spoke = LocalSpokeColors.current
    val ink = if (on) spoke.accentCyan else spoke.iconMuted
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (on) spoke.accentBlueContainer else spoke.surfaceCard,
        border = BorderStroke(1.dp, if (on) spoke.accentBlue else spoke.borderStrong),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(label, color = if (on) spoke.textPrimary else spoke.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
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
