package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkImage
import org.bindx.manager.ui.components.playground.BenchmarkVisionInputs
import org.bindx.manager.ui.components.playground.SavedBenchmarkConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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

    @Test
    fun documentsPrependThePromptAndImagesDoNot() {
        val prompt = BenchmarkVisionInputs.withDocuments(
            "What is this?",
            listOf(
                BenchmarkImage("cat.jpg", "file:///c.jpg"),
                BenchmarkImage("notes.txt", "", BenchmarkImage.KIND_DOCUMENT, "hello notes"),
            ),
        )
        assertTrue(prompt.startsWith("[Attached Document: notes.txt]\nhello notes"))
        assertTrue(prompt.endsWith("\n\nWhat is this?"))
        assertFalse(prompt.contains("cat.jpg"))
    }

    @Test
    fun aBinaryDocumentIsRefusedAndKindRoundTrips() {
        val refused = assertThrows(IllegalArgumentException::class.java) {
            BenchmarkVisionInputs.documentFromBytes("a.bin", byteArrayOf(1, 0, 2))
        }
        assertTrue(refused.message!!.contains("not a text file"))
        val images = listOf(
            BenchmarkImage("cat.jpg", "file:///c.jpg"),
            BenchmarkImage("clip.mp4", "file:///v.mp4", BenchmarkImage.KIND_VIDEO),
            BenchmarkVisionInputs.documentFromBytes("notes.txt", "hello".toByteArray()),
        )
        assertEquals(images, BenchmarkVisionInputs.fromJson(BenchmarkVisionInputs.toJson(images)))
        val old = BenchmarkVisionInputs.fromJson(
            JSONArray().put(JSONObject().put("name", "cat.jpg").put("uri", "file:///c.jpg")),
        ).single()
        assertTrue(old.isImage)
        assertFalse(old.isVideo || old.isDocument)
    }

    @Test
    fun imageAndVideoFollowEveryModelInTheBenchmark() {
        val vision = listOf("TEXT_LLM", "VISION")
        val both = listOf("TEXT_LLM", "VISION", "VIDEO")
        val none = BenchmarkVisionInputs.mediaOffer(emptyList(), 0, 0)
        assertFalse(none.images || none.video)
        assertTrue(none.note!!.contains("Add models"))
        val ready = BenchmarkVisionInputs.mediaOffer(listOf(both, both), 0, 0)
        assertTrue(ready.images && ready.video)
        val mixed = BenchmarkVisionInputs.mediaOffer(listOf(vision, both), 0, 0)
        assertTrue(mixed.images)
        assertFalse(mixed.video)
        val withVideo = BenchmarkVisionInputs.mediaOffer(listOf(both), 0, 1)
        assertFalse(withVideo.images || withVideo.video)
    }
}
