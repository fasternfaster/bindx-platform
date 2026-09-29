package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp

/** "Processing power" thread slider. */
@Composable
internal fun ModelThreadKnob(
    threadCount: Float,
    onThreadCountChange: (Float) -> Unit,
    maxThreads: Int,
    deviceDefaultThreads: Int,
) {
    Column {
        TuningKnobLabel(
            title = "Processing power",
            valueText = "${threadCount.toInt()} cores",
            help = "More threads can be faster but hotter",
        )
        Slider(
            value = threadCount,
            onValueChange = onThreadCountChange,
            valueRange = 1f..maxThreads.toFloat(),
            steps = (maxThreads - 2).coerceAtLeast(0),
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF00B0FF),
                activeTrackColor = Color(0xFF00B0FF),
            ),
        )
        Text(
            "Detected CPU cores: $maxThreads  •  Default: $deviceDefaultThreads (device)",
            fontSize = 11.sp,
            color = Color.Gray,
        )
    }
}
