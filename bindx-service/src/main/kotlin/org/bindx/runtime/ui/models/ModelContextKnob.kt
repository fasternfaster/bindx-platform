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
    contextSteps: List<Int>,
    safeContextIndex: Int,
    onContextIndexChange: (Int) -> Unit,
    recommendedContext: Int,
    recommendedFromSidecar: Boolean,
) {
    val contextSize = contextSteps[safeContextIndex]
    Column {
        TuningKnobLabel(
            title = "How much conversation to remember",
            valueText = "$contextSize tokens",
            help = "Larger = more history, more RAM",
        )
        Text(
            "Recommended: $recommendedContext" +
                if (recommendedFromSidecar) {
                    " (from sidecar metadata)"
                } else {
                    " (default for modality)"
                },
            fontSize = 11.sp,
            color = Color(0xFF81C784),
            modifier = Modifier.padding(top = 4.dp),
        )
        if (contextSteps.size <= 1) {
            Text(
                "Fixed at ${contextSteps.first()} tokens for this model",
                fontSize = 11.sp,
                color = Color.Gray,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        onContextIndexChange((safeContextIndex - 1).coerceIn(0, contextSteps.lastIndex))
                    },
                    enabled = safeContextIndex > 0,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Default.Remove, contentDescription = "Decrease context", tint = Color.LightGray)
                }
                Slider(
                    value = safeContextIndex.toFloat(),
                    onValueChange = { onContextIndexChange(it.roundToInt().coerceIn(0, contextSteps.lastIndex)) },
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
                        onContextIndexChange((safeContextIndex + 1).coerceIn(0, contextSteps.lastIndex))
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
    }
}
