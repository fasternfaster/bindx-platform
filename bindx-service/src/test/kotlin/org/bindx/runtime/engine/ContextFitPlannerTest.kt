package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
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
        val residents = listOf(ResidentModel("TTS", 80 * mib), ResidentModel("TEXT", 600 * mib))
        val fit = ContextFitPlanner.plan(PeakResourceInput(469 * mib, LoadAccelerator.CPU, nCtx = 4096), small, residents)
        assertTrue(fit.plan is LoadPlan.Stage)
        assertEquals(4096, fit.nCtx)
    }

    @Test
    fun shrinksContextOnlyAsFarAsNeeded() {
        // 3 GB emulator: permissible 532 MB; fixed (weights+workspace) ~580 MB for 469 MB weights -> no fit at all.
        // Use a smaller model so some context fits: 300 MB weights, fixed ~394 MB, room ~138 MB.
        val input = PeakResourceInput(300 * mib, LoadAccelerator.CPU, nCtx = 32768)
        val fit = ContextFitPlanner.plan(input, small, emptyList())
        assertTrue(fit.plan is LoadPlan.Load)
        assertTrue(fit.nCtx in 512 until 32768)
        val peak = PeakResourcePredictor.estimate(input.copy(nCtx = fit.nCtx)).totalBytes
        val permissible = small.availMemBytes - ModalityResidencyPolicy.targetHeadroom(small.totalMemBytes)
        assertTrue(peak <= permissible)
        val onePlus = PeakResourcePredictor.estimate(input.copy(nCtx = fit.nCtx + 1)).totalBytes
        assertTrue(onePlus > permissible)
    }

    @Test
    fun refusesBelowMinimumContext() {
        val fit = ContextFitPlanner.plan(PeakResourceInput(469 * mib, LoadAccelerator.CPU, nCtx = 4096), small, emptyList())
        assertTrue(fit.plan is LoadPlan.Refuse)
        assertTrue(fit.plan.reason.contains("512"))
    }
}