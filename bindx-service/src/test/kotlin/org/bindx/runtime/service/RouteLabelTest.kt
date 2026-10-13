package org.bindx.runtime.service

import org.bindx.runtime.engine.LiteRtAccelAffordance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteLabelTest {
    @Test
    fun visionTurnNamesTheModelAndMarksVision() {
        assertEquals(
            "Gemma 4 E4B (🟡 CPU Fallback)",
            routeLabel("Gemma 4 E4B", "🟡 CPU Fallback"),
        )
    }

    @Test
    fun textTurnKeepsTheModelName() {
        assertEquals(
            "Gemma 4 E2B (🟡 CPU Fallback)",
            routeLabel("Gemma 4 E2B", "🟡 CPU Fallback"),
        )
    }

    @Test
    fun largeFileIsAllowedWhenFreeRamCoversFilePlusMargin() {
        val file = 3_659_530_240L
        val need = file + LiteRtAccelAffordance.MARGIN_BYTES
        assertTrue(LiteRtAccelAffordance.allowed(lowMemory = false, availMem = need, modelSizeBytes = file))
        assertFalse(LiteRtAccelAffordance.allowed(lowMemory = false, availMem = need - 1, modelSizeBytes = file))
    }

    @Test
    fun lowMemoryRefusesAcceleratorEvenWhenAvailMemLooksLarge() {
        assertFalse(
            LiteRtAccelAffordance.allowed(
                lowMemory = true,
                availMem = 8L * 1024 * 1024 * 1024,
                modelSizeBytes = 500L * 1024 * 1024,
            ),
        )
    }

    @Test
    fun gemma4E2bVisionAllocatesOnGpuWhenAvailableRamIs32Gb() {
        // ENG-01.3.4: 2.58 GB Gemma 4 E2B must allocate on GPU when ~3.2 GB RAM is available
        val gemma4E2bBinary = 2_770_211_635L // 2.58 GiB
        val availMemBinary = 3_435_973_836L // 3.2 GiB
        assertTrue(LiteRtAccelAffordance.allowed(lowMemory = false, availMem = availMemBinary, modelSizeBytes = gemma4E2bBinary))

        val gemma4E2bDecimal = 2_580_000_000L // 2.58 GB
        val availMemDecimal = 3_200_000_000L // 3.2 GB
        assertTrue(LiteRtAccelAffordance.allowed(lowMemory = false, availMem = availMemDecimal, modelSizeBytes = gemma4E2bDecimal))

        val insufficientMem = gemma4E2bBinary + LiteRtAccelAffordance.MARGIN_BYTES - 1
        assertFalse(LiteRtAccelAffordance.allowed(lowMemory = false, availMem = insufficientMem, modelSizeBytes = gemma4E2bBinary))
    }

    @Test
    fun gemma4E2bWithGpuBackendProducesGpuBadge() {
        val report = org.bindx.runtime.engine.HardwareAssetMatrix.evaluate(
            modelUriOrPath = "file:///sdcard/Documents/LLM Models/gemma-4-E2B-it.litertlm",
            hasSidecar = true,
            socModel = "SM8750",
            activeBackend = "Qualcomm Adreno GPU",
        )
        assertEquals("🟢 GPU (LiteRT)", report.badge)
        assertEquals(
            "Gemma 4 E2B (🟢 GPU (LiteRT))",
            routeLabel("Gemma 4 E2B", report.badge),
        )
    }

    @Test
    fun gemma4E2bChosenCpuOnlyIsNotFallback() {
        val report = org.bindx.runtime.engine.HardwareAssetMatrix.evaluate(
            modelUriOrPath = "file:///sdcard/Documents/LLM Models/gemma-4-E2B-it.litertlm",
            hasSidecar = true,
            socModel = "SM8750",
            activeBackend = "CPU",
            preference = org.bindx.runtime.engine.AccelerationPreference.CPU_ONLY,
        )
        assertEquals("🟢 CPU", report.badge)
        assertFalse(report.badge.contains("Fallback", ignoreCase = true))
        assertEquals(
            "Gemma 4 E2B (🟢 CPU)",
            routeLabel("Gemma 4 E2B", report.badge),
        )
    }

    @Test
    fun gemma4E2bTrueCpuFallbackKeepsFallbackBadge() {
        val report = org.bindx.runtime.engine.HardwareAssetMatrix.evaluate(
            modelUriOrPath = "file:///sdcard/Documents/LLM Models/gemma-4-E2B-it.litertlm",
            hasSidecar = true,
            socModel = "SM8750",
            activeBackend = "CPU",
            preference = org.bindx.runtime.engine.AccelerationPreference.PREFER_NPU,
        )
        assertEquals("🟡 CPU Fallback", report.badge)
        assertEquals(
            "Gemma 4 E2B (🟡 CPU Fallback)",
            routeLabel("Gemma 4 E2B", report.badge),
        )
    }
}
