package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkEntries
import org.bindx.manager.ui.components.playground.SavedBenchmarkConfig
import org.bindx.manager.ui.components.playground.SavedCandidateResultData
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkEntriesTest {
    private val m = PlaygroundModel(id = "m", displayName = "M", modality = Modality.TEXT_LLM, format = "LiteRT")
    private val tts = PlaygroundModel(id = "t", displayName = "T", modality = Modality.TTS, format = "ONNX")
    private val gpu = BenchmarkCandidate(m, acceleration = "GPU")
    private val cpu = BenchmarkCandidate(m, acceleration = "CPU")
    private val npu = BenchmarkCandidate(m, acceleration = "NPU")
    private val voiceA = BenchmarkCandidate(tts, voiceId = "A")
    private val voiceB = BenchmarkCandidate(tts, voiceId = "B")

    private fun keys(l: List<BenchmarkCandidate>) = l.map { it.uniqueKey }

    @Test
    fun changeWithoutResultsEditsInPlace() {
        assertEquals(keys(listOf(npu, cpu)), keys(BenchmarkEntries.change(listOf(gpu, cpu), gpu, npu, emptySet())))
        assertEquals(keys(listOf(voiceB)), keys(BenchmarkEntries.change(listOf(voiceA), voiceA, voiceB, emptySet())))
        // Target combo already listed: the edited entry merges into it.
        assertEquals(keys(listOf(cpu)), keys(BenchmarkEntries.change(listOf(gpu, cpu), gpu, cpu, emptySet())))
    }

    @Test
    fun changeWithResultsKeepsTheOldEntryAndAddsTheNewComboAfterIt() {
        val done = setOf(gpu.uniqueKey, voiceA.uniqueKey)
        assertEquals(keys(listOf(gpu, npu, cpu)), keys(BenchmarkEntries.change(listOf(gpu, cpu), gpu, npu, done)))
        assertEquals(keys(listOf(voiceA, voiceB)), keys(BenchmarkEntries.change(listOf(voiceA), voiceA, voiceB, done)))
        assertEquals(keys(listOf(gpu, cpu)), keys(BenchmarkEntries.change(listOf(gpu, cpu), gpu, cpu, done)))
    }

    @Test
    fun removalConfirmsOnlyWhenResultsWouldBeDeleted() {
        val res = mapOf(
            gpu.uniqueKey to BenchmarkCandidateResult(candidate = gpu, isFinished = true),
            cpu.uniqueKey to BenchmarkCandidateResult(candidate = cpu, isFinished = false),
        )
        val done = BenchmarkEntries.resultKeys(res)
        assertEquals(setOf(gpu.uniqueKey), done)
        val both = BenchmarkEntries.removal(listOf(gpu, cpu), done)
        assertTrue(both.needsConfirm)
        assertEquals("Deletes 2 entries and 1 result.", both.message)
        assertFalse(BenchmarkEntries.removal(listOf(cpu), done).needsConfirm)
        assertEquals(1, BenchmarkEntries.completedCount(listOf(gpu, cpu, npu), res))
    }

    @Test
    fun savedResultCountIgnoresNeverRunPlaceholders() {
        val cfg = SavedBenchmarkConfig(
            name = "x",
            savedResults = listOf(
                SavedCandidateResultData(candidateKey = "a", displayLabel = "a", isFinished = false),
                SavedCandidateResultData(candidateKey = "b", displayLabel = "b", isFinished = true),
                SavedCandidateResultData(candidateKey = "c", displayLabel = "c", isFinished = false, errorMessage = "boom"),
            ),
        )
        assertEquals(2, BenchmarkEntries.savedResultCount(cfg))
        assertEquals(0, BenchmarkEntries.savedResultCount(SavedBenchmarkConfig(name = "y")))
    }
}
