package org.bindx.manager.ui.components.playground

/**
 * Re-run Selected: the user ticks a subset of candidates. Only those run and get their results
 * replaced; every other candidate keeps its results. Not-installed models cannot be ticked.
 */
object BenchmarkRerunSelection {
    const val NOT_INSTALLED = "not installed"

    /** Why [candidate] cannot be ticked, or null when it can. */
    fun disabledReason(candidate: BenchmarkCandidate): String? =
        if (candidate.isModelAvailable) null else NOT_INSTALLED

    fun isSelectable(candidate: BenchmarkCandidate): Boolean = disabledReason(candidate) == null

    /** Candidates to run, in list order: ticked and selectable only. */
    fun toRun(candidates: List<BenchmarkCandidate>, chosenKeys: Set<String>): List<BenchmarkCandidate> =
        candidates.filter { it.uniqueKey in chosenKeys && isSelectable(it) }

    /** Toggle [key]; a not-installed candidate is never added. */
    fun toggle(chosenKeys: Set<String>, candidate: BenchmarkCandidate): Set<String> = when {
        candidate.uniqueKey in chosenKeys -> chosenKeys - candidate.uniqueKey
        isSelectable(candidate) -> chosenKeys + candidate.uniqueKey
        else -> chosenKeys
    }

    /** Maps a runner index (into [runList]) to the index in the full candidate list shown on the results page. */
    fun displayIndex(all: List<BenchmarkCandidate>, runList: List<BenchmarkCandidate>, runIndex: Int): Int {
        val key = runList.getOrNull(runIndex)?.uniqueKey ?: return -1
        return all.indexOfFirst { it.uniqueKey == key }
    }
}
