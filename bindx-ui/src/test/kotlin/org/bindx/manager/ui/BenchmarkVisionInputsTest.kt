package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkImage
import org.bindx.manager.ui.components.playground.BenchmarkVisionInputs
import org.bindx.manager.ui.components.playground.SavedBenchmarkConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkVisionInputsTest {

    @Test
    fun requestModalityIsVisionOnlyWhenImagesRideAlong() {
        assertEquals(Modality.VISION, BenchmarkVisionInputs.requestModality("TEXT_LLM", hasImages = true))
        assertEquals("TEXT_LLM", BenchmarkVisionInputs.requestModality("TEXT_LLM", hasImages = false))
        assertEquals(Modality.TEXT_LLM, BenchmarkVisionInputs.requestModality("", hasImages = false))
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
