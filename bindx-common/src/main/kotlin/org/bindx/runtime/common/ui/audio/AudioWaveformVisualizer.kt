package org.bindx.runtime.common.ui.audio

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.sin

@Composable
fun AudioWaveformVisualizer(
    rmsLevel: Float, // 0.0 to 10.0 scale from audio mic / player
    isActive: Boolean, // True when recording or streaming
    modifier: Modifier = Modifier,
    activeColor: Color = Color(0xFF00E676),
    idleColor: Color = Color(0xFF455A64),
    backgroundColor: Color = Color(0xFF141920),
) {
    val infiniteTransition = rememberInfiniteTransition(label = "waveformTransition")
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )

    val targetColor = if (isActive) activeColor else idleColor
    val glowColor by animateColorAsState(targetColor, animationSpec = tween(400), label = "waveGlowColor")

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(backgroundColor),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val width = size.width
            val height = size.height
            val midY = height / 2f

            val baseAmplitude = if (isActive) {
                6.dp.toPx() + (rmsLevel * 2.5f.dp.toPx())
            } else {
                2.dp.toPx()
            }

            // Layer 1 (Subtle background wave)
            val path1 = Path()
            path1.moveTo(0f, midY)
            var x = 0f
            while (x <= width) {
                val y = midY + (baseAmplitude * 0.45f) * sin((x / width * 3f * Math.PI.toFloat()) + wavePhase)
                path1.lineTo(x, y)
                x += 4f
            }
            drawPath(
                path = path1,
                color = glowColor.copy(alpha = if (isActive) 0.35f else 0.15f),
                style = Stroke(width = 1.5.dp.toPx()),
            )

            // Layer 2 (Primary dynamic wave)
            val path2 = Path()
            path2.moveTo(0f, midY)
            x = 0f
            while (x <= width) {
                val y = midY + baseAmplitude * sin((x / width * 4f * Math.PI.toFloat()) - wavePhase * 1.2f)
                path2.lineTo(x, y)
                x += 4f
            }
            drawPath(
                path = path2,
                color = glowColor,
                style = Stroke(width = if (isActive) 2.5.dp.toPx() else 1.2.dp.toPx()),
            )
        }
    }
}
