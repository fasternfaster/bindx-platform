package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

data class BenchmarkThermalPoint(
    val timestampMs: Long,
    val tempCelsius: Float,
    val eventLabel: String? = null,
    val isCooldown: Boolean = false,
)

/**
 * Dialog displaying temperature over time during a benchmark run.
 * Marks when each run started/ended and cooldown periods.
 * Automatically zooms to the extents of the data (temp/time).
 */
@Composable
fun BenchmarkThermalGraphDialog(
    points: List<BenchmarkThermalPoint>,
    startingTemp: Float,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF18181E)),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, Color(0xFF333333)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Thermostat,
                            contentDescription = null,
                            tint = Color(0xFFFF5252),
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Thermal Progression Over Time",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.Gray, modifier = Modifier.size(18.dp))
                    }
                }

                val minTemp = (points.map { it.tempCelsius }.minOrNull() ?: startingTemp).coerceAtMost(startingTemp)
                val maxTemp = (points.map { it.tempCelsius }.maxOrNull() ?: startingTemp).coerceAtLeast(startingTemp + 1.0f)
                val peakTemp = points.map { it.tempCelsius }.maxOrNull() ?: startingTemp

                // Baseline and Max Temp Badges
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Baseline: ${String.format("%.1f", startingTemp)}°C",
                        color = Color(0xFF00E676),
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        text = "Peak: ${String.format("%.1f", peakTemp)}°C (Δ+${String.format("%.1f", (peakTemp - startingTemp).coerceAtLeast(0f))}°C)",
                        color = Color(0xFFFF5252),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                }

                // Auto-scaling Graph Canvas
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .background(Color(0xFF101014), RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                ) {
                    if (points.size < 2) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Text("Collecting thermal samples...", color = Color.Gray, fontSize = 11.sp)
                        }
                    } else {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val w = size.width
                            val h = size.height

                            val tStart = points.first().timestampMs
                            val tEnd = points.last().timestampMs
                            val tSpan = (tEnd - tStart).coerceAtLeast(1000L)

                            val tempRange = (maxTemp - minTemp).coerceAtLeast(2.0f)

                            val xPos = { t: Long -> ((t - tStart).toFloat() / tSpan) * w }
                            val yPos = { temp: Float -> h - (((temp - minTemp) / tempRange) * h) }

                            // Draw baseline dashed / dim line
                            val baselineY = yPos(startingTemp)
                            drawLine(
                                color = Color(0xFF00E676).copy(alpha = 0.4f),
                                start = Offset(0f, baselineY),
                                end = Offset(w, baselineY),
                                strokeWidth = 1.5f,
                            )

                            // Plot temp curve
                            val path = Path()
                            points.forEachIndexed { i, p ->
                                val x = xPos(p.timestampMs)
                                val y = yPos(p.tempCelsius)
                                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            }
                            drawPath(
                                path = path,
                                color = Color(0xFFFF5252),
                                style = Stroke(width = 3.dp.toPx()),
                            )

                            // Event markers & cooldowns
                            points.forEach { p ->
                                val x = xPos(p.timestampMs)
                                val y = yPos(p.tempCelsius)
                                if (p.eventLabel != null) {
                                    drawCircle(
                                        color = if (p.isCooldown) Color(0xFF00B0FF) else Color(0xFF00E676),
                                        radius = 4.dp.toPx(),
                                        center = Offset(x, y),
                                    )
                                }
                            }
                        }
                    }
                }

                // Legend
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF00E676)))
                        Text("Model Start/End", color = Color.Gray, fontSize = 10.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF00B0FF)))
                        Text("Cooldown Pause", color = Color.Gray, fontSize = 10.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Color(0xFFFF5252)))
                        Text("Temperature", color = Color.Gray, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}
