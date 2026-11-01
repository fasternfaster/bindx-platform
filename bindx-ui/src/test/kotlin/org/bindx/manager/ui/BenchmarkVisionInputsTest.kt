package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkImage
import org.bindx.manager.ui.components.playground.BenchmarkVisionInputs
import org.bindx.manager.ui.components.playground.SavedBenchmarkConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkVisionInputsTest {

    @Test
    fun visionSupportComesFromPrimaryOrCsvOrMultimodal() {
        assertTrue(BenchmarkVisionInputs.supportsVision("VISION", ""))
        assertTrue(BenchmarkVisionInputs.supportsVision("TEXT_LLM", "TEXT_LLM,VISION"))
        assertTrue(BenchmarkVisionInputs.supportsVision("MULTIMODAL", ""))
        assertFalse(BenchmarkVisionInputs.supportsVision("TEXT_LLM", ""))
    }

    @Test
    fun requestModalityIsVisionOnlyWhenImagesRideAlong() {
        assertEquals(Modality.VISION, BenchmarkVisionInputs.requestModality("TEXT_LLM", hasImages = true))
        assertEquals("TEXT_LLM", BenchmarkVisionInputs.requestModality("TEXT_LLM", hasImages = false))
        assertEquals(Modality.TEXT_LLM, BenchmarkVisionInputs.requestModality("", hasImages = false))
    }

    @Test
    fun textOnlyModelWithImagesFailsFastWithReason() {
        val reason = BenchmarkVisionInputs.incompatibility("Qwen 1.7B", "TEXT_LLM", "", imageCount = 1)
        assertNotNull(reason)
        assertTrue(reason!!.contains("Qwen 1.7B"))
        assertNull(BenchmarkVisionInputs.incompatibility("Qwen 1.7B", "TEXT_LLM", "", imageCount = 0))
        assertNull(BenchmarkVisionInputs.incompatibility("Gemma", "TEXT_LLM", "VISION", imageCount = 2))
    }

    @Test
    fun imageRowShowsForVisionModelsOrAttachedImages() {
        assertTrue(BenchmarkVisionInputs.showImagePicker(listOf(listOf("TEXT_LLM", "VISION")), 0))
        assertTrue(BenchmarkVisionInputs.showImagePicker(listOf(listOf("TEXT_LLM")), 1))
        assertFalse(BenchmarkVisionInputs.showImagePicker(listOf(listOf("TEXT_LLM")), 0))
    }

    @Test
    fun savedConfigRoundTripsImages() {
        val cfg = SavedBenchmarkConfig(
            name = "Vision",
            prompts = listOf("What is in the image?"),
            images = listOf(BenchmarkImage("cat.jpg", "file:///data/x/attachments/att_1.jpg")),
        )
        val back = SavedBenchmarkConfig.fromJson(cfg.toJson())
        assertEquals(cfg.images, back.images)
        // Old configs without "images" load with none.
        val legacy = cfg.toJson().apply { remove("images") }
        assertTrue(SavedBenchmarkConfig.fromJson(legacy).images.isEmpty())
    }
}
