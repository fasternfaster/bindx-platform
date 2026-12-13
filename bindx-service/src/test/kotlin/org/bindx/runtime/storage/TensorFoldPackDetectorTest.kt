package org.bindx.runtime.storage

import java.io.ByteArrayInputStream
import java.io.File
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TensorFoldPackDetectorTest {
    private val qwen4ConfigJson =
        """
        {
          "architectures": ["Qwen4MoeForConditionalGeneration"],
          "model_type": "qwen4_moe",
          "text_config": {
            "hidden_size": 2048,
            "max_position_embeddings": 262144
          }
        }
        """.trimIndent()

    @Test
    fun `sharded qwen4 nvfp4 folder emits single TEXT_LLM model and suppresses all shards`() {
        val dirKey = "/sdcard/Documents/LLM Models/Qwen4-35B-A3B-NVFP4"
        val files = mutableListOf<ScannedFile>()
        files.add(
            ScannedFile(
                name = "config.json",
                length = 25_000L,
                uriString = "file://$dirKey/config.json",
                parentDirName = "Qwen4-35B-A3B-NVFP4",
                dirKey = dirKey,
                openStream = { ByteArrayInputStream(qwen4ConfigJson.toByteArray()) },
            ),
        )
        files.add(
            ScannedFile(
                name = "hf_quant_config.json",
                length = 19_000L,
                uriString = "file://$dirKey/hf_quant_config.json",
                parentDirName = "Qwen4-35B-A3B-NVFP4",
                dirKey = dirKey,
                openStream = { ByteArrayInputStream("{}".toByteArray()) },
            ),
        )
        files.add(
            ScannedFile(
                name = "model.safetensors.index.json",
                length = 13_000_000L,
                uriString = "file://$dirKey/model.safetensors.index.json",
                parentDirName = "Qwen4-35B-A3B-NVFP4",
                dirKey = dirKey,
                openStream = { ByteArrayInputStream("{}".toByteArray()) },
            ),
        )
        for (i in 1..11) {
            val shardName = "model-%05d-of-00011.safetensors".format(i)
            files.add(
                ScannedFile(
                    name = shardName,
                    length = 4_000_000_000L,
                    uriString = "file://$dirKey/$shardName",
                    parentDirName = "Qwen4-35B-A3B-NVFP4",
                    dirKey = dirKey,
                    openStream = { ByteArrayInputStream(ByteArray(0)) },
                ),
            )
        }
        files.add(
            ScannedFile(
                name = "mtp_experts_nvfp4.safetensors",
                length = 432_000_000L,
                uriString = "file://$dirKey/mtp_experts_nvfp4.safetensors",
                parentDirName = "Qwen4-35B-A3B-NVFP4",
                dirKey = dirKey,
                openStream = { ByteArrayInputStream(ByteArray(0)) },
            ),
        )
        files.add(
            ScannedFile(
                name = "tokenizer.json",
                length = 13_000_000L,
                uriString = "file://$dirKey/tokenizer-compat/tokenizer.json",
                parentDirName = "tokenizer-compat",
                dirKey = "$dirKey/tokenizer-compat",
                openStream = { ByteArrayInputStream("{}".toByteArray()) },
            ),
        )

        val emitted = ScannedModelAssembler.assemble(files)
        assertEquals(1, emitted.size)
        val model = emitted.single()
        assertEquals("tf-qwen4-35b-a3b-nvfp4", model.modelId)
        assertEquals("Qwen4-35B-A3B-NVFP4", model.displayName)
        assertEquals(Modality.TEXT_LLM, model.modality)
        assertEquals(ModelTier.LARGE, model.tier)
        assertEquals("qwen4", model.family)
        assertEquals(262144, model.contextWindow)
        assertTrue(model.isAvailable)
        assertEquals(files.sumOf { it.length }, model.sizeBytes)
        assertTrue(TensorFoldPackPath.isTensorFoldModel(model))
    }

    @Test
    fun `TensorFoldPackPath decodes SAF document URI and file URI to directory`() {
        val safUri =
            "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models/" +
                "document/primary%3ADocuments%2FLLM%20Models%2FQwen4-35B-A3B-NVFP4%2Fconfig.json"
        val resolved = TensorFoldPackPath.directory(safUri)
        assertEquals(
            "/sdcard/Documents/LLM Models/Qwen4-35B-A3B-NVFP4",
            resolved?.replace('\\', '/'),
        )
        assertEquals(
            "/sdcard/Documents/LLM Models/Qwen4-35B-A3B-NVFP4",
            TensorFoldPackPath.directory("file:///sdcard/Documents/LLM Models/Qwen4-35B-A3B-NVFP4/config.json")?.replace('\\', '/'),
        )
    }

    @Test
    fun `SafTensorFoldBridge detects directly readable directory`() {
        val tempDir = createTempDir("tf-bridge-test")
        try {
            assertFalse(SafTensorFoldBridge.isDirectlyReadable(tempDir.absolutePath))
            File(tempDir, "config.json").writeText("{}")
            assertFalse(SafTensorFoldBridge.isDirectlyReadable(tempDir.absolutePath))
            File(tempDir, "tokenizer.json").writeText("{}")
            File(tempDir, "model-00001-of-00001.safetensors").writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(SafTensorFoldBridge.isDirectlyReadable(tempDir.absolutePath))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
