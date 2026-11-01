package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkInstallCheck
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkInstallCheckTest {
    private val qwen = BenchmarkCandidate(PlaygroundModel(id = "qwen", displayName = "Qwen", modality = Modality.TEXT_LLM, format = "GGUF"))
    private val gemma = BenchmarkCandidate(PlaygroundModel(id = "gemma", displayName = "Gemma", modality = Modality.TEXT_LLM, format = "LiteRT"))
    private val platformTts = BenchmarkCandidate(
        PlaygroundModel(id = "platform-text-to-speech", displayName = "Android TTS", modality = Modality.TTS, format = "PLATFORM"),
    )

    @Test
    fun installedModelRuns() {
        assertNull(BenchmarkInstallCheck.skipResult(qwen, BenchmarkTask.TEXT, setOf("qwen"), null))
        assertNull(BenchmarkInstallCheck.skipResult(platformTts, BenchmarkTask.TTS, emptySet(), null))
    }

    @Test
    fun missingModelIsSkippedAndKeepsPreviousResultsUntouched() {
        val old = BenchmarkCandidateResult(
            candidate = qwen,
            turns = listOf(TurnResult(prompt = "a", response = "x", ttftMs = 120L, peakRssKb = 4096L)),
            totalTokens = 7,
            totalDurationMs = 900L,
            isFinished = true,
        )
        val skipped = BenchmarkInstallCheck.skipResult(qwen, BenchmarkTask.TEXT, setOf("gemma"), old)!!
        assertEquals(BenchmarkInstallCheck.SKIPPED_NOT_INSTALLED, skipped.skippedReason)
        assertEquals(old.copy(skippedReason = BenchmarkInstallCheck.SKIPPED_NOT_INSTALLED), skipped)
    }

    @Test
    fun missingModelWithoutHistoryShowsSkippedEntry() {
        val skipped = BenchmarkInstallCheck.skipResult(gemma, BenchmarkTask.TEXT, emptySet(), null)!!
        assertEquals("Skipped: not installed", skipped.skippedReason)
        assertTrue(skipped.isFinished && skipped.turns.isEmpty())
    }

    @Test
    fun rerunAllKeepsExistingResultsAndDropsUnselected() {
        val old = mapOf(
            qwen.uniqueKey to BenchmarkCandidateResult(candidate = qwen, isFinished = true, totalTokens = 5),
            "removed" to BenchmarkCandidateResult(candidate = gemma, isFinished = true),
        )
        val kept = BenchmarkInstallCheck.resultsForRerun(old, setOf(qwen.uniqueKey, gemma.uniqueKey))
        assertEquals(setOf(qwen.uniqueKey), kept.keys)
        assertEquals(old[qwen.uniqueKey], kept[qwen.uniqueKey])
    }
}
