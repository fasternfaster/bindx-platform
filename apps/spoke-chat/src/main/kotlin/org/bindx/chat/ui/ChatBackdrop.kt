package org.bindx.chat.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import org.bindx.chat.ui.theme.ChatTheme
import org.bindx.chat.ui.theme.ChatThemes

internal const val BACKDROP_SCRIM_ALPHA = 0.50f

internal val LocalBackdropActive = compositionLocalOf { false }

internal val BackdropTextShadow = Shadow(
    color = Color.Black.copy(alpha = 0.9f),
    offset = Offset(0f, 1.5f),
    blurRadius = 6f,
)

internal fun backdropSubtleColor(active: Boolean, base: Color, lifted: Color): Color =
    if (active) lifted else base

internal fun backdropFaintAlpha(active: Boolean, base: Float = 0.45f, lifted: Float = 0.90f): Float =
    if (active) lifted else base

internal fun backdropTextShadow(active: Boolean): Shadow? =
    if (active) BackdropTextShadow else null

internal fun Modifier.backdropIconShadow(active: Boolean): Modifier =
    if (active) {
        this.drawBehind {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent),
                    center = center,
                    radius = size.maxDimension * 0.75f,
                ),
            )
        }
    } else {
        this
    }

internal enum class ChatBackdrop {
    Black,
    Prism,
    Aurora,
}

internal fun isGpuAcceleratedBackdrop(
    route: String?,
    modelFormat: String?,
    isCloud: Boolean,
): Boolean {
    if (isCloud) return false
    if (modelFormat.equals("TENSORFOLD", ignoreCase = true)) return true
    val r = route.orEmpty()
    return r.contains("GPU", ignoreCase = true) ||
        r.contains("Vulkan", ignoreCase = true) ||
        r.contains("OpenCL", ignoreCase = true)
}

internal fun chatBackdrop(
    isPreparing: Boolean,
    animationsEnabled: Boolean = true,
): ChatBackdrop {
    if (!animationsEnabled) return ChatBackdrop.Black
    if (AuroraVisibility.show(isPreparing)) return ChatBackdrop.Aurora
    return ChatBackdrop.Black
}

private const val BACKDROP_FADE_MS = 420

/**
 * Fades the current shader to black, then fades the next one in.
 * Idle only fades out. One shader is composed at a time.
 */
@Composable
internal fun ChatBackdropLayer(
    backdrop: ChatBackdrop,
    modifier: Modifier = Modifier,
    useLightweightAurora: Boolean = false,
    theme: ChatTheme = ChatThemes.Abyss,
) {
    val fade = remember { Animatable(0f) }
    var shown by remember { mutableStateOf(ChatBackdrop.Black) }

    LaunchedEffect(backdrop) {
        if (shown != backdrop && shown != ChatBackdrop.Black && fade.value > 0f) {
            fade.animateTo(0f, animationSpec = tween(BACKDROP_FADE_MS))
        }
        shown = backdrop
        val target = if (backdrop == ChatBackdrop.Black) 0f else 1f
        if (fade.value == target) return@LaunchedEffect
        if (target == 0f) {
            fade.snapTo(0f)
        } else {
            fade.snapTo(0f)
            fade.animateTo(1f, animationSpec = tween(BACKDROP_FADE_MS))
        }
    }

    if (shown != ChatBackdrop.Black) {
        Box(modifier.graphicsLayer { alpha = fade.value }) {
            when (shown) {
                ChatBackdrop.Aurora -> AuroraBackground(
                    modifier = Modifier.fillMaxSize(),
                    colorStops = auroraPaletteFor(theme),
                    useLightweightGradient = useLightweightAurora,
                    isDark = theme.isDark,
                )
                ChatBackdrop.Prism -> PrismBackground(Modifier.fillMaxSize())
                ChatBackdrop.Black -> Unit
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (theme.isDark) {
                            Color.Black.copy(alpha = BACKDROP_SCRIM_ALPHA)
                        } else {
                            Color.White.copy(alpha = 0.14f)
                        },
                    ),
            )
        }
    }
}
