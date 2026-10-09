package org.bindx.runtime.service

import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.runtime.engine.AccelerationPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceStatusNotifierTest {
    private data class Emit(val code: Int, val detail: InferenceStatusDetail, val elapsed: Long)

    private fun notifier(start: Long = 1_000L, now: Long = 1_500L): Pair<InferenceStatusNotifier, MutableList<Emit>> {
        val emits = mutableListOf<Emit>()
        val notifier = InferenceStatusNotifier(start, clock = { now }) { code, raw, elapsed ->
            val detail = InferenceStatusDetail.decode(raw)
            checkNotNull(detail) { raw }
            emits += Emit(code, detail, elapsed)
        }
        return notifier to emits
    }

    @Test
    fun coldLitertGpuCacheMiss_emitsLoadThenShadersThenRun() {
        val (notifier, emits) = notifier()
        notifier.onColdLoad(
            modality = Modality.TEXT_LLM,
            modelId = "gemma-4-E2B",
            previousModality = null,
            previousModelId = null,
            expectShaderCompile = true,
        )
        notifier.onWarmup(Modality.TEXT_LLM, "gemma-4-E2B")
        notifier.onFirstOutput(Modality.TEXT_LLM, "gemma-4-E2B")
        notifier.onFirstOutput(Modality.TEXT_LLM, "gemma-4-E2B")
        notifier.onTerminal()
        notifier.onTerminal()
        assertEquals(
            listOf(
                InferenceStatus.LOADING_WEIGHTS,
                InferenceStatus.COMPILING_SHADERS,
                InferenceStatus.WARMING_UP,
                InferenceStatus.GENERATING,
                InferenceStatus.IDLE,
            ),
            emits.map { it.code },
        )
        assertEquals(500L, emits.first().elapsed)
        assertEquals("", emits.first().detail.swapFrom)
    }

    @Test
    fun warmGguf_skipsLoadAndShaders() {
        val (notifier, emits) = notifier()
        notifier.onWarmup(Modality.TEXT_LLM, "qwen")
        notifier.onFirstOutput(Modality.TEXT_LLM, "qwen")
        notifier.onTerminal()
        assertEquals(
            listOf(InferenceStatus.WARMING_UP, InferenceStatus.GENERATING, InferenceStatus.IDLE),
            emits.map { it.code },
        )
    }

    @Test
    fun crossModalityColdLoad_fillsSwapFields() {
        val (notifier, emits) = notifier()
        notifier.onColdLoad(
            modality = Modality.TEXT_TO_IMAGE,
            modelId = "sd15",
            previousModality = Modality.TEXT_LLM,
            previousModelId = "qwen",
            expectShaderCompile = false,
        )
        val detail = emits.single().detail
        assertEquals(InferenceStatus.LOADING_WEIGHTS, emits.single().code)
        assertEquals(Modality.TEXT_LLM, detail.swapFrom)
        assertEquals(Modality.TEXT_TO_IMAGE, detail.swapTo)
        assertTrue(detail.isCrossModalitySwap)
    }

    @Test
    fun sameModalityModelSwap_leavesSwapEmpty() {
        val (notifier, emits) = notifier()
        notifier.onColdLoad(
            modality = Modality.TEXT_LLM,
            modelId = "gemma-4-E2B",
            previousModality = Modality.TEXT_LLM,
            previousModelId = "qwen2.5-0.5b",
            expectShaderCompile = false,
        )
        val detail = emits.single().detail
        assertEquals("", detail.swapFrom)
        assertEquals("", detail.swapTo)
        assertFalse(detail.isCrossModalitySwap)
    }

    @Test
    fun workerAlive_repeatsAndDoesNotReopenPhases() {
        val (notifier, emits) = notifier()
        notifier.forward(InferenceStatus.LOADING_WEIGHTS, detail("TEXT_LLM"), 10L)
        notifier.forward(InferenceStatus.WORKER_ALIVE, detail("TEXT_LLM"), 10_000L)
        notifier.forward(InferenceStatus.WORKER_ALIVE, detail("TEXT_LLM"), 20_000L)
        notifier.forward(InferenceStatus.LOADING_WEIGHTS, detail("TEXT_LLM"), 20_100L)
        notifier.forward(InferenceStatus.GENERATING, detail("TEXT_LLM"), 21_000L)
        notifier.forward(InferenceStatus.WORKER_ALIVE, detail("TEXT_LLM"), 30_000L)
        notifier.forward(InferenceStatus.GENERATING, detail("TEXT_LLM"), 30_100L)
        notifier.forward(InferenceStatus.IDLE, detail("TEXT_LLM"), 40_000L)
        notifier.forward(InferenceStatus.WORKER_ALIVE, detail("TEXT_LLM"), 41_000L)
        notifier.forward(InferenceStatus.IDLE, detail("TEXT_LLM"), 42_000L)
        assertEquals(
            listOf(
                InferenceStatus.LOADING_WEIGHTS,
                InferenceStatus.WORKER_ALIVE,
                InferenceStatus.WORKER_ALIVE,
                InferenceStatus.GENERATING,
                InferenceStatus.WORKER_ALIVE,
                InferenceStatus.IDLE,
            ),
            emits.map { it.code },
        )
        assertEquals(10_000L, emits[1].elapsed)
        assertEquals("TEXT_LLM", emits[1].detail.modality)
    }

    private fun detail(modality: String): String =
        InferenceStatusDetail.encode(modality, "m", "", "")

    @Test
    fun shaderCompile_onlyForLitertAcceleratorWithoutProgramCache() {
        assertTrue(
            InferenceStatusNotifier.shouldCompileShaders(
                "file:///models/gemma.litertlm",
                AccelerationPreference.PREFER_GPU,
                hasProgramCache = false,
            ),
        )
        assertFalse(
            InferenceStatusNotifier.shouldCompileShaders(
                "file:///models/gemma.litertlm",
                AccelerationPreference.PREFER_GPU,
                hasProgramCache = true,
            ),
        )
        assertFalse(
            InferenceStatusNotifier.shouldCompileShaders(
                "file:///models/gemma.litertlm",
                AccelerationPreference.CPU_ONLY,
                hasProgramCache = false,
            ),
        )
        assertFalse(
            InferenceStatusNotifier.shouldCompileShaders(
                "file:///models/qwen.gguf",
                AccelerationPreference.PREFER_GPU,
                hasProgramCache = false,
            ),
        )
    }
}
