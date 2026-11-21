package org.bindx.runtime.storage

import android.content.Context
import io.mockk.mockk
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SidecarGeneratorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun generatesFileSidecarWithModalityAndContext() {
        val root = tempFolder.newFolder("models")
        val modelFile = File(root, "test-model.onnx").apply { writeBytes(ByteArray(1024)) }
        val context = mockk<Context>(relaxed = true)

        val res = SidecarGenerator.generateSidecar(
            context = context,
            fileUriString = modelFile.absolutePath,
            modality = "VISION",
            contextWindow = 4096,
            tier = "MEDIUM",
        )

        assertTrue(res.success)
        val expectedSidecar = File(root, "test-model.json")
        assertTrue(expectedSidecar.exists())

        val json = JSONObject(expectedSidecar.readText(Charsets.UTF_8))
        assertEquals("VISION", json.getString("modality"))
        assertEquals(4096, json.getInt("context_window"))
        assertEquals(4096, json.getInt("context_length"))
        assertEquals("MEDIUM", json.getString("tier"))
    }

    @Test
    fun generatesManifestInDirectoryWhenModelIsFolder() {
        val modelDir = tempFolder.newFolder("phonons-pack")
        val context = mockk<Context>(relaxed = true)

        val res = SidecarGenerator.generateSidecar(
            context = context,
            fileUriString = modelDir.absolutePath,
            modality = "TTS",
            contextWindow = 512,
            tier = "NANO",
        )

        assertTrue(res.success)
        val manifest = File(modelDir, ManifestPackGrouper.MANIFEST_FILE)
        assertTrue(manifest.exists())

        val json = JSONObject(manifest.readText(Charsets.UTF_8))
        assertEquals(1, json.getInt("manifest_version"))
        assertEquals("TTS", json.getString("modality"))
        assertEquals(512, json.getInt("context_window"))
        assertEquals("NANO", json.getString("tier"))
    }
}
