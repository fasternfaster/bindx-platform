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
        // 8 GB device: headroom 1.6 GB; avail 4 GB -> permissible 2.4 GB.
        val plan = LoadPlanner.plan(peakOf(2 * gib), MemoryBudget(4 * gib, 8 * gib, false), listOf(ResidentModel("TTS", 80 * mib)))
        assertTrue(plan is LoadPlan.Load)
    }

    @Test
    fun stagesOnlyAsManyResidentsAsNeeded() {
        val residents = listOf(ResidentModel("TTS", 80 * mib), ResidentModel("IMAGE", 1200 * mib), ResidentModel("TEXT", 1500 * mib))
        // permissible 2.4 GB; need 3 GB -> TTS (2.48) not enough, + IMAGE (3.65) fits; TEXT stays.
        val plan = LoadPlanner.plan(peakOf(3 * gib), MemoryBudget(4 * gib, 8 * gib, false), residents)
        assertTrue(plan is LoadPlan.Stage)
        assertEquals(listOf("TTS", "IMAGE"), (plan as LoadPlan.Stage).evict.map { it.kind })
    }

    @Test
    fun refusesWhenNothingCanMakeRoom() {
        val plan = LoadPlanner.plan(peakOf(5 * gib), MemoryBudget(4 * gib, 8 * gib, false), listOf(ResidentModel("TTS", 80 * mib)))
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
        // 2 GB device: 20% = 410 MB < 600 MB floor; avail 1 GB -> permissible ~424 MB.
        assertTrue(LoadPlanner.plan(peakOf(400 * mib), MemoryBudget(1 * gib, 2 * gib, false), emptyList()) is LoadPlan.Load)
        assertTrue(LoadPlanner.plan(peakOf(500 * mib), MemoryBudget(1 * gib, 2 * gib, false), emptyList()) is LoadPlan.Refuse)
    }

    @Test
    fun noReadingNeverRefuses() {
        assertTrue(LoadPlanner.plan(peakOf(50 * gib), MemoryBudget(0, 0, false), emptyList()) is LoadPlan.Load)
    }
}