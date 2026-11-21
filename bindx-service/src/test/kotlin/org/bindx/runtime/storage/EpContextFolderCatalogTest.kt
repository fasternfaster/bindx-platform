package org.bindx.runtime.storage

import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpContextFolderCatalogTest {
    private val root = "/models/realvis51-inpaint-npu-8elite"

    private fun f(dir: String, name: String, len: Long = 10L, text: String? = null) = ScannedFile(
        name = name,
        length = len,
        uriString = "file://$dir/$name",
        parentDirName = dir.substringAfterLast('/'),
        dirKey = dir,
        openStream = { text?.byteInputStream() },
    )

    private fun manifestText() =
        """
        {
          "manifest_version": 1,
          "id": "realvis51-inpaint-npu-8elite",
          "display_name": "RealVis 5.1 Inpaint",
          "modality": "IMAGE_EDIT",
          "engine": "EPCONTEXT_INPAINT",
          "entry_points": {
            "text_encoder": "text_encoder_npu/model.onnx",
            "vae_encoder": "vae_encoder_npu/model.onnx",
            "unet": "unet/model.onnx",
            "vae_decoder": "vae_decoder_npu/model.onnx"
          }
        }
        """.trimIndent()

    private fun folder(
        includeManifest: Boolean = true,
        graphs: List<String> = listOf("text_encoder_npu", "vae_encoder_npu", "unet", "vae_decoder_npu"),
    ): List<ScannedFile> {
        val m = manifestText()
        val header = if (includeManifest) {
            listOf(f(root, "bindx.json", m.length.toLong(), m), f(root, "README.md", 100))
        } else {
            listOf(f(root, "kind.txt", 8, "inpaint\n"), f(root, "README.md", 100))
        }
        return header +
            graphs.flatMap { listOf(f("$root/$it", "model.onnx", 1_000), f("$root/$it", "model.bin", 100_000)) } +
            f("$root/tokenizer", "vocab.json", 50)
    }

    @Test
    fun inpaintFolderIsOneImageModel() {
        val mLen = manifestText().length.toLong()
        val models = ScannedModelAssembler.assemble(folder(includeManifest = true))
        assertEquals(1, models.size)
        val m = models.single()
        assertEquals("realvis51-inpaint-npu-8elite", m.modelId)
        assertEquals(Modality.IMAGE_EDIT, m.modality)
        assertTrue(m.isAvailable)
        assertEquals("file://$root", m.fileUriString)
        assertEquals(mLen + 100 + 4 * 101_000 + 50, m.sizeBytes)
    }

    @Test
    fun missingGraphIsUnavailable() {
        val m = ScannedModelAssembler.assemble(
            folder(includeManifest = true, graphs = listOf("text_encoder_npu", "unet", "vae_decoder_npu")),
        ).single()
        assertFalse(m.isAvailable)
        assertEquals(Modality.UNCLASSIFIED, m.modality)
        assertTrue(m.displayName.contains("vae_encoder_npu/model.onnx"))
    }

    @Test
    fun legacyKindTxtFolderWithoutBindxJsonIsNotGrouped() {
        val files = folder(includeManifest = false)
        assertTrue(ManifestPackGrouper.group(files).isEmpty())
        val models = ScannedModelAssembler.assemble(files)
        assertTrue(models.none { it.modality == Modality.IMAGE_EDIT })
    }
}
