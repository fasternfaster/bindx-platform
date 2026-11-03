package org.bindx.runtime.service

import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageModelSelectionTest {
    private fun model(id: String, modality: String = Modality.TEXT_TO_IMAGE, uri: String = "file:///m/$id") = LocalModelEntity(modelId = id, displayName = id, modality = modality, tier = "SMALL", contextWindow = 0, fileUriString = uri, sizeBytes = 1)

    private val models = listOf(
        model("stable_diffusion_v1_5", uri = "file:///m/sd15-qnn/unet.bin"),
        model("sdxs_512_dreamshaper"),
        model("dreamshaper8_lcm"),
        model("realvis51-inpaint", modality = Modality.IMAGE_EDIT),
        model("gemma", modality = Modality.TEXT_LLM),
    )

    @Test
    fun exactIdIsSelected() {
        val r = ImageModelSelection.select(models, "dreamshaper8_lcm")
        assertEquals("dreamshaper8_lcm", r.model?.modelId)
        assertNull(r.error)
    }

    @Test
    fun unknownIdFailsInsteadOfFallingBackToSd15() {
        val r = ImageModelSelection.select(models, "sdxs_512-qnn_context_binary-w8a16-qualcomm_snapdragon_8_elite")
        assertNull(r.model)
        assertTrue(r.error!!.contains("not installed"))
        assertTrue(r.error!!.contains("sdxs_512_dreamshaper"))
    }

    @Test
    fun nonImageIdIsRejected() {
        assertNull(ImageModelSelection.select(models, "gemma").model)
    }

    @Test
    fun noIdPrefersQnnModel() {
        assertEquals("stable_diffusion_v1_5", ImageModelSelection.select(models, null).model?.modelId)
    }

    @Test
    fun namedInpaintIsSelectedAndIsNotTheDefault() {
        assertEquals("realvis51-inpaint", ImageModelSelection.select(models, "realvis51-inpaint").model?.modelId)
        val onlyEdit = listOf(model("realvis51-inpaint", modality = Modality.IMAGE_EDIT))
        assertNull(ImageModelSelection.select(onlyEdit, null).model)
    }

    @Test
    fun noImageModelsReportsNotFound() {
        val r = ImageModelSelection.select(listOf(model("gemma", modality = Modality.TEXT_LLM)), "")
        assertNull(r.model)
        assertEquals("No text-to-image model found on device.", r.error)
    }
}
