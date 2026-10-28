package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextFitPlannerTest {
    private val mib = 1024L * 1024L
    private val gib = 1024L * mib
    private val small = MemoryBudget(availMemBytes = 1132 * mib, totalMemBytes = 3 * gib, lowMemory = false)

    @Test
    fun keepsAskedContextWhenItFits() {
        val fit = ContextFitPlanner.plan(PeakResourceInput(469 * mib, LoadAccelerator.CPU, nCtx = 4096), MemoryBudget(4 * gib, 6 * gib, false), emptyList())
        assertTrue(fit.plan is LoadPlan.Load)
        assertEquals(4096, fit.nCtx)
    }

    @Test
    fun stagesResidentsBeforeCuttingContext() {
        val residents = listOf(ResidentModel("TTS", 80 * mib), ResidentModel("TEXT", 2000 * mib))
        val fit = ContextFitPlanner.plan(PeakResourceInput(469 * mib, LoadAccelerator.CPU, nCtx = 4096), small, residents)
        assertTrue(fit.plan is LoadPlan.Stage)
        assertEquals(4096, fit.nCtx)
    }

    @Test
    fun shrinksContextOnlyAsFarAsNeeded() {
        // lowMemory: cached apps are not assumed free. avail 1132 MB, headroom ~614 MB.
        val pressured = small.copy(lowMemory = true)
        val input = PeakResourceInput(300 * mib, LoadAccelerator.CPU, nCtx = 32768)
        val fit = ContextFitPlanner.plan(input, pressured, emptyList())
        assertTrue(fit.plan is LoadPlan.Load)
        assertTrue(fit.nCtx in 512 until 32768)
        val peak = PeakResourcePredictor.estimate(input.copy(nCtx = fit.nCtx)).totalBytes
        val permissible = pressured.availMemBytes - ModalityResidencyPolicy.targetHeadroom(pressured.totalMemBytes)
        assertTrue(peak <= permissible)
        val onePlus = PeakResourcePredictor.estimate(input.copy(nCtx = fit.nCtx + 1)).totalBytes
        assertTrue(onePlus > permissible)
    }

    @Test
    fun swapPressureDoesNotShrinkALoadThatFitsTotalHeadroom() {
        val tight = MemoryBudget(2 * gib, 8 * gib, false, swapFreeBytes = 1 * gib, swapTotalBytes = 4 * gib)
        val input = PeakResourceInput(1500 * mib, LoadAccelerator.CPU, nCtx = 32768)
        val fit = ContextFitPlanner.plan(input, tight, emptyList())
        assertTrue(fit.plan is LoadPlan.Load)
        assertEquals(32768, fit.nCtx)
    }

    @Test
    fun shrinksContextToTotalHeadroom() {
        val budget = MemoryBudget(2 * gib, 8 * gib, false, swapFreeBytes = 1 * gib, swapTotalBytes = 4 * gib)
        val input = PeakResourceInput(3 * gib, LoadAccelerator.CPU, nCtx = 32768)
        val fit = ContextFitPlanner.plan(input, budget, emptyList())
        assertTrue(fit.plan is LoadPlan.Load)
        assertTrue(fit.nCtx in 512 until 32768)
        val peak = PeakResourcePredictor.estimate(input.copy(nCtx = fit.nCtx)).totalBytes
        val ceiling = budget.commitCeiling(ModalityResidencyPolicy.targetHeadroom(budget.totalMemBytes))
        assertTrue(peak <= ceiling)
    }

    @Test
    fun lmkdDeathDrops2048Tokens() {
        var ctx = 16384
        val walk = mutableListOf<Int>()
        while (ctx > 8192) {
            ctx = ContextFitPlanner.contextAfterLmkdDeath(ctx)!!
            walk += ctx
        }
        assertEquals(listOf(14336, 12288, 10240, 8192), walk)
    }

    @Test
    fun lmkdDeathBelowTheStepUsesThe512Floor() {
        assertEquals(512, ContextFitPlanner.contextAfterLmkdDeath(600))
        assertEquals(512, ContextFitPlanner.contextAfterLmkdDeath(2048))
        assertEquals(512, ContextFitPlanner.contextAfterLmkdDeath(513))
        assertEquals(512, ContextFitPlanner.contextAfterLmkdDeath(2560))
    }

    @Test
    fun lmkdDeathAtTheFloorDoesNotRetry() {
        assertNull(ContextFitPlanner.contextAfterLmkdDeath(512))
        assertNull(ContextFitPlanner.contextAfterLmkdDeath(511))
    }

    @Test
    fun refusesBelowMinimumContext() {
        val pressured = small.copy(lowMemory = true)
        val fit = ContextFitPlanner.plan(PeakResourceInput(469 * mib, LoadAccelerator.CPU, nCtx = 4096), pressured, emptyList())
        assertTrue(fit.plan is LoadPlan.Refuse)
        assertTrue(fit.plan.reason.contains("512"))
    }
}
