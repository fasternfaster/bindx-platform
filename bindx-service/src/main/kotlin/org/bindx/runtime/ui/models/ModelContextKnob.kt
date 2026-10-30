package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** "How much conversation to remember" preset slider. */
@Composable
internal fun ModelContextKnob(
    contextSize: Int,
    onContextSizeChange: (Int) -> Unit,
    contextSteps: List<Int>,
    linear: Boolean,
    recommendedContext: Int,
    recommendedSource: String,
    budgetWarning: String?,
    lmkdNote: String?,
    sliderMax: Int = TEXT_CONTEXT_SLIDER_MAX,
) {
    val entry = rememberExactEntry()
    fun applyTyped(raw: String?) {
        if (raw == null) return
        val parsed = if (linear) {
            parseTypedContext(raw)
        } else {
            parsePresetTypedContext(raw, contextSteps)
        }
        if (parsed != null) onContextSizeChange(parsed)
    }
    Column {
        TuningKnobLabel(
            title = "How much conversation to remember",
            valueText = "$contextSize tokens",
            help = "Larger = more history, more RAM",
            onValueClick = if (!linear && contextSteps.isEmpty()) {
                null
            } else {
                {
                    applyTyped(entry.takeBadgeTap(contextSize.toString()))
                }
            },
        )
        KnobExactField(
            entry = entry,
            current = contextSize.toString(),
            label = "Tokens",
            accent = Color(0xFF00E676),
            decimal = false,
            onCommit = { applyTyped(it) },
        )
        Text(
            "Recommended: $recommendedContext ($recommendedSource)",
            fontSize = 11.sp,
            color = Color(0xFF81C784),
            modifier = Modifier.padding(top = 4.dp),
        )
        if (linear) {
            LinearContextSlider(
                contextSize = contextSize,
                onContextSizeChange = onContextSizeChange,
                sliderMax = sliderMax,
            )
        } else {
            PresetContextSlider(
                contextSteps = contextSteps,
                contextSize = contextSize,
                onContextSizeChange = onContextSizeChange,
            )
        }
        if (budgetWarning != null) {
            Text(
                budgetWarning,
                fontSize = 11.sp,
                color = Color(0xFFFFB74D),
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (lmkdNote != null) {
            Text(
                lmkdNote,
                fontSize = 11.sp,
                color = Color(0xFFFF8A80),
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/** Keeps a typed preset value inside the preset list's ends. Does not snap to a step. */
internal fun parsePresetTypedContext(raw: String, steps: List<Int>): Int? {
    if (steps.isEmpty()) return null
    val value = raw.trim().toIntOrNull() ?: return null
    return value.coerceIn(steps.min(), steps.max())
}

@Composable
private fun LinearContextSlider(
    contextSize: Int,
    onContextSizeChange: (Int) -> Unit,
    sliderMax: Int,
) {
    val max = sliderMax.coerceIn(TEXT_CONTEXT_SLIDER_MIN, TEXT_CONTEXT_TYPED_MAX)
    val onStep = contextSize in TEXT_CONTEXT_SLIDER_MIN..max &&
        (contextSize - TEXT_CONTEXT_SLIDER_MIN) % TEXT_CONTEXT_SLIDER_STEP == 0
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { onContextSizeChange(contextSliderDown(contextSize, max)) },
            enabled = contextSize > TEXT_CONTEXT_SLIDER_MIN,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Remove, contentDescription = "Decrease context", tint = Color.LightGray)
        }
        Slider(
            value = contextSize.coerceIn(TEXT_CONTEXT_SLIDER_MIN, max).toFloat(),
            onValueChange = { raw ->
                val snapped = snapContextSlider(raw.roundToInt(), max)
                if (snapped != contextSize) onContextSizeChange(snapped)
            },
            valueRange = TEXT_CONTEXT_SLIDER_MIN.toFloat()..max.toFloat(),
            steps = if (onStep) contextSliderStops(max) else 0,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF00E676),
                activeTrackColor = Color(0xFF00E676),
            ),
        )
        IconButton(
            onClick = { onContextSizeChange(contextSliderUp(contextSize, max)) },
            enabled = contextSize < max,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Add, contentDescription = "Increase context", tint = Color.LightGray)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        contextSliderTickLabels(max).forEach { tokens ->
            Text(
                formatContextLabel(tokens),
                fontSize = 10.sp,
                color = if (tokens == contextSize) Color(0xFF00E676) else Color.Gray,
            )
        }
    }
}

@Composable
private fun PresetContextSlider(
    contextSteps: List<Int>,
    contextSize: Int,
    onContextSizeChange: (Int) -> Unit,
) {
    if (contextSteps.isEmpty()) return
    val safeContextIndex = contextSteps.indices.minByOrNull { kotlin.math.abs(contextSteps[it] - contextSize) } ?: 0
    if (contextSteps.size <= 1) {
        Text(
            "Fixed at ${contextSteps.first()} tokens for this model",
            fontSize = 11.sp,
            color = Color.Gray,
        )
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = {
                onContextSizeChange(contextSteps[(safeContextIndex - 1).coerceIn(0, contextSteps.lastIndex)])
            },
            enabled = safeContextIndex > 0,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Remove, contentDescription = "Decrease context", tint = Color.LightGray)
        }
        Slider(
            value = safeContextIndex.toFloat(),
            onValueChange = {
                val index = it.roundToInt().coerceIn(0, contextSteps.lastIndex)
                onContextSizeChange(contextSteps[index])
            },
            valueRange = 0f..contextSteps.lastIndex.toFloat(),
            steps = (contextSteps.size - 2).coerceAtLeast(0),
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF00E676),
                activeTrackColor = Color(0xFF00E676),
            ),
        )
        IconButton(
            onClick = {
                onContextSizeChange(contextSteps[(safeContextIndex + 1).coerceIn(0, contextSteps.lastIndex)])
            },
            enabled = safeContextIndex < contextSteps.lastIndex,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.Default.Add, contentDescription = "Increase context", tint = Color.LightGray)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val labelCount = minOf(5, contextSteps.size)
        val indices = if (labelCount == 1) {
            listOf(0)
        } else {
            (0 until labelCount).map { i ->
                (i * contextSteps.lastIndex.toFloat() / (labelCount - 1)).roundToInt()
            }.distinct()
        }
        indices.forEach { idx ->
            Text(
                formatContextLabel(contextSteps[idx]),
                fontSize = 10.sp,
                color = if (idx == safeContextIndex) Color(0xFF00E676) else Color.Gray,
            )
        }
    }
}
