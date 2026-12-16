package org.bindx.chat.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import org.bindx.chat.ui.theme.ChatTheme

internal const val AURORA_SHADER_SRC = """
    uniform float2 uResolution;
    uniform float uTime;
    uniform float uAmplitude;
    uniform float uBlend;
    uniform float3 uColor1;
    uniform float3 uColor2;
    uniform float3 uColor3;

    vec3 permute(vec3 x) {
        return mod(((x * 34.0) + 1.0) * x, 289.0);
    }

    float snoise(vec2 v) {
        const vec4 C = vec4(
            0.211324865405187, 0.366025403784439,
            -0.577350269189626, 0.024390243902439
        );
        vec2 i  = floor(v + dot(v, C.yy));
        vec2 x0 = v - i + dot(i, C.xx);
        vec2 i1 = (x0.x > x0.y) ? vec2(1.0, 0.0) : vec2(0.0, 1.0);
        vec4 x12 = x0.xyxy + C.xxzz;
        x12.xy -= i1;
        i = mod(i, 289.0);

        vec3 p = permute(
            permute(i.y + vec3(0.0, i1.y, 1.0))
          + i.x + vec3(0.0, i1.x, 1.0)
        );

        vec3 m = max(
            0.5 - vec3(
                dot(x0, x0),
                dot(x12.xy, x12.xy),
                dot(x12.zw, x12.zw)
            ),
            0.0
        );
        m = m * m;
        m = m * m;

        vec3 x = 2.0 * fract(p * C.www) - 1.0;
        vec3 h = abs(x) - 0.5;
        vec3 ox = floor(x + 0.5);
        vec3 a0 = x - ox;
        m *= 1.79284291400159 - 0.85373472095314 * (a0 * a0 + h * h);

        vec3 g;
        g.x  = a0.x  * x0.x  + h.x  * x0.y;
        g.yz = a0.yz * x12.xz + h.yz * x12.yw;
        return 130.0 * dot(m, g);
    }

    half4 main(float2 fragCoord) {
        vec2 uv = vec2(fragCoord.x / uResolution.x, 1.0 - (fragCoord.y / uResolution.y));

        vec3 rampColor;
        if (uv.x < 0.5) {
            rampColor = mix(uColor1, uColor2, uv.x * 2.0);
        } else {
            rampColor = mix(uColor2, uColor3, (uv.x - 0.5) * 2.0);
        }

        float height = snoise(vec2(uv.x * 2.0 + uTime * 0.1, uTime * 0.25)) * 0.5 * uAmplitude;
        height = exp(height);
        height = (uv.y * 2.0 - height + 0.2);
        float intensity = 0.6 * height;

        float midPoint = 0.20;
        float auroraAlpha = smoothstep(midPoint - uBlend * 0.5, midPoint + uBlend * 0.5, intensity);

        vec3 auroraColor = intensity * rampColor;
        return half4(auroraColor * auroraAlpha, auroraAlpha);
    }
"""

private val AuroraCyan = Color(0xFF00D8FF)
private val AuroraGreen = Color(0xFF7CFF67)
private val MahoganyCoral = Color(0xFFFF8A65)
private val MahoganyGold = Color(0xFFFFD54F)
private val MahoganyRose = Color(0xFFE57373)

internal fun auroraPaletteFor(theme: ChatTheme): List<Color> = when (theme.id) {
    "mahogany", "ember", "solstice", "twilight" -> listOf(MahoganyCoral, MahoganyGold, MahoganyRose)
    "nebula", "plum" -> listOf(Color(0xFF8B5CF6), Color(0xFFC084FC), Color(0xFF6366F1))
    "obsidian", "abyss", "pine", "trench", "borealis" -> listOf(AuroraCyan, AuroraGreen, AuroraCyan)
    else -> if (theme.isDark) {
        listOf(AuroraCyan, AuroraGreen, AuroraCyan)
    } else {
        listOf(
            lerp(theme.topColor, Color(0xFF42A5F5), 0.42f),
            lerp(theme.glowColor, Color(0xFF80CBC4), 0.35f),
            lerp(theme.bottomColor, Color(0xFF64B5F6), 0.38f),
        )
    }
}

