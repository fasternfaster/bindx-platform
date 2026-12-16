package org.bindx.chat.ui.theme

import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb

private const val THEME_TRANSITION_MS = 350

internal const val ATMOSPHERIC_SHADER_SRC = """
    uniform float2 uResolution;
    uniform float3 uTopColor;
    uniform float3 uMidColor;
    uniform float3 uBottomColor;
    uniform float3 uGlowColor;
    uniform float uGlowAlpha;

    float hash12(float2 p) {
        float3 p3 = fract(float3(p.xyx) * 0.1031);
        p3 += dot(p3, p3.yzx + 33.33);
        return fract((p3.x + p3.y) * p3.z);
    }

    half4 main(float2 fragCoord) {
        float2 safeRes = max(uResolution, float2(1.0, 1.0));
        float t = clamp(fragCoord.y / safeRes.y, 0.0, 1.0);

        float3 baseColor;
        if (t < 0.5) {
            baseColor = mix(uTopColor, uMidColor, t * 2.0);
        } else {
            baseColor = mix(uMidColor, uBottomColor, (t - 0.5) * 2.0);
        }

        float2 glowCenter = float2(safeRes.x * 0.65, safeRes.y * 0.25);
        float glowRadius = max(max(safeRes.x, safeRes.y) * 0.75, 1.0);
        float dist = length(fragCoord - glowCenter);
        float radialFactor = clamp(1.0 - (dist / glowRadius), 0.0, 1.0);
        // Smooth radial falloff
        radialFactor = radialFactor * radialFactor * (3.0 - 2.0 * radialFactor);
        float3 lit = mix(baseColor, uGlowColor, radialFactor * uGlowAlpha);

        // Subtle 2% dither/noise overlay to eliminate OLED gradient banding
        float dither = (hash12(fragCoord) - 0.5) * 0.02;
        float3 finalColor = clamp(lit + dither, 0.0, 1.0);
        return half4(finalColor, 1.0);
    }
"""

@Composable
fun AtmosphericBackground(
    theme: ChatTheme,
    modifier: Modifier = Modifier,
) {
    val topColor by animateColorAsState(
        targetValue = theme.topColor,
        animationSpec = tween(THEME_TRANSITION_MS),
        label = "atmosphericTopColor",
    )
    val midColor by animateColorAsState(
        targetValue = theme.effectiveMidColor(),
        animationSpec = tween(THEME_TRANSITION_MS),
        label = "atmosphericMidColor",
    )
    val bottomColor by animateColorAsState(
        targetValue = theme.bottomColor,
        animationSpec = tween(THEME_TRANSITION_MS),
        label = "atmosphericBottomColor",
    )
    val glowColor by animateColorAsState(
        targetValue = theme.glowColor,
        animationSpec = tween(THEME_TRANSITION_MS),
        label = "atmosphericGlowColor",
    )
    val glowAlpha by animateFloatAsState(
        targetValue = theme.glowAlpha,
        animationSpec = tween(THEME_TRANSITION_MS),
        label = "atmosphericGlowAlpha",
    )

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        AtmosphericShaderBox(
            topColor = topColor,
            midColor = midColor,
            bottomColor = bottomColor,
            glowColor = glowColor,
            glowAlpha = glowAlpha,
            modifier = modifier,
        )
    } else {
        AtmosphericLegacyBox(
            topColor = topColor,
            midColor = midColor,
            bottomColor = bottomColor,
            glowColor = glowColor,
            glowAlpha = glowAlpha,
            modifier = modifier,
        )
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AtmosphericShaderBox(
    topColor: Color,
    midColor: Color,
    bottomColor: Color,
    glowColor: Color,
    glowAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val shader = remember { RuntimeShader(ATMOSPHERIC_SHADER_SRC) }
    val brush = remember(shader) { ShaderBrush(shader) }

    Box(
        modifier = modifier.drawBehind {
            if (size.width <= 0f || size.height <= 0f) return@drawBehind
            shader.setFloatUniform("uResolution", size.width, size.height)
            shader.setFloatUniform("uTopColor", topColor.red, topColor.green, topColor.blue)
            shader.setFloatUniform("uMidColor", midColor.red, midColor.green, midColor.blue)
            shader.setFloatUniform("uBottomColor", bottomColor.red, bottomColor.green, bottomColor.blue)
            shader.setFloatUniform("uGlowColor", glowColor.red, glowColor.green, glowColor.blue)
            shader.setFloatUniform("uGlowAlpha", glowAlpha)
            drawRect(brush = brush)
        },
    )
}

@Composable
private fun AtmosphericLegacyBox(
    topColor: Color,
    midColor: Color,
    bottomColor: Color,
    glowColor: Color,
    glowAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val basePaint = remember { Paint(Paint.DITHER_FLAG or Paint.ANTI_ALIAS_FLAG) }
    val glowPaint = remember { Paint(Paint.DITHER_FLAG or Paint.ANTI_ALIAS_FLAG) }

    Box(
        modifier = modifier.drawBehind {
            if (size.width <= 0f || size.height <= 0f) return@drawBehind
            drawIntoCanvas { canvas ->
                val nativeCanvas = canvas.nativeCanvas
                basePaint.shader = LinearGradient(
                    0f,
                    0f,
                    0f,
                    size.height,
                    intArrayOf(topColor.toArgb(), midColor.toArgb(), bottomColor.toArgb()),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
                nativeCanvas.drawRect(0f, 0f, size.width, size.height, basePaint)

                val centerX = size.width * 0.65f
                val centerY = size.height * 0.25f
                val radius = (size.maxDimension * 0.75f).coerceAtLeast(1f)
                glowPaint.shader = RadialGradient(
                    centerX,
                    centerY,
                    radius,
                    intArrayOf(
                        glowColor.copy(alpha = glowAlpha).toArgb(),
                        Color.Transparent.toArgb(),
                    ),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
                nativeCanvas.drawRect(0f, 0f, size.width, size.height, glowPaint)
            }
        },
    )
}
