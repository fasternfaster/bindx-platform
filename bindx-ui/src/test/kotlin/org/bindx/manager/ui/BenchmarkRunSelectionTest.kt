package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkInstallCheck
import org.bindx.manager.ui.components.playground.BenchmarkRunSelection
import org.bindx.manager.ui.components.playground.SavedBenchmarkConfig
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkRunSelectionTest {
    private fun cand(id: String, available: Boolean = true) =
        BenchmarkCandidate(PlaygroundModel(id = id, displayName = id, modality = Modality.TEXT_LLM, format = "GGUF"), isModelAvailable = available)

    private val qwen = cand("qwen")
    private val gemma = cand("gemma")
    private val deleted = cand("deleted", available = false)
    private val all = listOf(qwen, gemma, deleted)

    @Test
    fun newEntriesStartTickedAndToggleFlips() {
        assertTrue(BenchmarkRunSelection.isTicked(qwen, emptySet()))
        val unticked = BenchmarkRunSelection.toggle(emptySet(), qwen)
        assertFalse(BenchmarkRunSelection.isTicked(qwen, unticked))
        assertEquals(emptySet<String>(), BenchmarkRunSelection.toggle(unticked, qwen))
    }

    @Test
    fun runSelectedRunsExactlyTheTickedInstalledEntries() {
        assertEquals(listOf(qwen, gemma), BenchmarkRunSelection.toRun(all, emptySet()))
        assertEquals(listOf(gemma), BenchmarkRunSelection.toRun(all, setOf("qwen")))
    }

    @Test
    fun othersKeepTheirResults() {
        val old = all.associate { it.uniqueKey to BenchmarkCandidateResult(candidate = it, totalTokens = 1, isFinished = true) }
        var results = BenchmarkInstallCheck.resultsForRerun(old, all.map { it.uniqueKey }.toSet())
        // Runner replaces only what it runs.
        BenchmarkRunSelection.toRun(all, setOf("qwen")).forEach { c ->
            results = results + (c.uniqueKey to BenchmarkCandidateResult(candidate = c, totalTokens = 99, isFinished = true))
        }
        assertEquals(99, results.getValue("gemma").totalTokens)
        assertSame(old.getValue("qwen"), results.getValue("qwen"))
        assertSame(old.getValue("deleted"), results.getValue("deleted"))
    }

    @Test
    fun ticksAreSavedWithTheBenchmark() {
        // Keys of removed entries are not saved.
        val saved = BenchmarkRunSelection.saved(setOf("gemma", "gone"), all)
        assertEquals(listOf("gemma"), saved)
        val cfg = SavedBenchmarkConfig(name = "b", candidateKeys = all.map { it.uniqueKey }, untickedKeys = saved)
        assertEquals(listOf("gemma"), SavedBenchmarkConfig.fromJson(cfg.toJson()).untickedKeys)
        // Older saves have no ticks: everything is ticked.
        val legacy = cfg.toJson().apply { remove("untickedKeys") }
        assertEquals(emptyList<String>(), SavedBenchmarkConfig.fromJson(legacy).untickedKeys)
    }

    @Test
    fun aFinishedRunUnticksThatModel() {
        val after = BenchmarkRunSelection.untickFinished(emptySet(), gemma.uniqueKey)
        assertEquals(setOf("gemma"), after)
        assertFalse(BenchmarkRunSelection.isTicked(gemma, after))
        assertEquals(setOf("gemma"), BenchmarkRunSelection.untickFinished(after, gemma.uniqueKey))
    }

    @Test
    fun runIndexMapsToResultsPageIndex() {
        val runList = listOf(gemma)
        assertEquals(1, BenchmarkRunSelection.displayIndex(all, runList, 0))
        assertEquals(-1, BenchmarkRunSelection.displayIndex(all, runList, -1))
    }
}
