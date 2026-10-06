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
    fun testTier2SubOptimalFallbackOnSnapdragon() {
        val report =
            HardwareAssetMatrix.evaluate(
                modelUriOrPath = "content://saf/model.gguf",
                hasSidecar = true,
                socModel = "SM8750",
                isQnnActive = false,
            )
        assertEquals(OptimizationTier.SUB_OPTIMAL_FALLBACK, report.tier)
        assertEquals("🟡 CPU Fallback", report.badge)
        assertTrue(report.userMessage.contains("Compatibility Mode"))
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
        // ENG-02.4.1: user selected CPU_ONLY — label chosen path, not Fallback.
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
}