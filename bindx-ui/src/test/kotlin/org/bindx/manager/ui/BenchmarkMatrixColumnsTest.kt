package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkMatrixColumns
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.components.playground.generateMarkdownSummary
import org.bindx.manager.ui.components.playground.matrixColumnsFor
import org.bindx.manager.ui.components.playground.sortMatrixRows
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkMatrixColumnsTest {
    private fun run(id: String, vararg peaks: Double?) = BenchmarkCandidateResult(
        BenchmarkCandidate(PlaygroundModel(id = id, displayName = id, modality = Modality.TEXT_LLM, format = "GGUF")),
        turns = peaks.map { TurnResult(prompt = "p", response = "r", peakTokPerSec = it) },
        isFinished = true,
    )

    @Test
    fun peakTpsColumnIsRunMaxAndSortsUnknownLast() {
        val a = run("a", 30.0, 42.5)
        val b = run("b", 50.0)
        val none = run("none", null)
        val peak = matrixColumnsFor(listOf(a, b, none), 2, false, false).first { it.id == "peaktps" }
        assertEquals("42.5", peak.text(a))
        assertEquals("---", peak.text(none))
        assertEquals(listOf("b", "a", "none"), sortMatrixRows(listOf(none, a, b), false, peak.sortValue).map { it.candidate.model.id })
    }

    @Test
    fun hidingGroupsPerTurnColumnsAndModelStaysVisible() {
        val cols = matrixColumnsFor(listOf(run("a", 1.0, 2.0)), 2, false, false)
        val groups = BenchmarkMatrixColumns.groups(cols).map { it.first }
        assertFalse("model" in groups)
        assertEquals(1, groups.count { it == "prefill" })
        val visible = BenchmarkMatrixColumns.visible(cols, setOf("prefill", "model", "thermal")).map { it.id }
        assertTrue("model" in visible)
        assertFalse(visible.any { it.startsWith("prefill") } || "thermal" in visible)
        assertTrue("gen0" in visible && "gen1" in visible)
        assertEquals(setOf("x"), BenchmarkMatrixColumns.toggle(setOf("x"), "model"))
        assertEquals(setOf("x", "avg"), BenchmarkMatrixColumns.toggle(setOf("x"), "avg"))
        assertEquals(emptySet<String>(), BenchmarkMatrixColumns.toggle(setOf("avg"), "avg"))
    }

    @Test
    fun defaultVisibleSetFitsLandscapeAndKeepsKeyColumns() {
        val cols = matrixColumnsFor(listOf(run("a", 1.0)), 1, false, false)
        val visible = BenchmarkMatrixColumns.visible(cols, BenchmarkMatrixColumns.DEFAULT_HIDDEN)
        val ids = visible.map { it.id }
        assertTrue(ids.containsAll(listOf("model", "avg", "peaktps", "thermal", "total", "ttft0")))
        assertEquals("TTFT", BenchmarkMatrixColumns.groups(cols).first { it.first == "ttft" }.second)
        val widthDp = visible.sumOf { it.width.value.toDouble() }
        assertTrue("default width $widthDp dp", widthDp <= 820.0)
    }

    @Test
    fun copyMarkdownExportsVisibleColumnsOnly() {
        val results = listOf(run("a", 40.0))
        val all = generateMarkdownSummary(results, listOf("p"), false)
        val trimmed = generateMarkdownSummary(results, listOf("p"), false, hiddenColumns = setOf("peaktps", "thermal"))
        assertTrue(all.contains("Peak t/s") && all.contains("Thermal"))
        assertFalse(trimmed.contains("Peak t/s") || trimmed.contains("| Thermal"))
        assertTrue(trimmed.contains("Avg t/s"))
    }
}
