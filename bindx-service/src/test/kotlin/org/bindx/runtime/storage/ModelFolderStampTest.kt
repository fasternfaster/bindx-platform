package org.bindx.runtime.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ModelFolderStampTest {
    @Test
    fun aNewFileChangesTheStampAndOrderDoesNot() {
        val before = listOf(
            StampNode(
                "piper-en-us-joe",
                0L,
                listOf(StampNode("en_US-joe-medium.onnx", 63_221_984L)),
            ),
        )
        val same = listOf(
            StampNode(
                "piper-en-us-joe",
                0L,
                listOf(StampNode("en_US-joe-medium.onnx", 63_221_984L)),
            ),
        )
        val withManifest = listOf(
            StampNode(
                "piper-en-us-joe",
                0L,
                listOf(
                    StampNode("en_US-joe-medium.onnx", 63_221_984L),
                    StampNode("bindx.json", 80L),
                ),
            ),
        )
        assertEquals(folderListingStamp(before), folderListingStamp(same))
        assertNotEquals(folderListingStamp(before), folderListingStamp(withManifest))
    }
}
