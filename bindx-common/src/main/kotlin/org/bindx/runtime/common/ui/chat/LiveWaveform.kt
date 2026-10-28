package org.bindx.runtime.common.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import org.bindx.runtime.common.ui.audio.AudioWaveformVisualizer

/**
 * The STT Playground's scrolling mic graph (Sprint 22 Task 15), on its own: the waveform of [SnippetCapture]
 * and of [ChatComposer] while its mic records. [rmsLevel] is 0..10; [isActive] false draws the idle line.
 */
@Composable
fun LiveWaveform(
    rmsLevel: Float,
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
    color: Color = Color(0xFF00E676),
) {
    AudioWaveformVisualizer(
        rmsLevel = rmsLevel,
        isActive = isActive,
        modifier = modifier,
        activeColor = color,
    )
}
