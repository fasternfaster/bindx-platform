package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImagePanelDetailsTest {
    @Test
    fun typedSettingsJsonRoundTripsToDetailLines() {
        // Settings come from GeneratedImage.appliedParams, not a stream marker.
        val json = ImagePanelDetails.settingsJson(
            steps = 20,
            cfgScale = 7.5f,
            seed = 42L,
            negativePrompt = "blurry, \"bad\" hands\\",
            inspectAllSteps = true,
            width = 512,
            height = 512,
        )
        val lines = ImagePanelDetails.linesFromJson(json)
        assertEquals(
            listOf(
                "Steps: 20",
                "CFG scale: 7.5",
                "Seed: 42",
                "Negative prompt: blurry, \"bad\" hands\\",
                "Inspect all steps: true",
                "Size: 512 × 512",
            ),
            lines,
        )
        val noNeg = ImagePanelDetails.linesFromJson(
            ImagePanelDetails.settingsJson(4, 1f, 1L, null, false, 512, 512),
        )
        assertTrue(noNeg.contains("Negative prompt: (none)"))
        assertTrue(noNeg.contains("CFG scale: 1"))

        val randSeed = ImagePanelDetails.linesFromJson(
            ImagePanelDetails.settingsJson(20, 4.0f, 7284363191902356596L, null, false, 512, 512, seedRandom = true),
        )
        assertTrue(randSeed.contains("Seed: 7284363191902356596 (rand)"))
    }

    @Test
    fun uploadLinesShowCameraAndFolder() {
        val lines = ImagePanelDetails.linesForUpload("camera", "Camera", "Photo_1.jpg")
        assertEquals(listOf("Source: Camera", "Folder: Camera", "File: Photo_1.jpg"), lines)
        val gallery = ImagePanelDetails.linesForUpload("gallery", "DCIM/Camera", "IMG_2.jpg")
        assertTrue(gallery[0] == "Source: Gallery")
        assertTrue(gallery[1] == "Folder: DCIM/Camera")
    }
}