@Composable
internal fun AuroraBackground(
    modifier: Modifier = Modifier,
    colorStops: List<Color> = listOf(AuroraCyan, AuroraGreen, AuroraCyan),
    amplitude: Float = 1.2f,
    blend: Float = 0.6f,
    speed: Float = 0.8f,
    useLightweightGradient: Boolean = false,
    isDark: Boolean = true,
) {
    val baseColor = if (isDark) Color.Black.copy(alpha = 0.35f) else Color.Transparent
    val layerAlpha = if (isDark) 1f else 0.52f
    Box(
        modifier = modifier
            .background(baseColor)
            .graphicsLayer { alpha = layerAlpha },
    ) {
        when {
            useLightweightGradient -> AuroraLightweightGradient(colorStops = colorStops, isDark = isDark)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                AuroraShaderCanvas(
                    colorStops = colorStops,
                    amplitude = amplitude,
                    blend = blend,
                    speed = speed,
                )
            }
            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    colorStops[0].copy(alpha = if (isDark) 0.5f else 0.38f),
                                    if (isDark) Color.Black else Color.Transparent,
                                ),
                            ),
                        ),
                )
            }
        }
    }
}

@Composable
private fun AuroraLightweightGradient(
    colorStops: List<Color>,
    isDark: Boolean = true,
) {
    val transition = rememberInfiniteTransition(label = "aurora_lightweight")
    val driftPrimary by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "aurora_drift_primary",
    )
    val driftSecondary by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "aurora_drift_secondary",
    )
    val primaryColor = colorStops.getOrElse(0) { AuroraCyan }
    val secondaryColor = colorStops.getOrElse(1) { AuroraGreen }
    val primaryBrush = remember(primaryColor) {
        Brush.verticalGradient(
            colors = listOf(
                primaryColor.copy(alpha = 0.52f),
                primaryColor.copy(alpha = 0.16f),
                if (isDark) Color.Black else Color.Transparent,
            ),
        )
    }
    val secondaryBrush = remember(secondaryColor) {
        Brush.radialGradient(
            colors = listOf(
                secondaryColor.copy(alpha = 0.42f),
                secondaryColor.copy(alpha = 0.10f),
                Color.Transparent,
            ),
            center = Offset(0.5f, 0.25f),
            radius = 900f,
        )
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = 0.72f + 0.28f * driftPrimary
                scaleY = 1.0f + 0.12f * driftPrimary
                translationY = -48f * driftPrimary
            }
            .background(primaryBrush),
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = 0.55f + 0.45f * driftSecondary
                scaleX = 1.05f + 0.15f * driftSecondary
                translationX = (-60f + 120f * driftSecondary)
                translationY = 40f * (1f - driftSecondary)
            }
            .background(secondaryBrush),
    )
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AuroraShaderCanvas(
    colorStops: List<Color>,
    amplitude: Float,
    blend: Float,
    speed: Float,
) {
    val shader = remember { RuntimeShader(AURORA_SHADER_SRC) }
    val shaderBrush = remember(shader) { ShaderBrush(shader) }
    val time by produceState(0f, speed) {
        val startTime = withInfiniteAnimationFrameMillis { it }
        while (true) {
            withInfiniteAnimationFrameMillis { frameTime ->
                value = ((frameTime - startTime) / 1000f) * speed
            }
        }
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        shader.setFloatUniform("uResolution", size.width, size.height)
        shader.setFloatUniform("uTime", time)
        shader.setFloatUniform("uAmplitude", amplitude)
        shader.setFloatUniform("uBlend", blend)
        shader.setFloatUniform("uColor1", colorStops[0].red, colorStops[0].green, colorStops[0].blue)
        shader.setFloatUniform("uColor2", colorStops[1].red, colorStops[1].green, colorStops[1].blue)
        shader.setFloatUniform("uColor3", colorStops[2].red, colorStops[2].green, colorStops[2].blue)
        drawRect(brush = shaderBrush)
    }
}
