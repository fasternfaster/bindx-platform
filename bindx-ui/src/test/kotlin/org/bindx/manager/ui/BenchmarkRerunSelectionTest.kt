package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkInstallCheck
import org.bindx.manager.ui.components.playground.BenchmarkRerunSelection
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class BenchmarkRerunSelectionTest {
    private fun cand(id: String, available: Boolean = true) =
        BenchmarkCandidate(PlaygroundModel(id = id, displayName = id, modality = Modality.TEXT_LLM, format = "GGUF"), isModelAvailable = available)

    private val qwen = cand("qwen")
    private val gemma = cand("gemma")
    private val deleted = cand("deleted", available = false)
    private val all = listOf(qwen, gemma, deleted)

    @Test
    fun notInstalledIsUnselectableWithReason() {
        assertEquals(BenchmarkRerunSelection.NOT_INSTALLED, BenchmarkRerunSelection.disabledReason(deleted))
        assertNull(BenchmarkRerunSelection.disabledReason(qwen))
        assertEquals(emptySet<String>(), BenchmarkRerunSelection.toggle(emptySet(), deleted))
        assertEquals(setOf("qwen"), BenchmarkRerunSelection.toggle(emptySet(), qwen))
        assertEquals(emptySet<String>(), BenchmarkRerunSelection.toggle(setOf("qwen"), qwen))
    }

    @Test
    fun onlyTickedSelectableCandidatesRun() {
        val run = BenchmarkRerunSelection.toRun(all, setOf("gemma", "deleted"))
        assertEquals(listOf(gemma), run)
    }

    @Test
    fun unselectedAndNotInstalledKeepTheirResults() {
        val old = all.associate { it.uniqueKey to BenchmarkCandidateResult(candidate = it, totalTokens = 1, isFinished = true) }
        var results = BenchmarkInstallCheck.resultsForRerun(old, all.map { it.uniqueKey }.toSet())
        // Runner replaces only what it runs.
        BenchmarkRerunSelection.toRun(all, setOf("gemma", "deleted")).forEach { c ->
            results = results + (c.uniqueKey to BenchmarkCandidateResult(candidate = c, totalTokens = 99, isFinished = true))
        }
        assertEquals(99, results.getValue("gemma").totalTokens)
        assertSame(old.getValue("qwen"), results.getValue("qwen"))
        assertSame(old.getValue("deleted"), results.getValue("deleted"))
    }

    @Test
    fun runIndexMapsToResultsPageIndex() {
        val runList = listOf(gemma)
        assertEquals(1, BenchmarkRerunSelection.displayIndex(all, runList, 0))
        assertEquals(-1, BenchmarkRerunSelection.displayIndex(all, runList, -1))
    }
}
