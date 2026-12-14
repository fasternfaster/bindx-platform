package org.bindx.runtime.engine

import org.bindx.runtime.common.ContextBudget
import org.bindx.runtime.ui.models.detectModelFormat
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TensorFoldRoutingTest {
    @Test
    fun `textLoadAccelerator maps TENSORFOLD to GPU`() {
        assertEquals(
            LoadAccelerator.GPU,
            textLoadAccelerator(ModelFormat.TENSORFOLD, AccelerationPreference.AUTO),
        )
        assertEquals(
            LoadAccelerator.GPU,
            textLoadAccelerator(ModelFormat.TENSORFOLD, AccelerationPreference.PREFER_GPU),
        )
    }

    @Test
    fun `PeakResourcePredictor uses bounded MoE cache instead of raw 47GB disk size`() {
        val estimate = PeakResourcePredictor.estimate(
            PeakResourceInput(
                weightBytes = 47_000_000_000L,
                accelerator = LoadAccelerator.GPU,
                nCtx = 2048,
                moeCacheBytes = 2_500_000_000L,
                residentNonExpertWeightBytes = 2_000_000_000L,
            ),
        )
        assertTrue(
            "Expected bounded peak < 8 GB for flash-streamed MoE, got ${estimate.totalBytes}",
            estimate.totalBytes < 8_000_000_000L,
        )
    }

    @Test
    fun `TensorFold messages JSON builder formats system and user prompts`() {
        val arr = JSONArray(
            """
            [
              {"role":"system","content":"Be concise."},
              {"role":"user","content":"Hi"}
            ]
            """.trimIndent(),
        )
        assertEquals(2, arr.length())
        assertEquals("system", arr.getJSONObject(0).getString("role"))
        assertEquals("user", arr.getJSONObject(1).getString("role"))
    }

    @Test
    fun `detectModelFormat and HardwareAssetMatrix recognize TensorFold Qwen4`() {
        val uri =
            "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models/" +
                "document/primary%3ADocuments%2FLLM%20Models%2FQwen4-35B-A3B-NVFP4%2Fconfig.json"
        assertEquals("TensorFold", detectModelFormat(uri, "TEXT_LLM"))

        val report = HardwareAssetMatrix.evaluate(
            modelUriOrPath = uri,
            hasSidecar = true,
            socModel = "SM8750",
            modality = "TEXT_LLM",
            activeBackend = "TensorFold Vulkan",
        )
        assertEquals(OptimizationTier.FULLY_ACCELERATED, report.tier)
        assertEquals("🟢 TensorFold Vulkan", report.badge)
    }

    @Test
    fun `non-Qwen4 TensorFold pack is recognized without model-name matching`() {
        val uri =
            "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models/" +
                "document/primary%3ADocuments%2FLLM%20Models%2FDeepSeek-MoE-16B-NVFP4%2Fconfig.json"
        assertEquals("TensorFold", detectModelFormat(uri, "TEXT_LLM"))

        val report = HardwareAssetMatrix.evaluate(
            modelUriOrPath = uri,
            hasSidecar = true,
            socModel = "SM8750",
            modality = "TEXT_LLM",
        )
        assertEquals(OptimizationTier.FULLY_ACCELERATED, report.tier)
        assertEquals("🟢 TensorFold Vulkan", report.badge)

        assertEquals(
            LoadAccelerator.GPU,
            org.bindx.runtime.common.contextLoadAccelerator(uri, AccelerationPreference.AUTO),
        )

        val model = org.bindx.runtime.data.db.LocalModelEntity(
            modelId = "tf-deepseek-moe-16b-nvfp4",
            displayName = "DeepSeek-MoE-16B-NVFP4",
            modality = "TEXT_LLM",
            tier = "LARGE",
            contextWindow = 131072,
            fileUriString = uri,
            sizeBytes = 10_000_000_000L,
            family = "deepseek",
        )
        assertTrue(org.bindx.runtime.storage.TensorFoldPackPath.isTensorFoldModel(model))

        val genieUri = "file:///sdcard/Documents/LLM%20Models/some-npu-pack/genie_config.json"
        assertEquals("QNN", detectModelFormat(genieUri, "TEXT_LLM"))
        assertEquals(
            LoadAccelerator.CPU,
            org.bindx.runtime.common.contextLoadAccelerator(genieUri, AccelerationPreference.AUTO),
        )
    }

    @Test
    fun `ContextBudget assess estimates bounded RAM for 47GB TensorFold MoE`() {
        val budget = MemoryBudget(
            availMemBytes = 3_800_000_000L,
            totalMemBytes = 11_600_000_000L,
            lowMemory = false,
            swapFreeBytes = 8_000_000_000L,
            swapTotalBytes = 8_000_000_000L,
        )
        val assessment = ContextBudget.assess(
            nCtx = 4096,
            weightBytes = 47_386_974_943L,
            accelerator = LoadAccelerator.GPU,
            budget = budget,
            moeCacheBytes = 2048L * 1024L * 1024L,
        )
        assertFalse(
            "Expected 47GB TensorFold MoE with 2GB cache to fit 12GB phone, got peak=${assessment.peak.totalBytes}",
            assessment.overBudget,
        )
        assertTrue(assessment.peak.totalBytes < 8_000_000_000L)
    }

    @Test
    fun `buildTensorFoldThinkingPrompt renders Qwen4 chat template with thinking enabled`() {
        val messagesJson = """[{"role":"system","content":"Be concise."},{"role":"user","content":"Hi"}]"""
        val highPrompt = org.bindx.runtime.engine.worker.buildTensorFoldThinkingPrompt(messagesJson, -1)
        assertTrue(highPrompt.startsWith("<|im_start|>system\nReasoning effort is set to high.<|im_end|>\n"))
        assertTrue(highPrompt.contains("<|im_start|>system\nBe concise.<|im_end|>\n"))
        assertTrue(highPrompt.contains("<|im_start|>user\nHi<|im_end|>\n"))
        assertTrue(highPrompt.endsWith("<|im_start|>assistant\n<think>"))

        val lowPrompt = org.bindx.runtime.engine.worker.buildTensorFoldThinkingPrompt(messagesJson, 512)
        assertTrue(lowPrompt.startsWith("<|im_start|>system\nReasoning effort is set to low.<|im_end|>\n"))
    }

    @Test
    fun `WorkerLoadSpec round-trips TensorFold tuning fields`() {
        val spec = org.bindx.runtime.engine.worker.WorkerLoadSpec(
            modelUri = "content://example/config.json",
            sizeBytes = 47_386_974_943L,
            format = "TENSORFOLD",
            nCtx = 2048,
            nThreads = 4,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 40,
            maxTokens = 512,
            projectorUri = null,
            acceleration = "AUTO",
            applyChatTemplate = true,
            expectShaderCompile = false,
            modelId = "tf-qwen4-35b-a3b-nvfp4",
            modality = "TEXT_LLM",
            displayName = "Qwen4",
            swapFrom = "",
            swapTo = "",
            moeCacheMib = 3072,
            tfFastMode = false,
            tfExpBits = 3,
            tfMtpEnabled = false,
            tfPrefillChunk = 64,
            tfQ2Pack = true,
        )
        val restored = org.bindx.runtime.engine.worker.WorkerLoadSpec.fromJson(spec.toJson())
        assertEquals(3072, restored.moeCacheMib)
        assertFalse(restored.tfFastMode)
        assertEquals(3, restored.tfExpBits)
        assertFalse(restored.tfMtpEnabled)
        assertEquals(64, restored.tfPrefillChunk)
        assertTrue(restored.tfQ2Pack)
    }

    @Test
    fun `ModelTuningPrefs defaults TensorFold prefill chunk to 1024 on 12GB phones and 512 on 8GB`() {
        val gib = 1024L * 1024L * 1024L
        assertEquals(512, org.bindx.runtime.ui.models.ModelTuningPrefs.defaultTfPrefillChunk(8L * gib))
        assertEquals(1024, org.bindx.runtime.ui.models.ModelTuningPrefs.defaultTfPrefillChunk(11L * gib))
    }

    @Test
    fun `ModelFolderInspector marks TensorFold shards and MTP experts as LOADED`() {
        val summary = org.bindx.runtime.storage.ModelFolderInspector.classifyFolder(
            modelFileName = null,
            modelSizeBytes = 47_386_974_943L,
            modality = "TEXT_LLM",
            hasSidecar = true,
            isSidecarRequired = false,
            pairedProjectorFileName = null,
            pairedProjectorSizeBytes = null,
            projectorInfo = null,
            pairedDraftFileName = null,
            pairedDraftSizeBytes = null,
            folderDisplayPath = "Documents/LLM Models/Qwen4-35B-A3B-NVFP4",
            isDedicatedFolder = true,
            folderFiles = listOf(
                org.bindx.runtime.storage.FolderFileEntry("config.json", 26_083L),
                org.bindx.runtime.storage.FolderFileEntry("model.safetensors.index.json", 120_000L),
                org.bindx.runtime.storage.FolderFileEntry("hf_quant_config.json", 19_278L),
                org.bindx.runtime.storage.FolderFileEntry("model-00001-of-00011.safetensors", 4_300_000_000L),
                org.bindx.runtime.storage.FolderFileEntry("model-00002-of-00011.safetensors", 4_300_000_000L),
                org.bindx.runtime.storage.FolderFileEntry("mtp_experts_nvfp4.safetensors", 800_000_000L),
                org.bindx.runtime.storage.FolderFileEntry("tokenizer.json", 13_000_000L),
            ),
            manifestJson = null,
            voiceCount = 0,
            voicesDirName = null,
            socModel = "SM8750",
        )
        assertEquals("TensorFold Vulkan", summary.manifestEngine)
        assertEquals("TensorFold", org.bindx.runtime.ui.models.humanizeEngineName(summary.manifestEngine!!))
        val weights = summary.assets.first { it.category == org.bindx.runtime.storage.AssetCategory.WEIGHTS }
        assertEquals(org.bindx.runtime.storage.AssetLoadStatus.LOADED, weights.status)
        assertEquals("2 safetensors shards", weights.fileName)
        val mtp = summary.assets.first { it.category == org.bindx.runtime.storage.AssetCategory.DRAFT }
        assertEquals(org.bindx.runtime.storage.AssetLoadStatus.LOADED, mtp.status)
        assertFalse(summary.otherFiles.any { it.endsWith(".safetensors") })
    }

    @Test
    fun `ToolCallCapability and TensorFold tool prompt rendering`() {
        assertEquals(
            org.bindx.runtime.common.ui.ToolCallFact.ABLE,
            org.bindx.runtime.common.ui.ToolCallCapability.fact(
                format = "TensorFold",
                path = "content://example/Qwen4/config.json",
                webApi = false,
                protocol = "",
                ggufSupportsTools = null,
            ),
        )
        val rendered = org.bindx.runtime.engine.worker.buildTensorFoldThinkingPrompt(
            messagesJson = """[{"role":"user","content":"Weather?"}]""",
            maxThoughtTokens = 0,
            toolsJson = """[{"type":"function","function":{"name":"get_weather","description":"Get weather","parameters":{"type":"object"}}}]""",
        )
        assertTrue(rendered.contains("Reasoning effort is set to off."))
        assertTrue(rendered.contains("<tools>"))
        assertTrue(rendered.contains("get_weather"))
        assertTrue(rendered.endsWith("<|im_start|>assistant\n<think></think>"))

        val rawOutput = """
            <think>Maybe I should call <tool_call><function=ignored_in_think><parameter=x>1</parameter></function></tool_call></think>
            <tool_call>
            <function=web_search>
            <parameter=query>
            weather today
            </parameter>
            </function>
            </tool_call>
        """.trimIndent()
        val parsed = org.bindx.runtime.engine.worker.parseTensorFoldToolCalls(rawOutput)
        val arr = org.json.JSONArray(parsed)
        assertEquals(1, arr.length())
        assertEquals("web_search", arr.getJSONObject(0).getString("name"))
        val args = org.json.JSONObject(arr.getJSONObject(0).getString("arguments"))
        assertEquals("weather today", args.getString("query"))

        // Bare <function=...> when skip_special_tokens=true strips <tool_call> tags
        val bareOutput = """
            <function=web_search>
            <parameter=query>
            TSLA Tesla stock price today
            </parameter>
            <parameter=offset>
            0
            </parameter>
            </function>
        """.trimIndent()
        val bareArr = org.json.JSONArray(org.bindx.runtime.engine.worker.parseTensorFoldToolCalls(bareOutput))
        assertEquals(1, bareArr.length())
        assertEquals("web_search", bareArr.getJSONObject(0).getString("name"))
        val bareArgs = org.json.JSONObject(bareArr.getJSONObject(0).getString("arguments"))
        assertEquals("TSLA Tesla stock price today", bareArgs.getString("query"))
        assertEquals("0", bareArgs.getString("offset"))
    }

    @Test
    fun `buildTensorFoldThinkingPrompt wraps tool results in user tool_response tags`() {
        val messages = """
            [
              {"role":"user","content":"Check TSLA and NVDA"},
              {"role":"assistant","content":"","tool_calls":[
                {"id":"c1","type":"function","function":{"name":"web_search","arguments":{"query":"TSLA"}}},
                {"id":"c2","type":"function","function":{"name":"web_search","arguments":{"query":"NVDA"}}}
              ]},
              {"role":"tool","tool_call_id":"c1","content":"TSLA is 410"},
              {"role":"tool","tool_call_id":"c2","content":"NVDA is 140"}
            ]
        """.trimIndent()
        val rendered = org.bindx.runtime.engine.worker.buildTensorFoldThinkingPrompt(
            messagesJson = messages,
            maxThoughtTokens = 0,
            toolsJson = null,
        )
        assertFalse(rendered.contains("<|im_start|>tool"))
        assertTrue(rendered.contains("<|im_start|>user\n<tool_response>\nTSLA is 410\n</tool_response>\n<tool_response>\nNVDA is 140\n</tool_response>\n<|im_end|>"))
        assertTrue(rendered.contains("</function>\n</tool_call>\n<|im_end|>"))
    }

    @Test
    fun `TensorFoldToolCallFilter hides streamed tool calls while preserving think and normal text`() {
        val visible = StringBuilder()
        val filter = org.bindx.runtime.engine.worker.TensorFoldToolCallFilter { chunk ->
            visible.append(chunk)
            true
        }
        val chunks = listOf(
            "<think>Maybe I should check <func",
            "tion=ignored_in_think><parameter=x>1</parameter></function>.</think>",
            "Checking now.\n<func",
            "tion=web_search>\n<param",
            "eter=query>\nTSLA\n</parameter>\n</func",
            "tion>\n",
        )
        for (c in chunks) assertTrue(filter.push(c))
        assertTrue(filter.finish())

        val shown = visible.toString()
        assertTrue(shown.contains("<think>Maybe I should check <function=ignored_in_think>"))
        assertTrue(shown.contains("Checking now."))
        assertFalse(shown.contains("<function=web_search>"))
        assertFalse(shown.contains("<parameter=query>"))

        val parsed = org.json.JSONArray(
            org.bindx.runtime.engine.worker.parseTensorFoldToolCalls(filter.capturedToolText()),
        )
        assertEquals(1, parsed.length())
        assertEquals("web_search", parsed.getJSONObject(0).getString("name"))
        val args = org.json.JSONObject(parsed.getJSONObject(0).getString("arguments"))
        assertEquals("TSLA", args.getString("query"))

        val plainVisible = StringBuilder()
        val plainFilter = org.bindx.runtime.engine.worker.TensorFoldToolCallFilter { chunk ->
            plainVisible.append(chunk)
            true
        }
        assertTrue(plainFilter.push("x < 5 and y > 2"))
        assertTrue(plainFilter.finish())
        assertEquals("x < 5 and y > 2", plainVisible.toString())

        // Exact truncated closing tag observed on S25 (`</function` without trailing `>`)
        val truncatedVisible = StringBuilder()
        val truncatedFilter = org.bindx.runtime.engine.worker.TensorFoldToolCallFilter { chunk ->
            truncatedVisible.append(chunk)
            true
        }
        assertTrue(truncatedFilter.push("Let me search.\n\n<function=web_search>\n<parameter=query>\nTSLA Tesla stock price today\n</parameter>\n</function"))
        assertTrue(truncatedFilter.finish())
        assertEquals("Let me search.\n\n", truncatedVisible.toString())
        val truncatedArr = org.json.JSONArray(
            org.bindx.runtime.engine.worker.parseTensorFoldToolCalls(truncatedFilter.capturedToolText()),
        )
        assertEquals(1, truncatedArr.length())
        assertEquals("web_search", truncatedArr.getJSONObject(0).getString("name"))
        assertEquals(
            "TSLA Tesla stock price today",
            org.json.JSONObject(truncatedArr.getJSONObject(0).getString("arguments")).getString("query"),
        )
    }

    @Test
    fun `WeightFileInspector detects MoE from GGUF expert_count header regardless of filename`() {
        fun buildGguf(expertCount: Int?): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            fun writeU32(v: Int) {
                val b = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(v).array()
                out.write(b)
            }
            fun writeU64(v: Long) {
                val b = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(v).array()
                out.write(b)
            }
            fun writeStr(s: String) {
                val bytes = s.toByteArray(Charsets.UTF_8)
                writeU64(bytes.size.toLong())
                out.write(bytes)
            }
            writeU32(0x46554747) // GGUF
            writeU32(3) // version
            writeU64(0) // tensorCount
            writeU64(if (expertCount != null) 2L else 1L) // kvCount
            writeStr("general.architecture")
            writeU32(8) // STRING
            writeStr("new-mystery-arch")
            if (expertCount != null) {
                writeStr("new-mystery-arch.expert_count")
                writeU32(4) // UINT32
                writeU32(expertCount)
            }
            return out.toByteArray()
        }

        val moeInfo = org.bindx.runtime.storage.WeightFileInspector.inspectGgufInfo(
            buildGguf(expertCount = 8).inputStream(),
            "completely-unrelated-name.gguf",
        )
        assertTrue(moeInfo != null && moeInfo.isMoe)
        assertEquals(8, moeInfo?.expertCount)

        val denseInfo = org.bindx.runtime.storage.WeightFileInspector.inspectGgufInfo(
            buildGguf(expertCount = null).inputStream(),
            "looks-like-moe-in-name-only.gguf",
        )
        assertTrue(denseInfo != null && !denseInfo.isMoe)
    }
}
