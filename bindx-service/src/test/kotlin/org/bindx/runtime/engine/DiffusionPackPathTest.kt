package org.bindx.runtime.engine

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffusionPackPathTest {
    @Test
    fun contentUriToAContextBinaryUsesThePackFolder() {
        val uri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models" +
            "/document/primary%3ADocuments%2FLLM%20Models%2F" +
            "sdxs_512-qnn_context_binary-w8a16-qualcomm_snapdragon_8_elite%2Ftext_encoder.bin"
        assertEquals(
            File(
                "/sdcard",
                "Documents/LLM Models/sdxs_512-qnn_context_binary-w8a16-qualcomm_snapdragon_8_elite",
            ).path,
            DiffusionPackPath.directory(uri),
        )
    }

    @Test
    fun fileUriToMetadataJsonUsesThePackFolder() {
        val uri = "file:///sdcard/Documents/LLM%20Models/sd15-qnn/metadata.json"
        assertEquals(
            File("/sdcard", "Documents/LLM Models/sd15-qnn").path,
            DiffusionPackPath.directory(uri),
        )
    }

    @Test
    fun aDirectoryUriStaysTheDirectory() {
        val uri = "file:///sdcard/Documents/LLM%20Models/dreamshaper8-lcm-npu-8elite"
        assertEquals(
            File("/sdcard", "Documents/LLM Models/dreamshaper8-lcm-npu-8elite").path,
            DiffusionPackPath.directory(uri),
        )
    }

    @Test
    fun emptyUriIsNull() {
        assertNull(DiffusionPackPath.directory(""))
    }

    @Test
    fun aChoppedDocumentUriFindsThePackByModelId() {
        val root = Files.createTempDirectory("diffusion-packs").toFile()
        try {
            val folder = File(root, "dreamshaper8-lcm-npu-8elite")
            assertTrue(folder.mkdir())
            File(folder, "metadata.json").writeText(
                """
                {"model_id":"dreamshaper8_lcm","model_name":"DreamShaper-8-LCM","model_files":{"text_encoder_qairt_context.bin":{},"unet_qairt_context.bin":{},"vae_qairt_context.bin":{}}}
                """.trim(),
            )
            val chopped = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models/document"
            assertEquals(
                folder.path,
                DiffusionPackPath.resolve(chopped, "dreamshaper8_lcm", "DreamShaper-8-LCM", root),
            )
            assertTrue(DiffusionPackPath.isDiffusionPack(folder))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun inpaintKindIsNotADiffusionPack() {
        val root = Files.createTempDirectory("inpaint-pack").toFile()
        try {
            File(root, "kind.txt").writeText("inpaint\n")
            assertTrue(DiffusionPackPath.isInpaintPack(root))
            assertEquals(false, DiffusionPackPath.isDiffusionPack(root))
        } finally {
            root.deleteRecursively()
        }
    }
}
