package org.bindx.manager.ui.components.playground

/**
 * Run Selected: each entry's [check] marks it to run. Entries are ticked unless their key is in the unticked set,
 * so new entries start ticked. Only ticked, installed entries run; every other entry keeps its results.
 */
object BenchmarkRunSelection {
    fun isTicked(candidate: BenchmarkCandidate, untickedKeys: Set<String>): Boolean = candidate.uniqueKey !in untickedKeys

    fun toggle(untickedKeys: Set<String>, candidate: BenchmarkCandidate): Set<String> =
        if (candidate.uniqueKey in untickedKeys) untickedKeys - candidate.uniqueKey else untickedKeys + candidate.uniqueKey

    /** Entries Run Selected runs, in list order: ticked and installed. */
    fun toRun(candidates: Collection<BenchmarkCandidate>, untickedKeys: Set<String>): List<BenchmarkCandidate> =
        candidates.filter { isTicked(it, untickedKeys) && it.isModelAvailable }

    /** Unticked keys worth saving: only entries still in the benchmark. */
    fun saved(untickedKeys: Set<String>, candidates: Collection<BenchmarkCandidate>): List<String> =
        candidates.map { it.uniqueKey }.filter { it in untickedKeys }

    /** A finished attempt leaves that model unticked, so the next Run Selected skips it until the user ticks it. */
    fun untickFinished(untickedKeys: Set<String>, key: String): Set<String> = untickedKeys + key

    /** Maps a runner index (into [runList]) to the index in the full candidate list shown on the results page. */
    fun displayIndex(all: List<BenchmarkCandidate>, runList: List<BenchmarkCandidate>, runIndex: Int): Int {
        val key = runList.getOrNull(runIndex)?.uniqueKey ?: return -1
        return all.indexOfFirst { it.uniqueKey == key }
    }
}
