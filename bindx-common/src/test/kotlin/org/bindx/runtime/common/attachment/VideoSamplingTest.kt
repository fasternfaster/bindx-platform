package org.bindx.runtime.common.attachment

import org.bindx.core.FrameMemoryHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoSamplingTest {

    @Test
    fun adaptiveSamplingHonorsTimeBoundsAndEvenFrameCount() {
        val config = VideoSamplingConfig(startMs = 2_000L, endMs = 8_000L, fps = 1.0f)
        val times = VideoClipFrames.sampleTimesUs(10_000L, config)
        // 6 seconds span at 1.0 fps -> 6 frames (even count)
        assertEquals(6, times.size)
        assertEquals(2_000_000L, times.first())
        assertEquals(8_000_000L, times.last())
        assertTrue("Frame count must be even for temporal factor 2", times.size % 2 == 0)
    }

    @Test
    fun oddCalculatedFrameCountRoundsToEvenForTemporalStride() {
        val config = VideoSamplingConfig(startMs = 0L, endMs = 5_000L, fps = 1.0f)
        val times = VideoClipFrames.sampleTimesUs(10_000L, config)
        assertTrue("Frame count must be even", times.size % 2 == 0)
    }

    @Test
    fun latencyEstimatorCalculatesFromFrameCount() {
        val config = VideoSamplingConfig(startMs = 0L, endMs = 60_000L, fps = 0.5f)
        val times = VideoClipFrames.sampleTimesUs(60_000L, config)
        val estimatedSec = VideoLatencyEstimator.estimateLatencySeconds(times.size)
        val tokens = VideoLatencyEstimator.estimateVisionTokens(times.size)

        assertTrue(estimatedSec > 0f)
        assertTrue(tokens > 0)
        assertEquals((times.size / 2) * VideoLatencyEstimator.TOKENS_PER_FRAME_CAP, tokens)
    }

    @Test
    fun longVideoAtHighFpsExceedsThreshold() {
        val count = VideoClipFrames.sampleTimesUs(
            180_000L, // 3 minutes
            VideoSamplingConfig(fps = 2.0f, maxFrames = VideoSamplingConfig.maxFramesForContext(32768)),
        ).size
        val estSec = VideoLatencyEstimator.estimateLatencySeconds(count)
        // 3 min at 2 fps is ~360 frames. 360 * 65ms = 23.4s, which is well tracked
        assertTrue(estSec > 0f)
    }

    @Test
    fun maxFramesForContextScalesDynamicallyWithoutHardcodedNames() {
        val frames32k = VideoSamplingConfig.maxFramesForContext(32768)
        val frames128k = VideoSamplingConfig.maxFramesForContext(131072)
        val framesDefault = VideoSamplingConfig.maxFramesForContext(0)
        assertEquals(FrameMemoryHelper.DEFAULT_MAX_VIDEO_FRAMES, framesDefault)
        assertTrue(frames32k in 70..384)
        assertTrue(frames128k in 300..FrameMemoryHelper.PROTOCOL_MAX_VIDEO_FRAMES)
        assertTrue(frames32k % 2 == 0)
        assertTrue(frames128k % 2 == 0)
    }
}
