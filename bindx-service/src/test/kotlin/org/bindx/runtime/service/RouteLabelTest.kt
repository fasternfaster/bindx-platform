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
}
