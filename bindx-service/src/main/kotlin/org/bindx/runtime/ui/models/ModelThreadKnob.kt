package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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

/** "Processing power" thread slider. */
@Composable
internal fun ModelThreadKnob(
    threadCount: Float,
    onThreadCountChange: (Float) -> Unit,
    maxThreads: Int,
    deviceDefaultThreads: Int,
) {
    val entry = rememberExactEntry()
    val cores = threadCount.toInt().coerceIn(1, maxThreads.coerceAtLeast(1))
    Column {
        TuningKnobLabel(
            title = "Processing power",
            valueText = "$cores cores",
            help = "More threads can be faster but hotter",
            onValueClick = {
                val raw = entry.takeBadgeTap(cores.toString())
                if (raw != null) {
                    parseExactInt(raw, 1, maxThreads.coerceAtLeast(1))?.let { onThreadCountChange(it.toFloat()) }
                }
            },
        )
        KnobExactField(
            entry = entry,
            current = cores.toString(),
            label = "Cores",
            accent = Color(0xFF00B0FF),
            decimal = false,
            onCommit = { raw ->
                parseExactInt(raw, 1, maxThreads.coerceAtLeast(1))?.let { onThreadCountChange(it.toFloat()) }
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { onThreadCountChange((threadCount - 1f).coerceIn(1f, maxThreads.toFloat())) },
                enabled = threadCount > 1f,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Default.Remove, contentDescription = "Decrease threads", tint = Color.LightGray)
            }
            Slider(
                value = threadCount,
                onValueChange = onThreadCountChange,
                valueRange = 1f..maxThreads.toFloat(),
                steps = (maxThreads - 2).coerceAtLeast(0),
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFF00B0FF),
                    activeTrackColor = Color(0xFF00B0FF),
                ),
            )
            IconButton(
                onClick = { onThreadCountChange((threadCount + 1f).coerceIn(1f, maxThreads.toFloat())) },
                enabled = threadCount < maxThreads.toFloat(),
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Default.Add, contentDescription = "Increase threads", tint = Color.LightGray)
            }
        }
        Text(
            "Detected CPU cores: $maxThreads  •  Default: $deviceDefaultThreads (device)",
            fontSize = 11.sp,
            color = Color.Gray,
        )
    }
}
