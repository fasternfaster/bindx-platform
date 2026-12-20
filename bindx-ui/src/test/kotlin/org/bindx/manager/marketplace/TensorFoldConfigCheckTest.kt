package org.bindx.manager.marketplace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TensorFoldConfigCheckTest {
    private val gib = 1024L * 1024L * 1024L

    @Test
    fun `classify accepts all five android-0_6 model families`() {
        val qwen4 = TensorFoldConfigCheck.classify(
            """{"model_type":"qwen4_moe","architectures":["Qwen4MoeForConditionalGeneration"]}""",
            diskBytes = 47L * gib,
        )
        assertEquals(WeightKind.TEXT_MODEL, qwen4.kind)
        assertEquals(6L * gib, qwen4.ramEstimateBytes)

        val minicpm5 = TensorFoldConfigCheck.classify(
            """{"architectures":["MiniCPM5MoEForCausalLM"]}""",
            diskBytes = 11L * gib,
        )
        assertEquals(WeightKind.TEXT_MODEL, minicpm5.kind)
        assertEquals(4L * gib, minicpm5.ramEstimateBytes)

        val inkling2 = TensorFoldConfigCheck.classify(
            """{"model_type":"inkling2_loop","architectures":["Inkling2LoopForConditionalGeneration"]}""",
            diskBytes = 10L * gib,
        )
        assertEquals(WeightKind.TEXT_MODEL, inkling2.kind)
        assertEquals(4L * gib, inkling2.ramEstimateBytes)

        val lfm3 = TensorFoldConfigCheck.classify(
            """{"architectures":["Lfm3ForCausalLM"],"hidden_size":2048,"num_attention_heads":16,"intermediate_size":8192,"conv_L_cache":3}""",
            diskBytes = 4L * gib,
        )
        assertEquals(WeightKind.TEXT_MODEL, lfm3.kind)
        assertTrue(lfm3.ramEstimateBytes in (2L * gib)..(3L * gib))

        val llama = TensorFoldConfigCheck.classify(
            """{"architectures":["LlamaForCausalLM"],"hidden_size":2048,"num_attention_heads":16,"intermediate_size":8192,"hidden_act":"silu"}""",
            diskBytes = 4L * gib,
        )
        assertEquals(WeightKind.TEXT_MODEL, llama.kind)
    }

    @Test
    fun `classify rejects incompatible Llama shapes and unsupported architectures`() {
        val ropeScaled = TensorFoldConfigCheck.classify(
            """{"architectures":["LlamaForCausalLM"],"hidden_size":2048,"num_attention_heads":16,"intermediate_size":8192,"rope_scaling":{"type":"llama3"}}""",
            diskBytes = 4L * gib,
        )
        assertEquals(WeightKind.OTHER, ropeScaled.kind)
        assertTrue(ropeScaled.unsupportedArchitecture)

        val badHeadDim = TensorFoldConfigCheck.classify(
            """{"architectures":["LlamaForCausalLM"],"hidden_size":2048,"num_attention_heads":32,"intermediate_size":8192}""",
            diskBytes = 4L * gib,
        )
        assertEquals(WeightKind.OTHER, badHeadDim.kind)

        val qwen2 = TensorFoldConfigCheck.classify(
            """{"architectures":["Qwen2ForCausalLM"],"model_type":"qwen2"}""",
            diskBytes = 4L * gib,
        )
        assertEquals(WeightKind.OTHER, qwen2.kind)
        assertTrue(qwen2.unsupportedArchitecture)
    }

    @Test
    fun `HubSearch exposes TensorFold format chip and safetensors queries`() {
        assertTrue(LiveFormat.TENSORFOLD in HubSearch.formatsFor(LiveModality.TEXT))
        val urls = HubSearch.pageUrls(LiveQuery(modality = LiveModality.TEXT, format = LiveFormat.TENSORFOLD))
        assertEquals(4, urls.size)
        assertTrue(urls.all { "filter=safetensors" in it })
    }

    @Test
    fun `retainClassified keeps flash-streamed TensorFold MoE on 12 GB phone and filters unsupported safetensors`() {
        val qwenItem = HubListItem(
            id = "org/Qwen4-35B-A3B-NVFP4",
            downloads = 100,
            likes = 10,
            pipelineTag = "text-generation",
            files = listOf("config.json", "tokenizer.json", "model-00001-of-00002.safetensors", "model-00002-of-00002.safetensors"),
        )
        val qwenCatalog = HubSearch.toCatalog(qwenItem, "SM8750", verified = false)
        assertEquals("TensorFold", qwenCatalog.variants.single().format)

        val sizes = mapOf(
            "config.json" to 10_000L,
            "tokenizer.json" to 5_000_000L,
            "model-00001-of-00002.safetensors" to 24L * gib,
            "model-00002-of-00002.safetensors" to 23L * gib,
        )
        val kept = HubSearch.retainClassified(
            model = qwenCatalog,
            sizes = sizes,
            deviceSoc = "SM8750",
            ramBytes = 12L * gib,
            includeExcluded = false,
        ) {
            TensorFoldConfigCheck.classify(
                """{"model_type":"qwen4_moe","architectures":["Qwen4MoeForConditionalGeneration"]}""",
                diskBytes = 47L * gib,
            )
        }
        assertNotNull(kept)

        val unsupportedItem = HubListItem(
            id = "org/Qwen2-7B",
            downloads = 100,
            likes = 10,
            pipelineTag = "text-generation",
            files = listOf("config.json", "tokenizer.json", "model.safetensors"),
        )
        val unsupportedCatalog = HubSearch.toCatalog(unsupportedItem, "SM8750", verified = false)
        val unsupportedSizes = mapOf(
            "config.json" to 1_000L,
            "tokenizer.json" to 1_000_000L,
            "model.safetensors" to 14L * gib,
        )
        val dropped = HubSearch.retainClassified(
            model = unsupportedCatalog,
            sizes = unsupportedSizes,
            deviceSoc = "SM8750",
            ramBytes = 12L * gib,
            includeExcluded = false,
        ) {
            TensorFoldConfigCheck.classify("""{"architectures":["Qwen2ForCausalLM"]}""", diskBytes = 14L * gib)
        }
        assertNull(dropped)

        val marked = HubSearch.retainClassified(
            model = unsupportedCatalog,
            sizes = unsupportedSizes,
            deviceSoc = "SM8750",
            ramBytes = 12L * gib,
            includeExcluded = true,
        ) {
            TensorFoldConfigCheck.classify("""{"architectures":["Qwen2ForCausalLM"]}""", diskBytes = 14L * gib)
        }
        assertNotNull(marked)
        assertEquals(HubSearch.ARCHITECTURE_LABEL, marked?.incompatibleLabel)
    }
}
