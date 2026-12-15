package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommonModelRamFootprintTest {
    private val mib = 1024L * 1024L
    private val gib = 1024L * mib

    @Test
    fun denseModelUsesFullWeightSize() {
        val est = calculateCommonModelRam(
            weightBytes = 2L * gib,
            contextSize = 4096,
            totalRamBytes = 12L * gib,
            availRamBytes = 6L * gib,
        )
        assertEquals(2048, est.weightMb)
        assertEquals(0, est.moeCacheMb)
        assertEquals(64, est.scratchMb)
        assertEquals(2048 + est.kvCacheMb + 64, est.totalEstimatedMb)
        assertFalse(est.isHighPressure)
        assertFalse(est.isMildPressure)
    }

    @Test
    fun largeMoeModelUsesBoundedExpertStreamingRamInsteadOfDiskSize() {
        // Qwen 4 35B-A3B NVFP4: ~44 GB on disk, 32K verified context, 12 GB device (~11.2 GB reported total).
        val est = calculateCommonModelRam(
            weightBytes = 44L * gib,
            contextSize = 32768,
            totalRamBytes = 11200L * mib,
            availRamBytes = 5500L * mib,
            moeCacheMb = DEFAULT_MOE_CACHE_MB,
        )
        assertEquals(DEFAULT_MOE_NON_EXPERT_WEIGHT_MB, est.weightMb)
        assertEquals(DEFAULT_MOE_CACHE_MB, est.moeCacheMb)
        assertTrue("Expected bounded estimate around 5-6 GB, got ${est.totalEstimatedMb} MB", est.totalEstimatedMb in 4500..6500)
        assertTrue("Expected < 60% of 12 GB phone RAM (was ${(est.ofTotal * 100).toInt()}%)", est.ofTotal < 0.60f)
        assertFalse(est.isHighPressure)
    }

    @Test
    fun smallMoeModelUnderStreamingBudgetIsNotInflated() {
        val est = calculateCommonModelRam(
            weightBytes = 2500L * mib,
            contextSize = 4096,
            totalRamBytes = 12L * gib,
            availRamBytes = 6L * gib,
            moeCacheMb = DEFAULT_MOE_CACHE_MB,
        )
        assertEquals(2500, est.weightMb)
        assertEquals(0, est.moeCacheMb)
        assertEquals(64, est.scratchMb)
    }
}
