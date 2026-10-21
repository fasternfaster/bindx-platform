package org.bindx.chat.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

internal enum class ChatBackdrop {
    Black,
    Prism,
    Aurora,
}

internal fun chatBackdrop(
    isGenerating: Boolean,
    voiceOverlay: Boolean,
    composerText: String,
    animationsEnabled: Boolean = true,
): ChatBackdrop {
    if (!animationsEnabled) return ChatBackdrop.Black
    if (AuroraVisibility.show(isGenerating, voiceOverlay)) return ChatBackdrop.Aurora
    if (composerText.isNotBlank()) return ChatBackdrop.Prism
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
                ChatBackdrop.Aurora -> AuroraBackground(Modifier.fillMaxSize())
                ChatBackdrop.Prism -> PrismBackground(Modifier.fillMaxSize())
                ChatBackdrop.Black -> Unit
            }
        }
    }
}
