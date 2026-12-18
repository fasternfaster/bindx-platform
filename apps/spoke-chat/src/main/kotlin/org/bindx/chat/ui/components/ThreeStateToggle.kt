package org.bindx.chat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.tools.ApiScopeToggle
import org.bindx.chat.tools.LocalScopeToggle
import org.bindx.chat.ui.theme.LocalSpokeColors
import org.bindx.runtime.common.ui.CompactSwitch

private data class ThreeStateSegment<T>(
    val value: T,
    val label: String,
    val activeBg: Color,
    val activeText: Color,
)

private val LOCAL_SEGMENTS = listOf(
    ThreeStateSegment(
        value = LocalScopeToggle.OFF,
        label = "Off",
        activeBg = Color(0xFF24303A),
        activeText = Color(0xFFE0E0E0),
    ),
    ThreeStateSegment(
        value = LocalScopeToggle.ON,
        label = "On",
        activeBg = Color(0xFF16384A),
        activeText = Color(0xFF80D8FF),
    ),
    ThreeStateSegment(
        value = LocalScopeToggle.LOCAL,
        label = "Local",
        activeBg = Color(0xFF1E3A5F),
        activeText = Color(0xFF90CAF9),
    ),
)

private val API_SEGMENTS = listOf(
    ThreeStateSegment(
        value = ApiScopeToggle.OFF,
        label = "Off",
        activeBg = Color(0xFF24303A),
        activeText = Color(0xFFE0E0E0),
    ),
    ThreeStateSegment(
        value = ApiScopeToggle.ON,
        label = "On",
        activeBg = Color(0xFF16384A),
        activeText = Color(0xFF80D8FF),
    ),
    ThreeStateSegment(
        value = ApiScopeToggle.API,
        label = "API",
        activeBg = Color(0xFF1E3A5F),
        activeText = Color(0xFF90CAF9),
    ),
)

private val PRESERVE_THINKING_SEGMENTS = listOf(
    ThreeStateSegment(
        value = ConversationEngine.PreservePriorThinkingMode.OFF,
        label = "Off",
        activeBg = Color(0xFF24303A),
        activeText = Color(0xFFE0E0E0),
    ),
    ThreeStateSegment(
        value = ConversationEngine.PreservePriorThinkingMode.AUTO,
        label = "Auto",
        activeBg = Color(0xFF1E3A5F),
        activeText = Color(0xFF90CAF9),
    ),
    ThreeStateSegment(
        value = ConversationEngine.PreservePriorThinkingMode.ON,
        label = "On",
        activeBg = Color(0xFF16384A),
        activeText = Color(0xFF80D8FF),
    ),
)

/** Compact 3-state pill (`Off / Auto / On`) for prior-turn thinking preservation (`ENG-01.3.6`). */
@Composable
internal fun PreservePriorThinkingToggle(
    value: ConversationEngine.PreservePriorThinkingMode,
    onValueChange: (ConversationEngine.PreservePriorThinkingMode) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val edgeColor = when (value) {
        ConversationEngine.PreservePriorThinkingMode.OFF -> Color(0xFF3A4A58)
        ConversationEngine.PreservePriorThinkingMode.AUTO -> Color(0xFF64B5F6)
        ConversationEngine.PreservePriorThinkingMode.ON -> Color(0xFF4FC3F7)
    }
    ThreeStateSegmentedPill(
        selectedValue = value,
        segments = PRESERVE_THINKING_SEGMENTS,
        edgeColor = edgeColor,
        onSelect = onValueChange,
        modifier = modifier,
        enabled = enabled,
    )
}

/**
 * Endpoint-aware toggle for `off / on / local` settings (`SPOKE-19`, `SPOKE-19.1`).
 * Falls back to a binary [CompactSwitch] when no Web API endpoints are available.
 */
@Composable
internal fun LocalScopeSwitch(
    value: LocalScopeToggle,
    onValueChange: (LocalScopeToggle) -> Unit,
    showThreeState: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (!showThreeState) {
        CompactSwitch(
            checked = value.isEnabled(),
            onCheckedChange = { onValueChange(LocalScopeToggle.fromBoolean(it)) },
            modifier = modifier,
            enabled = enabled,
        )
        return
    }
    val edgeColor = when (value) {
        LocalScopeToggle.OFF -> Color(0xFF3A4A58)
        LocalScopeToggle.ON -> Color(0xFF4FC3F7)
        LocalScopeToggle.LOCAL -> Color(0xFF64B5F6)
    }
    ThreeStateSegmentedPill(
        selectedValue = value,
        segments = LOCAL_SEGMENTS,
        edgeColor = edgeColor,
        onSelect = onValueChange,
        modifier = modifier,
        enabled = enabled,
    )
}

/**
 * Endpoint-aware toggle for `off / on / api` settings (`SPOKE-19`, `SPOKE-19.2`).
 * Falls back to a binary [CompactSwitch] when no Web API endpoints are available.
 */
@Composable
internal fun ApiScopeSwitch(
    value: ApiScopeToggle,
    onValueChange: (ApiScopeToggle) -> Unit,
    showThreeState: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (!showThreeState) {
        CompactSwitch(
            checked = value.isEnabled(),
            onCheckedChange = { onValueChange(ApiScopeToggle.fromBoolean(it)) },
            modifier = modifier,
            enabled = enabled,
        )
        return
    }
    val edgeColor = when (value) {
        ApiScopeToggle.OFF -> Color(0xFF3A4A58)
        ApiScopeToggle.ON -> Color(0xFF4FC3F7)
        ApiScopeToggle.API -> Color(0xFF64B5F6)
    }
    ThreeStateSegmentedPill(
        selectedValue = value,
        segments = API_SEGMENTS,
        edgeColor = edgeColor,
        onSelect = onValueChange,
        modifier = modifier,
        enabled = enabled,
    )
}

@Composable
private fun <T> ThreeStateSegmentedPill(
    selectedValue: T,
    segments: List<ThreeStateSegment<T>>,
    edgeColor: Color,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val spoke = LocalSpokeColors.current
    val shape = RoundedCornerShape(11.dp)
    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(if (spoke.isDark) Color(0xFF171C22) else spoke.surfaceChip)
            .border(1.dp, if (spoke.isDark) edgeColor else spoke.borderStrong, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        segments.forEach { segment ->
            val isSelected = segment.value == selectedValue
            val bg = if (isSelected) {
                if (spoke.isDark) segment.activeBg else spoke.accentBlueContainer
            } else {
                Color.Transparent
            }
            val fg = if (isSelected) {
                if (spoke.isDark) segment.activeText else spoke.accentBlue
            } else {
                spoke.textMuted
            }
            Box(
                modifier = Modifier
                    .background(bg)
                    .clickable(
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { onSelect(segment.value) },
                    )
                    .semantics { selected = isSelected }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = segment.label,
                    color = fg,
                    fontSize = 11.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                )
            }
        }
    }
}
