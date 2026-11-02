package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkErrors
import org.bindx.manager.ui.components.playground.BenchmarkResultCodec
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.SavedTurnResultData
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.components.playground.matrixColumnsFor
import org.bindx.manager.ui.components.playground.sortMatrixRows
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkErrorsTest {
    private fun cand(id: String, modality: String = Modality.TEXT_LLM) =
        BenchmarkCandidate(PlaygroundModel(id = id, displayName = id, modality = modality, format = "GGUF"))

    private val ok = BenchmarkCandidateResult(cand("ok"), turns = listOf(TurnResult(prompt = "p", response = "r")), isFinished = true)
    private val turnFailed = BenchmarkCandidateResult(
        cand("accel"),
        turns = listOf(TurnResult(prompt = "p", response = "", error = "NPU is not available for this model.")),
        isFinished = true,
    )
    private val runFailed = BenchmarkCandidateResult(
        cand("voice", Modality.TTS), task = BenchmarkTask.TTS,
        errorMessage = "Voice 'piper-lessac' is not installed.", isFinished = true,
    )

    @Test
    fun messageComesFromCandidateOrFirstFailedTurn() {
        assertNull(BenchmarkErrors.message(ok))
        assertEquals("NPU is not available for this model.", BenchmarkErrors.message(turnFailed))
        assertEquals("Voice 'piper-lessac' is not installed.", BenchmarkErrors.message(runFailed))
    }

    @Test
    fun statusTextIsErrorSkippedOrOk() {
        assertEquals("OK", BenchmarkErrors.statusText(ok))
        assertEquals("Error: Voice 'piper-lessac' is not installed.", BenchmarkErrors.statusText(runFailed))
        assertEquals("Skipped", BenchmarkErrors.statusText(ok.copy(skippedReason = "Skipped: not installed")))
        val long = BenchmarkErrors.statusText(ok.copy(errorMessage = "x".repeat(100) + "\n| y"))
        assertTrue(long.endsWith("\u2026"))
        assertFalse(long.contains("|"))
        assertFalse(long.contains("\n"))
    }

    @Test
    fun matrixShowsStatusColumnOnlyWhenARowHasAnIssue() {
        assertFalse("status" in matrixColumnsFor(listOf(ok), 1, false, false).map { it.id })
        val cols = matrixColumnsFor(listOf(ok, turnFailed, runFailed), 1, false, false)
        val status = cols.first { it.id == "status" }
        assertEquals(listOf("OK", "Error: NPU is not available for this model.", "Error: Voice 'piper-lessac' is not installed."), listOf(ok, turnFailed, runFailed).map(status.text))
        // Copy MD uses the same columns, so the error row text is in the markdown too.
        val sorted = sortMatrixRows(listOf(ok, turnFailed, runFailed), ascending = true, key = status.sortValue)
        assertEquals(listOf(turnFailed, runFailed, ok), sorted)
    }

    @Test
    fun turnErrorSurvivesSaveAndLoad() {
        val saved = BenchmarkResultCodec.toSaved(turnFailed.turns.first())
        val back = BenchmarkResultCodec.toTurn(SavedTurnResultData.fromJson(saved.toJson()))
        assertEquals("NPU is not available for this model.", back.error)
        assertNull(BenchmarkResultCodec.toTurn(SavedTurnResultData.fromJson(BenchmarkResultCodec.toSaved(ok.turns.first()).toJson())).error)
    }
}
