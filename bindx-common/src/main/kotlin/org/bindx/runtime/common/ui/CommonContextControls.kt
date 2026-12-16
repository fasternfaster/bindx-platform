package org.bindx.runtime.common.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import org.bindx.runtime.common.TEXT_CONTEXT_SLIDER_MAX
import org.bindx.runtime.common.TEXT_CONTEXT_SLIDER_MIN
import org.bindx.runtime.common.TEXT_CONTEXT_SLIDER_STEP
import org.bindx.runtime.common.TEXT_CONTEXT_TYPED_MAX
import org.bindx.runtime.common.contextSliderDown
import org.bindx.runtime.common.contextSliderStops
import org.bindx.runtime.common.contextSliderTickLabels
import org.bindx.runtime.common.contextSliderUp
import org.bindx.runtime.common.formatContextLabel
import org.bindx.runtime.common.snapContextSlider

/** Shared plain-English knob header row with clickable blue value badge. */
@Composable
fun CommonKnobHeaderRow(
    title: String,
    valueText: String,
    help: String,
    technicalAlias: String? = null,
    onValueClick: (() -> Unit)? = null,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val titleColor = if (isLight) Color(0xFF141820) else Color.White
    val aliasColor = if (isLight) Color(0xFF5A6675) else Color(0xFF78909C)
    val helpColor = if (isLight) Color(0xFF5A6675) else Color.Gray
    val pillBg = if (isLight) Color(0xFFDCEBFA) else Color(0xFF263238)
    val pillText = if (isLight) Color(0xFF1565C0) else Color(0xFF80D8FF)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    color = titleColor,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!technicalAlias.isNullOrBlank()) {
                    Text(
                        " ($technicalAlias)",
                        color = aliasColor,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
            }
            Text(
                help,
                fontSize = 11.sp,
                color = helpColor,
                lineHeight = 14.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        val valueLabel = @Composable {
            Text(
                text = valueText,
                color = pillText,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        if (onValueClick != null) {
            Surface(
                onClick = onValueClick,
                shape = RoundedCornerShape(8.dp),
                color = pillBg,
            ) {
                valueLabel()
            }
        } else {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = pillBg,
            ) {
                valueLabel()
            }
        }
    }
}

/** Shared linear 512-step context window slider with -/+ buttons and five endpoint/quartile tick labels. */
@Composable
fun CommonLinearContextSlider(
    contextSize: Int,
    onContextSizeChange: (Int) -> Unit,
    sliderMax: Int = TEXT_CONTEXT_SLIDER_MAX,
    accent: Color = Color(0xFF00E676),
    maxBound: Int = TEXT_CONTEXT_TYPED_MAX,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val iconTint = if (isLight) Color(0xFF424E5C) else Color.LightGray
    val tickColor = if (isLight) Color(0xFF5A6675) else Color.Gray
    val max = sliderMax.coerceIn(TEXT_CONTEXT_SLIDER_MIN, maxBound.coerceAtLeast(TEXT_CONTEXT_SLIDER_MIN))
    val onStep = contextSize in TEXT_CONTEXT_SLIDER_MIN..max &&
        (contextSize - TEXT_CONTEXT_SLIDER_MIN) % TEXT_CONTEXT_SLIDER_STEP == 0
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { onContextSizeChange(contextSliderDown(contextSize, max, maxBound)) },
            enabled = contextSize > TEXT_CONTEXT_SLIDER_MIN,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Remove, contentDescription = "Decrease context", tint = iconTint)
        }
        Slider(
            value = contextSize.coerceIn(TEXT_CONTEXT_SLIDER_MIN, max).toFloat(),
            onValueChange = { raw ->
                val snapped = snapContextSlider(raw.roundToInt(), max, maxBound)
                if (snapped != contextSize) onContextSizeChange(snapped)
            },
            valueRange = TEXT_CONTEXT_SLIDER_MIN.toFloat()..max.toFloat(),
            steps = if (onStep) contextSliderStops(max, maxBound) else 0,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
            ),
        )
        IconButton(
            onClick = { onContextSizeChange(contextSliderUp(contextSize, max, maxBound)) },
            enabled = contextSize < max,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Add, contentDescription = "Increase context", tint = iconTint)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        contextSliderTickLabels(max, maxBound).forEach { tokens ->
            Text(
                formatContextLabel(tokens),
                fontSize = 10.sp,
                color = if (tokens == contextSize) accent else tickColor,
            )
        }
    }
}
