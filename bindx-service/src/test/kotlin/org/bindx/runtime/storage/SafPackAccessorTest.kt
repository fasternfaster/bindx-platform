package org.bindx.runtime.storage

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafPackAccessorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `filesystem pack resolves manifest, streams, and directory listings`() {
        val packDir = tempFolder.newFolder("phonon-pack")
        File(packDir, "bindx-manifest.json").writeText("{\"engine\":\"PHONON\"}")
        val voicesDir = File(packDir, "voices").apply { mkdirs() }
        File(voicesDir, "alba.safetensors").writeText("weights")

        val accessor = SafPackAccessor.forDirectory(null, packDir)

        assertTrue(accessor.exists("bindx-manifest.json"))
        assertEquals("{\"engine\":\"PHONON\"}", accessor.readText("bindx-manifest.json"))
        assertNotNull(accessor.openInputStream("voices/alba.safetensors")?.use { it.readBytes() })

        val voices = accessor.listFiles("voices")
        assertEquals(1, voices.size)
        assertEquals("alba.safetensors", voices[0].name)
        assertEquals("voices/alba.safetensors", voices[0].relPath)
    }

    @Test
    fun `rejects parent traversal paths`() {
        val packDir = tempFolder.newFolder("phonon-pack-safe")
        val accessor = SafPackAccessor.forDirectory(null, packDir)

        assertNull(SafPackAccessor.normalizeRelPath("../secret.txt"))
        assertNull(accessor.resolveReadableFile("../secret.txt"))
        assertFalse(accessor.exists("../secret.txt"))
        assertTrue(accessor.listFiles("..").isEmpty())
    }

    @Test
    fun `voiceNamesFromAccessor respects manifest voices_dir and ignores dotfiles`() {
        val packDir = tempFolder.newFolder("phonon-custom-voices")
        File(packDir, "bindx.json").writeText("""{"manifest_version":1,"voices_dir":"custom_voices"}""")
        val voicesDir = File(packDir, "custom_voices").apply { mkdirs() }
        File(voicesDir, "alba.safetensors").writeText("weights")
        File(voicesDir, "marius.bin").writeText("weights")
        File(voicesDir, ".hidden.safetensors").writeText("ignore")
        File(voicesDir, "readme.txt").writeText("ignore")

        val accessor = SafPackAccessor.forDirectory(null, packDir)
        val voices = ManifestPackGrouper.voiceNamesFromAccessor(accessor)

        assertTrue(voices.any { it.contains("Alba", ignoreCase = true) })
        assertTrue(voices.any { it.contains("Marius", ignoreCase = true) })
        assertEquals(2, voices.size)
    }

    @Test
    fun `isQnnDiffusionPack detects valid QNN diffusion manifest and rejects non-QNN`() {
        val qnnDir = tempFolder.newFolder("qnn-sd")
        File(qnnDir, "bindx.json").writeText(
            """
            {
              "manifest_version": 1,
              "engine": "QNN",
              "modality": "TEXT_TO_IMAGE",
              "entry_points": {
                "text_encoder": "text_encoder.bin",
                "unet": "unet.bin",
                "vae": "vae_decoder.bin"
              }
            }
            """.trimIndent(),
        )
        val qnnAccessor = SafPackAccessor.forDirectory(null, qnnDir)
        assertTrue(ManifestPackGrouper.isQnnDiffusionPack(qnnAccessor))

        val nonQnnDir = tempFolder.newFolder("phonon-non-qnn")
        File(nonQnnDir, "bindx.json").writeText(
            """
            {
              "manifest_version": 1,
              "engine": "PHONON_ONNX",
              "modality": "TTS",
              "entry_points": {
                "flow_lm": "flow_lm.onnx",
                "mimi_decoder": "mimi_decoder.onnx"
              }
            }
            """.trimIndent(),
        )
        val nonQnnAccessor = SafPackAccessor.forDirectory(null, nonQnnDir)
        assertFalse(ManifestPackGrouper.isQnnDiffusionPack(nonQnnAccessor))
    }

    @Test
    fun `isSherpaPack and isInpaintPack detect valid manifests via SafPackAccessor`() {
        val sherpaDir = tempFolder.newFolder("sherpa-pack")
        File(sherpaDir, "bindx.json").writeText(
            """
            {
              "manifest_version": 1,
              "engine": "SHERPA_ONNX",
              "modality": "STT",
              "entry_points": {
                "encoder": "encoder.onnx",
                "decoder": "decoder.onnx",
                "joiner": "joiner.onnx",
                "tokens": "tokens.txt"
              }
            }
            """.trimIndent(),
        )
        val sherpaAccessor = SafPackAccessor.forDirectory(null, sherpaDir)
        assertTrue(ManifestPackGrouper.isSherpaPack(sherpaAccessor))
        assertFalse(ManifestPackGrouper.isInpaintPack(sherpaAccessor))

        val inpaintDir = tempFolder.newFolder("inpaint-pack")
        File(inpaintDir, "bindx.json").writeText(
            """
            {
              "manifest_version": 1,
              "engine": "EPCONTEXT_INPAINT",
              "modality": "IMAGE_EDIT",
              "entry_points": {
                "text_encoder": "te/model.onnx",
                "vae_encoder": "ve/model.onnx",
                "unet": "unet/model.onnx",
                "vae_decoder": "vd/model.onnx"
              }
            }
            """.trimIndent(),
        )
        val inpaintAccessor = SafPackAccessor.forDirectory(null, inpaintDir)
        assertTrue(ManifestPackGrouper.isInpaintPack(inpaintAccessor))
        assertFalse(ManifestPackGrouper.isSherpaPack(inpaintAccessor))
    }
}
