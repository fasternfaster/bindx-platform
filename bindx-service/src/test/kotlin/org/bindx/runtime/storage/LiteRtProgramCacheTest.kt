package org.bindx.runtime.storage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteRtProgramCacheTest {
    @Test
    fun cpuCacheAlone_isNotAProgramCache() {
        assertFalse(
            LiteRtModelCache.programCachePresent(
                listOf("gemma-4-e2b.xnnpack_cache"),
                listOf("gemma-4-e2b"),
            ),
        )
    }

    @Test
    fun cpuCachePlusUnscopedProgramFile_doesNotMatchAnotherModel() {
        assertFalse(
            LiteRtModelCache.programCachePresent(
                listOf("qwen.xnnpack_cache", "_mldrift_program_cache.bin"),
                listOf("gemma-4-e2b"),
            ),
        )
    }

    @Test
    fun namedProgramCache_matchesModel() {
        assertTrue(
            LiteRtModelCache.programCachePresent(
                listOf("gemma-4-e2b_mldrift_program_cache.bin"),
                listOf("gemma-4-e2b"),
            ),
        )
    }

    @Test
    fun gpuPeakSkipsTheCpuCache() {
        assertFalse(LiteRtModelCache.countsTowardPeak("gemma-4-e4b.xnnpack_cache", LiteRtPeakCache.GPU))
        assertTrue(LiteRtModelCache.countsTowardPeak("gemma-4-e4b_mldrift_program_cache.bin", LiteRtPeakCache.GPU))
        assertTrue(LiteRtModelCache.countsTowardPeak("gemma-4-e4b_mldrift_weight_cache.bin", LiteRtPeakCache.GPU))
        assertTrue(LiteRtModelCache.countsTowardPeak("gemma-4-e4b.xnnpack_cache", LiteRtPeakCache.CPU))
        assertFalse(LiteRtModelCache.countsTowardPeak("gemma-4-e4b_mldrift_program_cache.bin", LiteRtPeakCache.CPU))
    }

    @Test
    fun programCacheBesideNamedWeightCache_matchesModel() {
        assertTrue(
            LiteRtModelCache.programCachePresent(
                listOf("_mldrift_program_cache.bin", "gemma-4-e2b_mldrift_weight_cache.bin"),
                listOf("gemma-4-e2b"),
            ),
        )
    }
}
