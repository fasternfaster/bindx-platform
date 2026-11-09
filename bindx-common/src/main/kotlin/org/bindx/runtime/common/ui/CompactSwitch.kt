package org.bindx.runtime.common.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Short on/off track. Off is slate. On uses the Inspector session-badge cyan. */
internal const val COMPACT_SWITCH_TRACK_WIDTH_DP = 40
internal const val COMPACT_SWITCH_TRACK_HEIGHT_DP = 22

internal data class CompactSwitchPaint(
    val track: Color,
    val thumb: Color,
    val edge: Color,
)

internal fun compactSwitchPaint(checked: Boolean): CompactSwitchPaint = if (checked) {
    CompactSwitchPaint(
        track = Color(0xFF16384A),
        thumb = Color(0xFF80D8FF),
        edge = Color(0xFF4FC3F7),
    )
} else {
    CompactSwitchPaint(
        track = Color(0xFF24303A),
        thumb = Color(0xFF90A4AE),
        edge = Color(0xFF3A4A58),
    )
}

/**
 * Short track for every on/off switch.
 * Off is slate. On is the same cyan as Inspector session badges.
 */
@Composable
fun CompactSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 21.dp else 3.dp,
        animationSpec = tween(durationMillis = 160),
        label = "compactSwitchThumb",
    )
    val paint = compactSwitchPaint(checked)
    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .size(width = COMPACT_SWITCH_TRACK_WIDTH_DP.dp, height = COMPACT_SWITCH_TRACK_HEIGHT_DP.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(paint.track)
            .border(1.dp, paint.edge, RoundedCornerShape(11.dp))
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(16.dp)
                .clip(CircleShape)
                .background(paint.thumb),
        )
    }
}
