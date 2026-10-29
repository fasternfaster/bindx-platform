package org.bindx.manager.ui

import org.bindx.manager.ui.components.playground.PlaygroundVideo
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sprint 23: Playground video clips are sampled at 2 fps from the start, 32 frames at most, all one size. */
class PlaygroundVideoTest {
    @Test
    fun samplesTwoFramesPerSecondCapped() {
        assertEquals(listOf(0L), PlaygroundVideo.sampleTimesUs(0))
        assertEquals(listOf(0L, 500_000L, 1_000_000L), PlaygroundVideo.sampleTimesUs(1_200))
        assertEquals(4, PlaygroundVideo.sampleTimesUs(2_000).size)
        val long = PlaygroundVideo.sampleTimesUs(60_000)
        assertEquals(PlaygroundVideo.MAX_FRAMES, long.size)
        assertEquals(15_500_000L, long.last())
    }

    @Test
    fun frameSizeKeepsAspectWithEvenEdges() {
        assertEquals(512 to 288, PlaygroundVideo.frameSize(1920, 1080, 512))
        assertEquals(288 to 512, PlaygroundVideo.frameSize(1080, 1920, 512))
        assertEquals(320 to 240, PlaygroundVideo.frameSize(320, 240, 512))
        assertEquals(2 to 2, PlaygroundVideo.frameSize(1, 1, 512))
    }

    @Test
    fun summaryAndBubbleNameTheClip() {
        assertEquals("clip.mp4 • 3.0 s • 6 frames", PlaygroundVideo.summary("clip.mp4", 3_000))
        assertEquals("long.mp4 • 40.0 s • 32 frames (first 16 s)", PlaygroundVideo.summary("long.mp4", 40_000))
        assertEquals("[Video: a]\nwhat?", PlaygroundVideo.bubbleText("what?", "a"))
        assertEquals("what?", PlaygroundVideo.bubbleText("what?", null))
    }

    @Test
    fun onlyVideoTaggedModelsOfferClips() {
        assertTrue(PlaygroundVideo.seesVideo(PlaygroundModel("vl", "LFM3-VL", "VISION", modalitiesCsv = "TEXT_LLM,VISION,VIDEO")))
        assertFalse(PlaygroundVideo.seesVideo(PlaygroundModel("g", "Gemma", "VISION", modalitiesCsv = "TEXT_LLM,VISION")))
    }
}
