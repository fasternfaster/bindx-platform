package org.bindx.manager.ui.components.playground

/**
 * Run controls shared by every benchmark task (Text, TTS, STT): one state, one button block.
 * Only the turn inputs differ per task (prompts vs. clips); the controls and their rules do not.
 */
internal data class BenchmarkRunControlsState(
    /** Installed selected candidates (not-installed ones are skipped and keep their old data). */
    val runnable: List<BenchmarkCandidate>,
    /** Installed selected candidates without a result yet ("Run Added Models"). */
    val unexecuted: List<BenchmarkCandidate>,
    /** What the main Run button runs: not-yet-run candidates first, otherwise all runnable. */
    val target: List<BenchmarkCandidate>,
    val runEnabled: Boolean,
    val runLabel: String,
    val showRerunAll: Boolean,
    val rerunAllEnabled: Boolean,
    val showRerunSelected: Boolean,
    val rerunSelectedEnabled: Boolean,
    val showViewResults: Boolean,
) {
    /** Control names, for checking that every task exposes the same set. */
    val controls: List<String>
        get() = listOfNotNull(
            "Run",
            "View Results".takeIf { showViewResults },
            "Re-run All".takeIf { showRerunAll },
            "Re-run Selected".takeIf { showRerunSelected },
        )
}

internal object BenchmarkRunControls {
    /** Turn inputs present: STT needs at least one clip; Text/TTS need every prompt filled. */
    fun inputsReady(task: BenchmarkTask, prompts: List<String>, clipCount: Int): Boolean =
        if (task == BenchmarkTask.STT) clipCount > 0 else prompts.isNotEmpty() && prompts.all { it.isNotBlank() }

    fun state(
        selected: Collection<BenchmarkCandidate>,
        resultKeys: Set<String>,
        inputsReady: Boolean,
        running: Boolean,
    ): BenchmarkRunControlsState {
        val runnable = selected.filter { it.isModelAvailable }
        val unexecuted = runnable.filter { it.uniqueKey !in resultKeys }
        val hasResults = resultKeys.isNotEmpty()
        val label = when {
            hasResults && unexecuted.isNotEmpty() -> "Run Added Models (${unexecuted.size})"
            runnable.isEmpty() && selected.isNotEmpty() -> "Models Unavailable to Re-run"
            else -> "Run Benchmark (${runnable.size} Models)"
        }
        return BenchmarkRunControlsState(
            runnable = runnable,
            unexecuted = unexecuted,
            target = unexecuted.ifEmpty { runnable },
            runEnabled = !running && runnable.isNotEmpty() && inputsReady,
            runLabel = label,
            showRerunAll = hasResults,
            rerunAllEnabled = !running && runnable.isNotEmpty() && inputsReady,
            showRerunSelected = hasResults,
            rerunSelectedEnabled = !running && runnable.isNotEmpty() && inputsReady,
            showViewResults = hasResults,
        )
    }
}
