package org.bindx.runtime.engine

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun fileUriToBindxJsonUsesThePackFolder() {
        val uri = "file:///sdcard/Documents/LLM%20Models/sd15-qnn/bindx.json"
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
            File(folder, "bindx.json").writeText(
                """
                {"manifest_version":1,"id":"dreamshaper8_lcm","display_name":"DreamShaper-8-LCM","modality":"TEXT_TO_IMAGE","engine":"QNN","entry_points":{"text_encoder":"text_encoder_qairt_context.bin","unet":"unet_qairt_context.bin","vae":"vae_qairt_context.bin"}}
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
    fun inpaintManifestIsNotADiffusionPack() {
        val root = Files.createTempDirectory("inpaint-pack").toFile()
        try {
            File(root, "bindx.json").writeText(
                """
                {"manifest_version":1,"id":"inpaint","modality":"IMAGE_EDIT","engine":"EPCONTEXT_INPAINT","entry_points":{"text_encoder":"text_encoder_npu/model.onnx","vae_encoder":"vae_encoder_npu/model.onnx","unet":"unet/model.onnx","vae_decoder":"vae_decoder_npu/model.onnx"}}
                """.trim(),
            )
            assertTrue(DiffusionPackPath.isInpaintPack(root))
            assertFalse(DiffusionPackPath.isDiffusionPack(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun legacyMetadataJsonAndKindTxtAreNotAcceptedWithoutBindxJson() {
        val root = Files.createTempDirectory("legacy-packs").toFile()
        try {
            val qnn = File(root, "legacy-qnn").apply { mkdirs() }
            File(qnn, "metadata.json").writeText(
                """{"model_id":"sd","model_files":{"text_encoder.bin":{},"unet.bin":{},"vae.bin":{}}}""",
            )
            assertFalse(DiffusionPackPath.isDiffusionPack(qnn))

            val inpaint = File(root, "legacy-inpaint").apply { mkdirs() }
            File(inpaint, "kind.txt").writeText("inpaint\n")
            assertFalse(DiffusionPackPath.isInpaintPack(inpaint))
        } finally {
            root.deleteRecursively()
        }
    }
}
