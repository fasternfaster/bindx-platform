package org.bindx.runtime.common.ui.audio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.pow
import kotlinx.coroutines.delay

/**
 * Fixed-size circular buffer for waveform amplitude history.
 * Tracks [frameTick] as Compose state so visualizers redraw smoothly on updates.
 */
class WaveformRingBuffer(val capacity: Int = 120) {
    private val buffer = FloatArray(capacity)
    private var writeHead = 0

    var frameTick by mutableLongStateOf(0L)
        private set

    /**
     * Pushes a new normalized amplitude sample (0.0f .. 1.0f) into the ring buffer.
     */
    fun pushSample(amplitude: Float) {
        buffer[writeHead % capacity] = amplitude.coerceIn(0f, 1f)
        writeHead++
        frameTick++
    }

    /**
     * Retrieves the chronological sample at logical index [logicalIndex] (0 = oldest, capacity - 1 = newest).
     */
    fun getChronologicalSample(logicalIndex: Int): Float {
        if (logicalIndex < 0 || logicalIndex >= capacity) return 0f
        if (writeHead < capacity) {
            val validStartIndex = capacity - writeHead
            if (logicalIndex < validStartIndex) return 0f
            return buffer[logicalIndex - validStartIndex]
        }
        val circularIndex = (writeHead + logicalIndex) % capacity
        return buffer[circularIndex]
    }

    fun clear() {
        buffer.fill(0f)
        writeHead = 0
        frameTick++
    }
}

/**
 * Scrolling pill-bar waveform visualizer.
 * Renders vertical rounded pill bars scrolling leftward as audio is captured.
 * Silent frames display as muted dots; spoken frames expand into full-height pills.
 */
@Composable
fun ScrollingPillBarWaveform(
    ringBuffer: WaveformRingBuffer,
    modifier: Modifier = Modifier,
    activeColor: Color = Color(0xFF00E5FF),
    silentDotColor: Color = Color(0xFF37474F),
    barWidth: Dp = 3.dp,
    barGap: Dp = 3.dp,
) {
    val tick = ringBuffer.frameTick // Observe state for redraw

    Canvas(modifier = modifier) {
        @Suppress("UNUSED_VARIABLE")
        val trigger = tick // Read inside draw scope
        val wPx = barWidth.toPx()
        val gapPx = barGap.toPx()
        val step = wPx + gapPx
        if (step <= 0f || size.width <= 0f) return@Canvas

        val visibleBars = (size.width / step).toInt().coerceAtMost(ringBuffer.capacity)
        val centerY = size.height / 2f
        val maxBarHeight = size.height * 0.92f

        val startBufferIndex = ringBuffer.capacity - visibleBars

        for (i in 0 until visibleBars) {
            val amp = ringBuffer.getChronologicalSample(startBufferIndex + i)
            val x = i * step

            // Flatline = tiny pill/dot of height wPx; Speech = scaled height
            val height = max(wPx, amp * maxBarHeight)
            val topY = centerY - (height / 2f)
            val color = if (amp <= 0.01f) silentDotColor else activeColor

            drawRoundRect(
                color = color,
                topLeft = Offset(x, topY),
                size = Size(wPx, height),
                cornerRadius = CornerRadius(wPx / 2f, wPx / 2f),
            )
        }
    }
}

/**
 * High-level audio visualizer integrating [ScrollingPillBarWaveform] with built-in
 * noise gate, envelope follower, and continuous frame ticker.
 */
@Composable
fun AudioWaveformVisualizer(
    rmsLevel: Float, // 0.0 to 10.0 scale from audio mic / player
    isActive: Boolean, // True when recording or streaming
    modifier: Modifier = Modifier,
    activeColor: Color = Color(0xFF00E676),
    idleColor: Color = Color(0xFF37474F),
    backgroundColor: Color = Color(0xFF141920),
    sampleCount: Int = 120,
    noiseFloor: Float = 1.2f, // Ignore steady fan / ambient noise below this level
    barWidth: Dp = 3.dp,
    barGap: Dp = 3.dp,
) {
    val ringBuffer = remember { WaveformRingBuffer(sampleCount) }
    var currentEnvelope by remember { mutableFloatStateOf(0f) }

    // Update envelope from incoming rmsLevel with noise gating and power-law scaling
    val effectiveRms = if (isActive) rmsLevel else 0f
    val gated = (effectiveRms - noiseFloor).coerceAtLeast(0f)
    val maxDynamicRange = (10f - noiseFloor).coerceAtLeast(1f)
    val normalized = (gated / maxDynamicRange).coerceIn(0f, 1f)
    val targetAmp = normalized.toDouble().pow(1.6).toFloat()

    if (targetAmp > currentEnvelope) {
        currentEnvelope = targetAmp
    } else {
        currentEnvelope = currentEnvelope * 0.75f + targetAmp * 0.25f
    }

    LaunchedEffect(isActive) {
        while (true) {
            val sample = if (isActive) currentEnvelope else 0f
            ringBuffer.pushSample(sample)
            delay(33L) // ~30 FPS smooth scrolling
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(backgroundColor),
        contentAlignment = Alignment.Center,
    ) {
        ScrollingPillBarWaveform(
            ringBuffer = ringBuffer,
            modifier = Modifier.fillMaxSize(),
            activeColor = activeColor,
            silentDotColor = idleColor,
            barWidth = barWidth,
            barGap = barGap,
        )
    }
}
