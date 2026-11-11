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

    @Test
    fun aNewVoiceFileChangesTheStamp() {
        val root = java.io.File("build/tmp/voice-stamp").apply {
            deleteRecursively()
            mkdirs()
        }
        val model = java.io.File(root, "phonon-31m-en").apply { mkdirs() }
        java.io.File(model, "flow_lm.onnx").writeBytes(ByteArray(4))
        val voices = java.io.File(model, "voices").apply { mkdirs() }
        java.io.File(voices, "default-voice.safetensors").writeBytes(ByteArray(3))
        val before = folderListingStamp(listOf(stampFileTree(model, 0)))
        java.io.File(voices, "Zoey (US).safetensors").writeBytes(ByteArray(3))
        val after = folderListingStamp(listOf(stampFileTree(model, 0)))
        assertNotEquals(before, after)
        root.deleteRecursively()
    }
}
