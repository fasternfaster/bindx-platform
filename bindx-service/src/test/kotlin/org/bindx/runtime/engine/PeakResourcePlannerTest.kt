package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeakResourcePlannerTest {
    private val mib = 1024L * 1024L
    private val gib = 1024L * mib

    @Test
    fun estimateAddsWeightsKvWorkspaceProjectorAndCaches() {
        val peak = PeakResourcePredictor.estimate(
            PeakResourceInput(
                weightBytes = 2 * gib,
                accelerator = LoadAccelerator.GPU,
                nCtx = 4096,
                hasProjector = true,
                cachedBinaryBytes = 100 * mib,
            ),
        )
        assertEquals(2 * gib, peak.weightBytes)
        assertEquals(4096L * 112L * 1024L, peak.kvBytes)
        assertEquals(64 * mib + (2 * gib * 0.25).toLong(), peak.workspaceBytes)
        assertEquals(PeakResourcePredictor.PROJECTOR_BYTES, peak.projectorBytes)
        assertEquals(100 * mib, peak.cachedBinaryBytes)
        assertEquals(
            peak.weightBytes + peak.kvBytes + peak.workspaceBytes + peak.projectorBytes + peak.cachedBinaryBytes,
            peak.totalBytes,
        )
    }

    @Test
    fun kvGrowsWithContextAndHasFloorForTinyModels() {
        val small = PeakResourcePredictor.estimate(PeakResourceInput(100 * mib, LoadAccelerator.CPU, nCtx = 1000))
        assertEquals(1000L * PeakResourcePredictor.MIN_KV_BYTES_PER_TOKEN, small.kvBytes)
        val noKv = PeakResourcePredictor.estimate(PeakResourceInput(100 * mib, LoadAccelerator.CPU, nCtx = 1000, hasKvCache = false))
        assertEquals(0L, noKv.kvBytes)
    }

    @Test
    fun unknownWeightsUseDefault() {
        val peak = PeakResourcePredictor.estimate(PeakResourceInput(0L, LoadAccelerator.CPU))
        assertEquals(PeakResourcePredictor.DEFAULT_TEXT_WEIGHT_BYTES, peak.weightBytes)
    }

    private fun peakOf(total: Long) = PeakEstimate(total, 0, 0, 0, 0)

    @Test
    fun loadsWhenPeakFitsHeadroom() {
        // 8 GB device: headroom 1.6 GB, so the ceiling is 6.4 GB. A short availMem snapshot does not refuse.
        val plan = LoadPlanner.plan(peakOf(2 * gib), MemoryBudget(1 * gib, 8 * gib, false), listOf(ResidentModel("TTS", 80 * mib)))
        assertTrue(plan is LoadPlan.Load)
    }

    @Test
    fun stagesOnlyAsManyResidentsAsNeeded() {
        val residents = listOf(ResidentModel("TTS", 500 * mib), ResidentModel("IMAGE", 2 * gib), ResidentModel("TEXT", 1 * gib))
        // Ceiling 6.4 GB. Keeping everyone leaves 2.9 GB, short of 4 GB. TTS then IMAGE free enough; TEXT stays.
        val plan = LoadPlanner.plan(peakOf(4 * gib), MemoryBudget(1 * gib, 8 * gib, false), residents)
        assertTrue(plan is LoadPlan.Stage)
        assertEquals(listOf("TTS", "IMAGE"), (plan as LoadPlan.Stage).evict.map { it.kind })
    }

    @Test
    fun refusesWhenNothingCanMakeRoom() {
        // Ceiling is 6.4 GB. 7 GB cannot fit even after the cached-app reclaim.
        val plan = LoadPlanner.plan(peakOf(7 * gib), MemoryBudget(4 * gib, 8 * gib, false), listOf(ResidentModel("TTS", 80 * mib)))
        assertTrue(plan is LoadPlan.Refuse)
    }

    @Test
    fun lowMemoryEvictsEveryResidentFirst() {
        val residents = listOf(ResidentModel("TTS", 80 * mib), ResidentModel("TEXT", 1500 * mib))
        val plan = LoadPlanner.plan(peakOf(100 * mib), MemoryBudget(4 * gib, 8 * gib, true), residents)
        assertEquals(listOf("TTS", "TEXT"), (plan as LoadPlan.Stage).evict.map { it.kind })
        val alone = LoadPlanner.plan(peakOf(100 * mib), MemoryBudget(4 * gib, 8 * gib, true), emptyList())
        assertTrue(alone is LoadPlan.Load)
    }

    @Test
    fun headroomFloorAppliesOnSmallDevices() {
        // 2 GB device: 20% is under the 600 MB floor, so the ceiling is 2 GB - 600 MB.
        assertTrue(LoadPlanner.plan(peakOf(1400 * mib), MemoryBudget(200 * mib, 2 * gib, false), emptyList()) is LoadPlan.Load)
        assertTrue(LoadPlanner.plan(peakOf(1600 * mib), MemoryBudget(200 * mib, 2 * gib, false), emptyList()) is LoadPlan.Refuse)
    }

    @Test
    fun noReadingNeverRefuses() {
        assertTrue(LoadPlanner.plan(peakOf(50 * gib), MemoryBudget(0, 0, false), emptyList()) is LoadPlan.Load)
    }

    @Test
    fun swapUnderTheKillLineStillAttemptsTheLoad() {
        // 55% of 4 GB is 2.2 GB. 1 GB free is under that line, and avail is only 2 GB.
        // The ceiling stays total minus headroom (6.4 GB), so a 3 GB peak starts and the OS can reclaim.
        // 7 GB is over that ceiling and is still refused.
        val tight = MemoryBudget(2 * gib, 8 * gib, false, swapFreeBytes = 1 * gib, swapTotalBytes = 4 * gib)
        assertTrue(LoadPlanner.plan(peakOf(3 * gib), tight, emptyList()) is LoadPlan.Load)
        assertTrue(LoadPlanner.plan(peakOf(7 * gib), tight, emptyList()) is LoadPlan.Refuse)
    }

    @Test
    fun shortAvailSnapshotDoesNotRefuse() {
        val slack = MemoryBudget(2 * gib, 8 * gib, false, swapFreeBytes = (3.5 * gib).toLong(), swapTotalBytes = 4 * gib)
        assertTrue(LoadPlanner.plan(peakOf(4 * gib), slack, emptyList()) is LoadPlan.Load)
        assertTrue(LoadPlanner.plan(peakOf(7 * gib), slack, emptyList()) is LoadPlan.Refuse)
    }

    @Test
    fun keepsDiffusionWhenTheTextPeakFitsBesideIt() {
        // Ceiling 6.4 GB. Diffusion 1.2 GB leaves 5.2 GB. A 1 GB model peaks near 1.2 GB.
        val plan = LoadPlanner.planDiffusionCoResidency(
            PeakResourceInput(1 * gib, LoadAccelerator.CPU, nCtx = 0, hasKvCache = false),
            MemoryBudget(4 * gib, 8 * gib, false),
            diffusionBytes = 1200 * mib,
        )
        assertTrue(plan is LoadPlan.Load)
    }

    @Test
    fun evictsDiffusionWhenTheTextPeakNeedsThatRoom() {
        // 5 GB weights peak about 5.6 GB. Beside 1.2 GB diffusion the 5.2 GB remainder is short.
        // After eviction the 6.4 GB ceiling still holds the peak.
        val plan = LoadPlanner.planDiffusionCoResidency(
            PeakResourceInput(5 * gib, LoadAccelerator.CPU, nCtx = 0, hasKvCache = false),
            MemoryBudget(4 * gib, 8 * gib, false),
            diffusionBytes = 1200 * mib,
        )
        assertTrue(plan is LoadPlan.Stage)
        assertEquals(listOf("IMAGE"), (plan as LoadPlan.Stage).evict.map { it.kind })
    }

    @Test
    fun refusesWhenTheTextPeakDoesNotFitEvenAfterDiffusion() {
        val plan = LoadPlanner.planDiffusionCoResidency(
            PeakResourceInput(7 * gib, LoadAccelerator.CPU, nCtx = 0, hasKvCache = false),
            MemoryBudget(4 * gib, 8 * gib, false),
            diffusionBytes = 1200 * mib,
        )
        assertTrue(plan is LoadPlan.Refuse)
    }

    @Test
    fun noDiffusionResidentDoesNotAskForAnEviction() {
        val plan = LoadPlanner.planDiffusionCoResidency(
            PeakResourceInput(6 * gib, LoadAccelerator.CPU, nCtx = 0, hasKvCache = false),
            MemoryBudget(1 * gib, 8 * gib, false),
            diffusionBytes = 0,
        )
        assertTrue(plan is LoadPlan.Load)
    }

    @Test
    fun lowMemoryEvictsResidentDiffusion() {
        val plan = LoadPlanner.planDiffusionCoResidency(
            PeakResourceInput(100 * mib, LoadAccelerator.CPU, nCtx = 0, hasKvCache = false),
            MemoryBudget(4 * gib, 8 * gib, true),
            diffusionBytes = 1200 * mib,
        )
        assertTrue(plan is LoadPlan.Stage)
        assertEquals(listOf("IMAGE"), (plan as LoadPlan.Stage).evict.map { it.kind })
    }

    @Test
    fun textLoadAcceleratorMatchesTheEngineThatWillRun() {
        assertEquals(LoadAccelerator.NPU, textLoadAccelerator(ModelFormat.QNN_SERIALIZED_BIN, AccelerationPreference.AUTO))
        assertEquals(LoadAccelerator.CPU, textLoadAccelerator(ModelFormat.LITERT_BUNDLE, AccelerationPreference.CPU_ONLY))
        assertEquals(LoadAccelerator.NPU, textLoadAccelerator(ModelFormat.LITERT_BUNDLE, AccelerationPreference.PREFER_NPU))
        assertEquals(LoadAccelerator.GPU, textLoadAccelerator(ModelFormat.LITERT_BUNDLE, AccelerationPreference.PREFER_GPU))
        assertEquals(LoadAccelerator.GPU, textLoadAccelerator(ModelFormat.LITERT_BUNDLE, AccelerationPreference.AUTO))
        assertEquals(LoadAccelerator.GPU, textLoadAccelerator(ModelFormat.GGUF, AccelerationPreference.PREFER_GPU))
        assertEquals(LoadAccelerator.NPU, textLoadAccelerator(ModelFormat.GGUF, AccelerationPreference.PREFER_NPU))
        assertEquals(LoadAccelerator.CPU, textLoadAccelerator(ModelFormat.GGUF, AccelerationPreference.AUTO))
        assertEquals(LoadAccelerator.CPU, textLoadAccelerator(ModelFormat.GGUF, AccelerationPreference.CPU_ONLY))
    }

    @Test
    fun parseSwapBytesReadsKilobytes() {
        val (free, total) = parseSwapBytes("MemTotal: 100 kB\nSwapTotal: 1000 kB\nSwapFree: 400 kB\n")
        assertEquals(400L * 1024L, free)
        assertEquals(1000L * 1024L, total)
        assertEquals(-1L, parseSwapBytes("MemTotal: 100 kB\n").first)
    }
}
