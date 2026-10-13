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

    private fun folder(kind: String = "inpaint\n", graphs: List<String> = listOf("text_encoder_npu", "vae_encoder_npu", "unet", "vae_decoder_npu")) =
        listOf(f(root, "kind.txt", 8, kind), f(root, "README.md", 100)) +
            graphs.flatMap { listOf(f("$root/$it", "model.onnx", 1_000), f("$root/$it", "model.bin", 100_000)) } +
            f("$root/tokenizer", "vocab.json", 50)

    @Test
    fun inpaintFolderIsOneImageModel() {
        val models = ScannedModelAssembler.assemble(folder())
        assertEquals(1, models.size)
        val m = models.single()
        assertEquals("realvis51-inpaint-npu-8elite", m.modelId)
        assertEquals(Modality.TEXT_TO_IMAGE, m.modality)
        assertTrue(m.isAvailable)
        assertEquals("file://$root", m.fileUriString)
        assertEquals(8L + 100 + 4 * 101_000 + 50, m.sizeBytes)
    }

    @Test
    fun missingGraphIsUnavailable() {
        val m = ScannedModelAssembler.assemble(folder(graphs = listOf("text_encoder_npu", "unet", "vae_decoder_npu"))).single()
        assertFalse(m.isAvailable)
        assertEquals(Modality.UNCLASSIFIED, m.modality)
        assertTrue(m.displayName.contains("vae_encoder_npu/model.onnx"))
    }

    @Test
    fun unknownKindIsNotGrouped() {
        assertTrue(EpContextFolderGrouper.group(folder(kind = "something")).isEmpty())
    }
}
