package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImagePanelDetailsTest {
    @Test
    fun extractsSettingsMarkerLines() {
        val md =
            """
            <!--bindx:image-settings {"kind":"image","steps":20,"cfgScale":7.5,"seed":42,"negativePrompt":null,"inspectAllSteps":false,"width":512,"height":512} -->
![cat](data:image/png;base64,aaa)
            """.trimIndent()
        val lines = ImagePanelDetails.toDisplayLines(md)
        assertTrue(lines.any { it == "Steps: 20" })
        assertTrue(lines.any { it.startsWith("CFG scale:") })
        assertTrue(lines.any { it == "Seed: 42" })
        assertTrue(lines.any { it == "Size: 512 × 512" })
        assertTrue(ImagePanelDetails.stripMarkers(md).contains("![cat]"))
        assertTrue(!ImagePanelDetails.stripMarkers(md).contains("bindx:image-settings"))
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
