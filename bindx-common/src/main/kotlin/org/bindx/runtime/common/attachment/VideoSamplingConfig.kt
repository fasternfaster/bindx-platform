package org.bindx.runtime.common.attachment

import org.bindx.core.FrameMemoryHelper

/**
 * Parameters for sampling frames from a video clip.
 *
 * Multimodal vision architectures typically pair consecutive frames (temporal factor of 2).
 * Sampling ensures an even number of frames (at least 4) up to [maxFrames]
 * (capped at [FrameMemoryHelper.PROTOCOL_MAX_VIDEO_FRAMES]).
 */
data class VideoSamplingConfig(
    val startMs: Long = 0L,
    val endMs: Long? = null,
    val fps: Float = FrameMemoryHelper.VIDEO_FPS.toFloat(),
    val maxFrames: Int = FrameMemoryHelper.DEFAULT_MAX_VIDEO_FRAMES,
) {
    init {
        require(startMs >= 0L) { "startMs cannot be negative: $startMs" }
        require(endMs == null || endMs >= startMs) { "endMs ($endMs) must be >= startMs ($startMs)" }
        require(fps > 0f) { "fps must be positive: $fps" }
        require(maxFrames >= 4) { "maxFrames must be at least 4 for temporal pairing: $maxFrames" }
    }

    /**
     * Presets for one-tap video tuning.
     */
    enum class Preset(val label: String, val fps: Float, val description: String) {
        QUICK_OVERVIEW("Quick", 0.5f, "Fast summary, 1 frame every 2s"),
        BALANCED("Balanced", 1.0f, "Standard overview, 1 frame/s"),
        DETAILED("Detailed", 2.0f, "High fidelity motion, 2 frames/s"),
    }

    companion object {
        /**
         * Dynamically calculates the upper frame ceiling from a model's declared context window
         * without hardcoding any model names.
         *
         * @param contextWindow The native or tuned context length in tokens (e.g. from GGUF header).
         * @param tokensPerFrame Estimated vision tokens per frame (default ~384 tokens/frame).
         */
        fun maxFramesForContext(contextWindow: Int, tokensPerFrame: Int = 384): Int {
            if (contextWindow <= 0) return FrameMemoryHelper.DEFAULT_MAX_VIDEO_FRAMES
            // Reserve ~10% for user prompt and generation response
            val usableTokens = (contextWindow * 0.9f).toInt()
            val rawFrames = (usableTokens / tokensPerFrame).coerceIn(4, FrameMemoryHelper.PROTOCOL_MAX_VIDEO_FRAMES)
            // Stride pairing: ensure even frame count
            return if (rawFrames % 2 == 0) rawFrames else rawFrames - 1
        }
    }
}
