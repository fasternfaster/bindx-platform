package org.bindx.runtime.common.attachment

import kotlin.math.roundToLong

/**
 * Estimates video processing latency and token count without extracting frames.
 * Uses probed metadata and hardware profile performance constants.
 */
object VideoLatencyEstimator {
    /** Threshold in seconds over which the video configuration sheet is presented to the user. */
    const val SHEET_TRIGGER_ESTIMATED_SECONDS = 60L

    /** Tokens per frame cap for LFM3 vision encoder. */
    const val TOKENS_PER_FRAME_CAP = 768

    // Baseline calibrated constants for mobile chipsets (Snapdragon 8 Gen 3/4)
    // Decode via MediaMetadataRetriever / MediaCodec scaled to 512px
    @Volatile
    var avgDecodeMsPerFrame: Float = 20f

    // Vision projector/encoder prefill latency per frame (Adreno OpenCL / Hexagon NPU)
    @Volatile
    var avgVisionEncodeMsPerFrame: Float = 45f

    /**
     * Estimated total time in seconds to decode and encode [frameCount] video frames.
     */
    fun estimateLatencySeconds(frameCount: Int): Float {
        if (frameCount <= 0) return 0f
        val totalMs = frameCount * (avgDecodeMsPerFrame + avgVisionEncodeMsPerFrame)
        return totalMs / 1000f
    }

    /**
     * Estimated tokens ingested by the vision encoder for [frameCount] frames.
     * Consecutive frames are paired (temporal factor 2).
     */
    fun estimateVisionTokens(frameCount: Int): Int {
        if (frameCount <= 0) return 0
        // LFM3 pairs consecutive frames into temporal blocks; each pair produces up to TOKENS_PER_FRAME_CAP tokens
        val pairs = (frameCount + 1) / 2
        return pairs * TOKENS_PER_FRAME_CAP
    }

    /**
     * Updates the running moving average of decode and vision encode timings from observed telemetry.
     */
    fun updateTelemetryMetrics(measuredDecodeMsPerFrame: Float, measuredEncodeMsPerFrame: Float) {
        if (measuredDecodeMsPerFrame > 0f) {
            avgDecodeMsPerFrame = (avgDecodeMsPerFrame * 0.7f) + (measuredDecodeMsPerFrame * 0.3f)
        }
        if (measuredEncodeMsPerFrame > 0f) {
            avgVisionEncodeMsPerFrame = (avgVisionEncodeMsPerFrame * 0.7f) + (measuredEncodeMsPerFrame * 0.3f)
        }
    }
}
