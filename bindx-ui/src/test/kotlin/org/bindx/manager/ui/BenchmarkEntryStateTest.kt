package org.bindx.manager.ui.components.playground

import org.bindx.core.Modality
import org.bindx.manager.ui.components.ModelChromeStatus
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Test

class BenchmarkEntryStateTest {
    private fun cand(id: String, available: Boolean = true, accel: String? = null) =
        BenchmarkCandidate(PlaygroundModel(id = id, displayName = id, modality = Modality.TEXT_LLM, format = "GGUF"), isModelAvailable = available, acceleration = accel)

    private fun states(c: BenchmarkCandidate, r: BenchmarkCandidateResult?, run: BenchmarkRunProgress? = null) =
        BenchmarkEntryState.chips(c, r, run).map { it.state }

    private val a = cand("a")
    private val b = cand("b")
    private val c = cand("c")

    @Test
    fun queuedIsPerEntryAndOnlyForTheActiveRun() {
        val run = BenchmarkRunProgress(queue = listOf("a", "c"), currentKey = "a", coolingDown = false, status = ModelChromeStatus.GENERATING)
        assertEquals(listOf(EntryState.GENERATING), states(a, null, run))
        assertEquals(listOf(EntryState.QUEUED), states(c, null, run))
        // Not in this run (unticked): its own last state.
        assertEquals(listOf(EntryState.NOT_RUN), states(b, null, run))
        // Cooling and loading belong to the entry about to run.
        assertEquals(listOf(EntryState.COOLING), states(c, null, run.copy(currentKey = "c", coolingDown = true)))
        assertEquals(listOf(EntryState.LOADING), states(c, null, run.copy(currentKey = "c", status = ModelChromeStatus.LOADING_WEIGHTS)))
        // Before the first entry starts, every entry in the run is queued.
        assertEquals(listOf(EntryState.QUEUED), states(a, null, run.copy(currentKey = null)))
        // Done in this run: back to its result.
        val ok = BenchmarkCandidateResult(candidate = a, isFinished = true)
        assertEquals(listOf(EntryState.OK), states(a, ok, run.copy(currentKey = "c")))
    }

    @Test
    fun outcomesShowOnlyWhatApplies() {
        val turn = TurnResult(prompt = "p", expectedAnswer = "", response = "r")
        assertEquals(listOf(EntryState.OK), states(a, BenchmarkCandidateResult(candidate = a, turns = listOf(turn), isFinished = true)))
        assertEquals(listOf(EntryState.PARTIAL), states(a, BenchmarkCandidateResult(candidate = a, turns = listOf(turn))))
        val failed = BenchmarkEntryState.chips(a, BenchmarkCandidateResult(candidate = a, isFinished = true, errorMessage = "BindX error [404]: model file missing on device"), null)
        assertEquals(listOf(EntryState.FAILED), failed.map { it.state })
        assertEquals(BenchmarkEntryState.ERROR_CHARS + "Failed: ".length, failed[0].text.length)
        val gone = cand("g", available = false)
        assertEquals(listOf(EntryState.NOT_INSTALLED), states(gone, null))
        val skipped = BenchmarkCandidateResult(candidate = gone, turns = listOf(turn), isFinished = true, skippedReason = BenchmarkInstallCheck.SKIPPED_NOT_INSTALLED)
        assertEquals(listOf(EntryState.SKIPPED, EntryState.NOT_INSTALLED), states(gone, skipped))
        // Not installed with results (C11).
        assertEquals(listOf(EntryState.OK, EntryState.NOT_INSTALLED), states(gone, BenchmarkCandidateResult(candidate = gone, turns = listOf(turn), isFinished = true)))
    }

    @Test
    fun throttleSpeedDropAndAccelMismatchAreFlagged() {
        val gpu = cand("x", accel = "GPU")
        val turn = TurnResult(prompt = "p", expectedAnswer = "", response = "r", backend = "CPU", maxThermalStatus = 3, tpsDropRatio = 0.5)
        val chips = BenchmarkEntryState.chips(gpu, BenchmarkCandidateResult(candidate = gpu, turns = listOf(turn), isFinished = true), null)
        assertEquals(listOf(EntryState.OK, EntryState.ACCEL_MISMATCH, EntryState.THROTTLED, EntryState.SPEED_DROP), chips.map { it.state })
        assertEquals("GPU \u2192 CPU", chips[1].text)
        val calm = turn.copy(backend = "GPU", maxThermalStatus = 1, tpsDropRatio = 0.9)
        assertEquals(listOf(EntryState.OK), states(gpu, BenchmarkCandidateResult(candidate = gpu, turns = listOf(calm), isFinished = true)))
    }
}
