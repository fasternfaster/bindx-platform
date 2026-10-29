package org.bindx.runtime.service

import java.nio.ByteBuffer
import org.bindx.runtime.engine.LlamaEngine
import org.bindx.runtime.engine.VisionImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sprint 23: a video turn runs only on a model tagged VIDEO (LFM3-VL / Omni), on llama.cpp with a projector. */
class VideoInGateTest {
    @Test
    fun imageTurnsPassUntouched() {
        assertNull(VideoInGate.modelProblem(false, 3, false, "Gemma", "TEXT_LLM,VISION"))
        assertNull(VideoInGate.engineProblem(false, llama = false, llamaHasProjector = false, modelName = "Gemma"))
    }

    @Test
    fun videoNeedsAVideoModel() {
        assertNull(VideoInGate.modelProblem(true, 8, false, "LFM3-VL", "TEXT_LLM,VISION,VIDEO"))
        val problem = VideoInGate.modelProblem(true, 8, false, "Gemma 4", "TEXT_LLM,VISION")
        assertEquals("Gemma 4 cannot read video. Pick an LFM3-VL or LFM3-Omni model for video.", problem)
        assertEquals("A video turn carries no frames.", VideoInGate.modelProblem(true, 0, false, "LFM3-VL", "VIDEO"))
        assertEquals("A silent turn cannot carry video.", VideoInGate.modelProblem(true, 4, true, "LFM3-VL", "VIDEO"))
        assertTrue(VideoInGate.seesVideo(" text_llm , video"))
        assertFalse(VideoInGate.seesVideo(null))
    }

    @Test
    fun videoNeedsLlamaWithAProjector() {
        assertNull(VideoInGate.engineProblem(true, llama = true, llamaHasProjector = true, modelName = "LFM3-VL"))
        assertTrue(VideoInGate.engineProblem(true, llama = false, llamaHasProjector = false, modelName = "X")!!.contains("GGUF"))
        assertTrue(VideoInGate.engineProblem(true, llama = true, llamaHasProjector = false, modelName = "X")!!.contains("mmproj"))
    }

    @Test
    fun videoTurnFlagFromFrames() {
        val buf = ByteBuffer.allocateDirect(4)
        assertFalse(LlamaEngine.isVideoTurn(emptyList()))
        assertFalse(LlamaEngine.isVideoTurn(listOf(VisionImage(buf, 1, 1))))
        assertTrue(LlamaEngine.isVideoTurn(listOf(VisionImage(buf, 1, 1, videoFrame = true), VisionImage(buf, 1, 1, videoFrame = true))))
        assertThrows(IllegalArgumentException::class.java) {
            LlamaEngine.isVideoTurn(listOf(VisionImage(buf, 1, 1, videoFrame = true), VisionImage(buf, 1, 1)))
        }
    }
}
