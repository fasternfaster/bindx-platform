package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareAssetMatrixTest {
    @Test
    fun testSnapdragonFlagshipSoCRegex() {
        assertTrue(HardwareAssetMatrix.isSnapdragonFlagship("SM8550")) // 8 Gen 2
        assertTrue(HardwareAssetMatrix.isSnapdragonFlagship("SM8650")) // 8 Gen 3
        assertTrue(HardwareAssetMatrix.isSnapdragonFlagship("SM8750")) // 8 Elite
        assertTrue(HardwareAssetMatrix.isSnapdragonFlagship("QUALCOMM SM8650-AB"))

        assertFalse(HardwareAssetMatrix.isSnapdragonFlagship("SM8450")) // 8 Gen 1
        assertFalse(HardwareAssetMatrix.isSnapdragonFlagship("TENSOR G4"))
        assertFalse(HardwareAssetMatrix.isSnapdragonFlagship("DIMENSITY 9300"))
        assertFalse(HardwareAssetMatrix.isSnapdragonFlagship("EXYNOS 2400"))
    }

    @Test
    fun testTier1FullyAccelerated() {
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "content://saf/model.serialized.bin",
                hasSidecar = true,
                socModel = "SM8650",
                isQnnActive = true,
            )
        assertEquals(OptimizationTier.FULLY_ACCELERATED, report.tier)
        assertEquals("🟢 NPU (HTP)", report.badge)
        assertTrue(report.userMessage.contains("Hexagon NPU"))
    }

    @Test
    fun testGgufOnAutoIsCpuNotFallbackOnSnapdragon() {
        // Sprint 23: AUTO routes GGUF to the CPU on purpose; that is not a fallback.
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "content://saf/model.gguf",
                hasSidecar = true,
                socModel = "SM8750",
                isQnnActive = false,
                activeBackend = "CPU",
                preference = AccelerationPreference.AUTO,
            )
        assertEquals(OptimizationTier.PLATFORM_NATIVE, report.tier)
        assertFalse(report.badge.contains("Fallback"))
    }

    @Test
    fun testGgufPreferGpuLandingOnCpuIsFallbackOnSnapdragon() {
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "content://saf/model.gguf",
                hasSidecar = true,
                socModel = "SM8750",
                isQnnActive = false,
                activeBackend = "CPU Fallback",
                preference = AccelerationPreference.PREFER_GPU,
            )
        assertEquals(OptimizationTier.SUB_OPTIMAL_FALLBACK, report.tier)
        assertTrue(report.badge.endsWith("CPU Fallback"))
        assertTrue(report.userMessage.contains("Compatibility Mode"))
    }

    @Test
    fun ggufPreferGpuOnSnapdragonIsAcceleratedNotCpuFallback() {
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "file:///sdcard/Documents/LLM Models/gemma-4-E2B/gemma-4-E2B_q4_0-it.gguf",
                hasSidecar = true,
                socModel = "SM8750",
                activeBackend = "Qualcomm Adreno GPU (OpenCL)",
                preference = AccelerationPreference.PREFER_GPU,
            )
        assertEquals(OptimizationTier.FULLY_ACCELERATED, report.tier)
        assertEquals("🟢 GPU (OpenCL)", report.badge)
        assertTrue(report.userMessage.contains("llama.cpp OpenCL"))
    }

    @Test
    fun ggufCpuOnlyOnSnapdragonKeepsChosenCpuBadge() {
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "file:///sdcard/model.gguf",
                hasSidecar = true,
                socModel = "SM8750",
                activeBackend = "CPU",
                preference = AccelerationPreference.CPU_ONLY,
            )
        assertEquals("🟢 CPU", report.badge)
    }

    @Test
    fun testTier3PlatformNativeOnTensorOrStandard() {
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "content://saf/model.gguf",
                hasSidecar = true,
                socModel = "TENSOR_G4",
                isQnnActive = false,
            )
        assertEquals(OptimizationTier.PLATFORM_NATIVE, report.tier)
        assertEquals("🟢 CPU (KleidiAI)", report.badge)
        assertTrue(report.userMessage.contains("Platform Optimized"))
    }

    @Test
    fun testTier1FullyAcceleratedStaticCatalog() {
        // When browsing in catalog without active inference
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "file:///sdcard/Documents/LLM%20Models/qwen3_4b-geniex_qairt-w4a16/part1_of_4.bin",
                hasSidecar = true,
                socModel = "SM8750",
            )
        assertEquals(OptimizationTier.FULLY_ACCELERATED, report.tier)
        assertEquals("🟢 NPU (HTP)", report.badge)
    }

    @Test
    fun testWhisperNonLlmDoesNotRouteToHexagonNpu() {
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "file:///sdcard/Documents/LLM%20Models/whisper-tiny.en.bin",
                hasSidecar = true,
                socModel = "SM8750",
                modality = "STT",
            )
        assertEquals(OptimizationTier.PLATFORM_NATIVE, report.tier)
        assertEquals("🟢 CPU (KleidiAI)", report.badge)
    }

    @Test
    fun testTier1LiteRtLlmFullyAcceleratedOnSnapdragon() {
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "file:///sdcard/Documents/LLM Models/gemma-4-E2B-it.litertlm",
                hasSidecar = true,
                socModel = "SM8750",
                isQnnActive = true,
            )
        assertEquals(OptimizationTier.FULLY_ACCELERATED, report.tier)
        assertEquals("🟢 NPU (LiteRT)", report.badge)
        assertTrue(report.userMessage.contains("LiteRT-LM"))
    }

    @Test
    fun testTier2LiteRtLlmGpuAcceleratedOnSnapdragon() {
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "file:///sdcard/Documents/LLM Models/gemma-4-E2B-it.litertlm",
                hasSidecar = true,
                socModel = "SM8750",
                activeBackend = "Qualcomm Adreno GPU",
            )
        assertEquals(OptimizationTier.FULLY_ACCELERATED, report.tier)
        assertEquals("🟢 GPU (LiteRT)", report.badge)
        assertTrue(report.userMessage.contains("Adreno GPU"))
    }

    @Test
    fun testLiteRtLlmCpuFallbackWhenAcceleratorRequested() {
        // True fallback: AUTO/NPU/GPU requested but landed on CPU.
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "file:///sdcard/Documents/LLM Models/gemma-4-E2B-it.litertlm",
                hasSidecar = true,
                socModel = "SM8750",
                activeBackend = "CPU",
                preference = AccelerationPreference.PREFER_GPU,
            )
        assertEquals(OptimizationTier.SUB_OPTIMAL_FALLBACK, report.tier)
        assertEquals("🟡 CPU Fallback", report.badge)
        assertTrue(report.userMessage.contains("Compatibility Mode"))
    }

    @Test
    fun testLiteRtLlmChosenCpuOnlyIsNotFallback() {
        // ENG-16.1: user selected CPU_ONLY — label chosen path, not Fallback.
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "file:///sdcard/Documents/LLM Models/gemma-4-E2B-it.litertlm",
                hasSidecar = true,
                socModel = "SM8750",
                activeBackend = "CPU",
                preference = AccelerationPreference.CPU_ONLY,
            )
        assertEquals(OptimizationTier.PLATFORM_NATIVE, report.tier)
        assertEquals("🟢 CPU", report.badge)
        assertFalse(report.badge.contains("Fallback", ignoreCase = true))
        assertTrue(report.userMessage.contains("CPU selected"))
    }

    @Test
    fun testGgufChosenCpuOnlyIsNotFallbackOnFlagship() {
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "content://saf/model.gguf",
                hasSidecar = true,
                socModel = "SM8750",
                preference = AccelerationPreference.CPU_ONLY,
            )
        assertEquals(OptimizationTier.PLATFORM_NATIVE, report.tier)
        assertEquals("🟢 CPU", report.badge)
        assertFalse(report.badge.contains("Fallback", ignoreCase = true))
    }

    @Test
    fun testTextToImageIsNpuOnlyNeverCpu() {
        // IMG-01.2.2.1: SD 1.5 after cache clear / before first run (no activeBackend, no QNN state).
        val socs = listOf("SM8750", "SM8650", "TENSOR_G4")
        val modalities = listOf("TEXT_TO_IMAGE", "text_to_image", "IMAGE_GENERATION", "IMAGE_DIFFUSION", "IMAGE_EDIT")
        for (soc in socs) {
            for (modality in modalities) {
                val report =
                    HardwareAssetMatrix.evaluate(
                        modelUriOrPath = "file:///sdcard/Documents/LLM%20Models/stable-diffusion-v1-5/unet.serialized.bin",
                        hasSidecar = true,
                        socModel = soc,
                        modality = modality,
                    )
                assertEquals(OptimizationTier.FULLY_ACCELERATED, report.tier)
                assertEquals(HardwareAssetMatrix.NPU_ONLY_IMAGE_BADGE, report.badge)
                assertTrue(report.badge.contains("NPU"))
                assertFalse(report.badge.contains("CPU", ignoreCase = true))
                assertFalse(report.badge.contains("KleidiAI", ignoreCase = true))
                assertTrue(report.userMessage.contains("NPU-only"))
                assertFalse(report.userMessage.contains("KleidiAI", ignoreCase = true))
            }
        }
    }

    @Test
    fun testTextToImageIgnoresCpuOrGpuBackendHints() {
        // CPU/GPU are not selectable for diffusion graphs; stale hints must not leak into the label.
        val hints =
            listOf(
                Pair<String?, AccelerationPreference?>("CPU", AccelerationPreference.CPU_ONLY),
                Pair<String?, AccelerationPreference?>("CPU Fallback", null),
                Pair<String?, AccelerationPreference?>("Qualcomm Adreno GPU", AccelerationPreference.PREFER_GPU),
            )
        for ((backend, pref) in hints) {
            val report =
                HardwareAssetMatrix.evaluate(
                    modelUriOrPath = "content://saf/sd15",
                    hasSidecar = false,
                    socModel = "SM8750",
                    modality = "TEXT_TO_IMAGE",
                    activeBackend = backend,
                    preference = pref,
                )
            assertEquals(OptimizationTier.FULLY_ACCELERATED, report.tier)
            assertEquals(HardwareAssetMatrix.NPU_ONLY_IMAGE_BADGE, report.badge)
        }
    }

    @Test
    fun testMissingSidecarWarning() {
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "content://saf/model.gguf",
                hasSidecar = false,
                socModel = "TENSOR_G4",
                isQnnActive = false,
            )
        assertFalse(report.hasSidecar)
        assertTrue(report.sidecarWarning?.contains("Missing metadata sidecar") == true)
    }

    // Lev 2026-10-28: Gemma 4 GGUF tuning screen said "CPU Fallback" while running on GPU (preference only, no live backend).
    @Test
    fun ggufGpuPreferenceWithoutRuntimeEvidenceIsNotFallback() {
        val gguf = "file:///sdcard/Documents/LLM Models/gemma-4-E4B-it-Q4_K_M.gguf"
        for (pref in listOf(AccelerationPreference.PREFER_GPU, AccelerationPreference.PREFER_NPU)) {
            val report = HardwareAssetMatrix.evaluate(modelUriOrPath = gguf, socModel = "SM8750", modality = "TEXT_LLM", preference = pref)
            assertTrue(report.tier != OptimizationTier.SUB_OPTIMAL_FALLBACK)
            assertTrue(!report.userMessage.contains("Compatibility Mode"))
        }
    }

    @Test
    fun ggufGpuRequestedButRuntimeOnCpuIsFallback() {
        val report = HardwareAssetMatrix.evaluate(
            modelUriOrPath = "file:///sdcard/Documents/LLM Models/gemma-4-E4B-it-Q4_K_M.gguf",
            socModel = "SM8750",
            modality = "TEXT_LLM",
            activeBackend = "CPU",
            preference = AccelerationPreference.PREFER_GPU,
        )
        assertEquals(OptimizationTier.SUB_OPTIMAL_FALLBACK, report.tier)
        assertTrue(report.userMessage.contains("Compatibility Mode"))
    }

    @Test
    fun testCanonicalSocModelAndCodenames() {
        assertEquals("SM8750", HardwareAssetMatrix.canonicalSocModel("SM8750"))
        assertEquals("SM8750", HardwareAssetMatrix.canonicalSocModel("sun"))
        assertEquals("SM8750", HardwareAssetMatrix.canonicalSocModel("QUALCOMM SM8750-AB"))
        assertEquals("SM8650", HardwareAssetMatrix.canonicalSocModel("pineapple"))
        assertEquals("SM8550", HardwareAssetMatrix.canonicalSocModel("kalama"))
        assertEquals("SM8450", HardwareAssetMatrix.canonicalSocModel("taro"))
        assertEquals("SM8350", HardwareAssetMatrix.canonicalSocModel("lahaina"))
        assertEquals("SM8250", HardwareAssetMatrix.canonicalSocModel("kona"))
        assertEquals("SC8380XP", HardwareAssetMatrix.canonicalSocModel("sc8380xp"))
        assertEquals("TENSOR_G4", HardwareAssetMatrix.canonicalSocModel("Tensor G4"))
        assertEquals("DIMENSITY_9300", HardwareAssetMatrix.canonicalSocModel("Dimensity 9300"))
        assertEquals("EXYNOS_2400", HardwareAssetMatrix.canonicalSocModel("Exynos 2400"))
    }

    @Test
    fun testSocDisplayName() {
        assertTrue(HardwareAssetMatrix.getSocDisplayName("SM8750").contains("Snapdragon 8 Elite"))
        assertTrue(HardwareAssetMatrix.getSocDisplayName("sun").contains("Snapdragon 8 Elite"))
        assertTrue(HardwareAssetMatrix.getSocDisplayName("SM8650").contains("Snapdragon 8 Gen 3"))
        assertTrue(HardwareAssetMatrix.getSocDisplayName("SM8550").contains("Snapdragon 8 Gen 2"))
        assertTrue(HardwareAssetMatrix.getSocDisplayName("SC8380XP").contains("Snapdragon X Elite"))
        assertEquals("Standard Device", HardwareAssetMatrix.getSocDisplayName(""))
    }

    @Test
    fun testSocCompatibility() {
        // Universal models (targetSoc null or blank) are compatible with any device
        assertTrue(HardwareAssetMatrix.isSocCompatible(null, "SM8750"))
        assertTrue(HardwareAssetMatrix.isSocCompatible("", "SM8650"))
        assertTrue(HardwareAssetMatrix.isSocCompatible(null, "TENSOR_G4"))

        // Exact match
        assertTrue(HardwareAssetMatrix.isSocCompatible("SM8750", "SM8750"))
        assertTrue(HardwareAssetMatrix.isSocCompatible("SM8750", "sun"))
        assertTrue(HardwareAssetMatrix.isSocCompatible("SM8750", "QUALCOMM SM8750-AB"))

        // Mismatched SoCs
        assertFalse(HardwareAssetMatrix.isSocCompatible("SM8750", "SM8650"))
        assertFalse(HardwareAssetMatrix.isSocCompatible("SM8750", "pineapple"))
        assertFalse(HardwareAssetMatrix.isSocCompatible("SM8750", "TENSOR_G4"))
        assertFalse(HardwareAssetMatrix.isSocCompatible("SM8750", ""))
    }
}
