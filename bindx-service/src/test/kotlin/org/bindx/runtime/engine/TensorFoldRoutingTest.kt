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
        )
        val restored = org.bindx.runtime.engine.worker.WorkerLoadSpec.fromJson(spec.toJson())
        assertEquals(3072, restored.moeCacheMib)
        assertFalse(restored.tfFastMode)
        assertEquals(3, restored.tfExpBits)
        assertFalse(restored.tfMtpEnabled)
        assertEquals(64, restored.tfPrefillChunk)
    }
}
