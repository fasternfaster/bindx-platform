package org.bindx.manager.ui.components.playground

import org.bindx.manager.ui.model.PlaygroundModel

/**
 * Before each candidate runs, the benchmark asks the runtime which models are installed.
 * A missing model is skipped, never substituted; its previous results stay untouched.
 */
object BenchmarkInstallCheck {
    const val SKIPPED_NOT_INSTALLED = "Skipped: not installed"

    /** Platform engines (Android STT / TTS) are part of the OS, not runtime installs. */
    fun isInstalled(model: PlaygroundModel, installedIds: Set<String>): Boolean =
        model.format.equals("PLATFORM", ignoreCase = true) || model.id in installedIds

    /**
     * Null when [candidate] is installed and should run. Otherwise the result to show:
     * [previous] unchanged except for the skip note, or an empty skipped entry when there is none.
     */
    fun skipResult(
        candidate: BenchmarkCandidate,
        task: BenchmarkTask,
        installedIds: Set<String>,
        previous: BenchmarkCandidateResult?,
    ): BenchmarkCandidateResult? {
        if (isInstalled(candidate.model, installedIds)) return null
        return previous?.copy(skippedReason = SKIPPED_NOT_INSTALLED, isRunning = false)
            ?: BenchmarkCandidateResult(candidate = candidate, task = task, isFinished = true, skippedReason = SKIPPED_NOT_INSTALLED)
    }

    /**
     * Re-run All starts from the current results instead of clearing them: candidates that run are
     * replaced as each one starts; skipped or unavailable ones keep their data. Unselected entries are dropped.
     */
    fun resultsForRerun(
        results: Map<String, BenchmarkCandidateResult>,
        selectedKeys: Set<String>,
    ): Map<String, BenchmarkCandidateResult> = results.filterKeys { it in selectedKeys }
}
