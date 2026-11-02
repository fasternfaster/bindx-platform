package org.bindx.manager.ui.components.playground

/**
 * Benchmark entry rules (Sprint 25 Task 12, batch 6): removing entries that have results asks first; a voice or accel
 * change on an entry with results keeps that entry and its results and adds the new combo as its own entry; without
 * results the entry changes in place.
 */
internal object BenchmarkEntries {
    /** Keys that hold a result worth keeping (finished, or at least one turn). */
    fun resultKeys(results: Map<String, BenchmarkCandidateResult>): Set<String> =
        results.filterValues { it.isFinished || it.turns.isNotEmpty() }.keys

    /** What removing [entries] deletes. */
    data class Removal(val entries: List<BenchmarkCandidate>, val withResults: Int) {
        val needsConfirm: Boolean get() = withResults > 0
        val message: String get() =
            "Deletes ${plural(entries.size, "entry", "entries")} and ${plural(withResults, "result", "results")}."
    }

    fun removal(entries: List<BenchmarkCandidate>, resultKeys: Set<String>): Removal =
        Removal(entries, entries.count { it.uniqueKey in resultKeys })

    /**
     * [old] becomes [updated] (new voice or accel). With results, [old] stays and [updated] is added right after it
     * (kept if already there); without results, [old] is replaced in place (or dropped when [updated] already exists).
     */
    fun change(
        selected: List<BenchmarkCandidate>,
        old: BenchmarkCandidate,
        updated: BenchmarkCandidate,
        resultKeys: Set<String>,
    ): List<BenchmarkCandidate> {
        if (updated.uniqueKey == old.uniqueKey) return selected
        val idx = selected.indexOfFirst { it.uniqueKey == old.uniqueKey }
        require(idx >= 0) { "Entry ${old.uniqueKey} is not in the benchmark" }
        val exists = selected.any { it.uniqueKey == updated.uniqueKey }
        return if (old.uniqueKey in resultKeys) {
            if (exists) selected else selected.toMutableList().also { it.add(idx + 1, updated) }
        } else {
            if (exists) selected.filterIndexed { i, _ -> i != idx } else selected.toMutableList().also { it[idx] = updated }
        }
    }

    /** Completed results among the selected entries ("View Results (N)"). */
    fun completedCount(selected: Collection<BenchmarkCandidate>, results: Map<String, BenchmarkCandidateResult>): Int =
        selected.count { results[it.uniqueKey]?.isFinished == true }

    /** Results a saved benchmark holds; never-run placeholders do not count. */
    fun savedResultCount(config: SavedBenchmarkConfig): Int =
        config.savedResults.count { it.turns.isNotEmpty() || it.isFinished || it.errorMessage != null }

    private fun plural(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
}
