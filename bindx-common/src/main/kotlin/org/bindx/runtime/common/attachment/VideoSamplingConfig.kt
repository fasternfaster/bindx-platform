package org.bindx.runtime.common.attachment

import org.bindx.core.FrameMemoryHelper

/**
 * Parameters for sampling frames from a video clip.
 *
 * Liquid AI LFM3 models (LFM3-VL-2B and LFM3-Omni-2B) have a temporal stride / factor of 2,
 * pairing consecutive frames. Sampling ensures an even number of frames (at least 4)
 * up to [maxFrames] (capped at [FrameMemoryHelper.MAX_VIDEO_FRAMES_VL]).
 */
data class VideoSamplingConfig(
    val startMs: Long = 0L,
    val endMs: Long? = null,
    val fps: Float = FrameMemoryHelper.VIDEO_FPS.toFloat(),
    val maxFrames: Int = FrameMemoryHelper.MAX_VIDEO_FRAMES_OMNI,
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
}
