package org.bindx.runtime.common.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun ContextSpeedometerGauge(
    usedTokens: Int,
    maxContextTokens: Int = 2048,
    modelName: String = "Assistant",
    onCompressContext: (() -> Unit)? = null,
    actionLabel: String = "Compress Context Now",
    onOpenDetails: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val fraction = (usedTokens.toFloat() / maxContextTokens.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    var showDetailsDialog by remember { mutableStateOf(false) }

    // Dynamic color calculation based on load
    val targetColor = when {
        fraction < 0.50f -> Color(0xFF00E676)

        // Green (Cruising)
        fraction < 0.75f -> Color(0xFFFFEA00)

        // Yellow (Moderate)
        fraction < 0.90f -> Color(0xFFFF9100)

        // Amber / Orange (High)
        else -> Color(0xFFFF1744) // Redline (Critical)
    }

    val animatedColor by animateColorAsState(targetColor, animationSpec = tween(600), label = "gaugeColor")
    val animatedFraction by animateFloatAsState(fraction, animationSpec = tween(800), label = "gaugeFraction")

    if (showDetailsDialog) {
        AlertDialog(
            onDismissRequest = { showDetailsDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Speed, contentDescription = null, tint = animatedColor, modifier = Modifier.size(24.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Context Capacity", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Used: $usedTokens / $maxContextTokens tokens (${(fraction * 100).toInt()}%)",
                        color = animatedColor,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                    )
                    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
                    Text(
                        text = "Active Model: $modelName",
                        color = if (isLight) Color(0xFF424E5C) else Color(0xFFCCCCCC),
                        fontSize = 13.sp,
                    )
                    val statusDesc = when {
                        fraction < 0.50f -> "Plenty of context remaining. Conversations flow naturally."
                        fraction < 0.75f -> "Context window is filling up. Memory retains all previous turns."
                        fraction < 0.90f -> "Context approaching capacity. Compression is recommended."
                        else -> "Context is nearly full! Compress context to avoid token truncation or slowdown."
                    }
                    Text(
                        text = statusDesc,
                        color = if (isLight) Color(0xFF5A6675) else Color(0xFFAAAAAA),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }
            },
            confirmButton = {
                if (onCompressContext != null) {
                    Button(
                        onClick = {
                            showDetailsDialog = false
                            onCompressContext()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E88E5)),
                    ) {
                        Icon(Icons.Default.Compress, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(actionLabel)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDetailsDialog = false }) {
                    Text("Close", color = Color.Gray)
                }
            },
        )
    }

    // Mini analog speedometer dial
    IconButton(
        onClick = {
            if (onOpenDetails != null) {
                onOpenDetails()
            } else {
                showDetailsDialog = true
            }
        },
        modifier = modifier,
    ) {
        val trackColor = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) {
            Color(0xFFD0D7DE)
        } else {
            Color(0xFF333333)
        }
        Canvas(modifier = Modifier.size(30.dp)) {
            val strokeWidth = 3.5.dp.toPx()
            val startAngle = 140f
            val totalSweep = 260f
            val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
            val topLeft = Offset(strokeWidth / 2, strokeWidth / 2)

            // Background track
            drawArc(
                color = trackColor,
                startAngle = startAngle,
                sweepAngle = totalSweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
            )

            // Active glowing swept arc
            drawArc(
                color = animatedColor,
                startAngle = startAngle,
                sweepAngle = totalSweep * animatedFraction,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
            )

            // Center needle pivot & indicator
            val center = Offset(size.width / 2, size.height / 2)
            val needleAngle = startAngle + (totalSweep * animatedFraction)
            val rad = Math.toRadians(needleAngle.toDouble())
            val needleLength = (size.width / 2) - 4.dp.toPx()
            val needleEnd = Offset(
                x = (center.x + needleLength * cos(rad)).toFloat(),
                y = (center.y + needleLength * sin(rad)).toFloat(),
            )

            // Needle line
            drawLine(
                color = Color.White,
                start = center,
                end = needleEnd,
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )

            // Center hub
            drawCircle(
                color = animatedColor,
                radius = 2.5.dp.toPx(),
                center = center,
            )
        }
    }
}
