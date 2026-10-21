package org.bindx.chat.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import kotlin.math.cos
import kotlin.math.sin

internal const val PRISM_SHADER_SRC = """
    uniform float2 uResolution;
    uniform float uTime;
    uniform float uHeight;
    uniform float uBaseHalf;
    uniform float uScale;
    uniform float uGlow;
    uniform float uNoise;
    uniform float uColorFreq;
    uniform float3 uRotRow0;
    uniform float3 uRotRow1;
    uniform float3 uRotRow2;

    float hash21(vec2 p) {
        p = fract(p * vec2(123.34, 456.21));
        p += dot(p, p + 45.32);
        return fract(p.x * p.y);
    }

    float sdPrismOctahedron(vec3 p) {
        vec3 q = abs(p);
        float d1 = q.x / uBaseHalf + q.y / uHeight + q.z / uBaseHalf - 1.0;
        float d2 = max(q.x - uBaseHalf, max(q.y - uHeight, q.z - uBaseHalf));
        return mix(d1 * 0.577, d2, 0.15);
    }

    vec3 spectralPalette(float t) {
        vec3 a = vec3(0.5, 0.5, 0.5);
        vec3 b = vec3(0.5, 0.5, 0.5);
        vec3 c = vec3(1.0, 1.0, 1.0);
        vec3 d = vec3(0.00, 0.33, 0.67);
        return a + b * cos(6.28318 * (c * t + d));
    }

    half4 main(float2 fragCoord) {
        vec2 uv = (fragCoord - 0.5 * uResolution) / min(uResolution.x, uResolution.y);
        uv /= (uScale * 0.28);

        vec3 ro = vec3(0.0, 0.0, -5.5);
        vec3 rd = normalize(vec3(uv, 1.4));

        vec3 accumulatedColor = vec3(0.0);
        float t = 1.5;

        for (int i = 0; i < 48; i++) {
            vec3 p = ro + rd * t;
            vec3 rp = vec3(
                dot(uRotRow0, p),
                dot(uRotRow1, p),
                dot(uRotRow2, p)
            );
            rp += 0.12 * sin(rp.zxy * uColorFreq + uTime * 0.8);
            float d = abs(sdPrismOctahedron(rp));
            float attenuation = 1.0 / (1.0 + d * d * 28.0);
            float phase = length(rp) * 0.35 - uTime * 0.25 + float(i) * 0.015;
            vec3 spectrum = spectralPalette(phase * uColorFreq);
            accumulatedColor += spectrum * attenuation * 0.045 * uGlow;
            t += max(d * 0.35, 0.04);
            if (t > 9.5) break;
        }

        accumulatedColor = 1.0 - exp(-accumulatedColor * 1.6);

        if (uNoise > 0.0) {
            float n = (hash21(fragCoord + fract(uTime) * 100.0) - 0.5) * uNoise;
            accumulatedColor = clamp(accumulatedColor + n, 0.0, 1.0);
        }

        float alpha = clamp(max(accumulatedColor.r, max(accumulatedColor.g, accumulatedColor.b)), 0.0, 1.0);
        return half4(accumulatedColor, alpha);
    }
"""

@Composable
internal fun PrismBackground(
    modifier: Modifier = Modifier,
    scale: Float = 3.9f,
    height: Float = 3.2f,
    baseWidth: Float = 2.0f,
    timeScale: Float = 0.5f,
    glow: Float = 1.2f,
    noise: Float = 0.08f,
    colorFrequency: Float = 1.0f,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    Box(modifier = modifier.background(Color.Black)) {
        PrismShaderCanvas(
            scale = scale,
            height = height,
            baseWidth = baseWidth,
            timeScale = timeScale,
            glow = glow,
            noise = noise,
            colorFrequency = colorFrequency,
        )
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun PrismShaderCanvas(
    scale: Float,
    height: Float,
    baseWidth: Float,
    timeScale: Float,
    glow: Float,
    noise: Float,
    colorFrequency: Float,
) {
    val shader = remember { RuntimeShader(PRISM_SHADER_SRC) }
    val shaderBrush = remember(shader) { ShaderBrush(shader) }
    val time by produceState(0f, timeScale) {
        val startTime = withInfiniteAnimationFrameMillis { it }
        while (true) {
            withInfiniteAnimationFrameMillis { frameTime ->
                value = ((frameTime - startTime) / 1000f) * timeScale
            }
        }
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        shader.setFloatUniform("uResolution", size.width, size.height)
        shader.setFloatUniform("uTime", time)
        shader.setFloatUniform("uHeight", height.coerceAtLeast(0.1f))
        shader.setFloatUniform("uBaseHalf", (baseWidth * 0.5f).coerceAtLeast(0.1f))
        shader.setFloatUniform("uScale", scale.coerceAtLeast(0.1f))
        shader.setFloatUniform("uGlow", glow)
        shader.setFloatUniform("uNoise", noise)
        shader.setFloatUniform("uColorFreq", colorFrequency)

        val yaw = time * 0.7f
        val pitch = sin(time * 0.5f) * 0.6f
        val roll = cos(time * 0.4f) * 0.4f
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cp = cos(pitch)
        val sp = sin(pitch)
        val cr = cos(roll)
        val sr = sin(roll)

        shader.setFloatUniform(
            "uRotRow0",
            cy * cr + sy * sp * sr,
            -cy * sr + sy * sp * cr,
            sy * cp,
        )
        shader.setFloatUniform("uRotRow1", cp * sr, cp * cr, -sp)
        shader.setFloatUniform(
            "uRotRow2",
            -sy * cr + cy * sp * sr,
            sy * sr + cy * sp * cr,
            cy * cp,
        )
        drawRect(brush = shaderBrush)
    }
}
