package org.bindx.manager.ui.components.playground

/**
 * Run controls shared by every benchmark task (Text, TTS, STT): one state, one button block.
 * Only the turn inputs differ per task (prompts vs. clips); the controls and their rules do not.
 */
internal data class BenchmarkRunControlsState(
    /** Installed entries; Re-run All is enabled only when there is at least one. */
    val runnable: List<BenchmarkCandidate>,
    /** Every entry, ticked or not (Re-run All). Not-installed ones are marked "Skipped: not installed" in the run and keep their old data. */
    val rerunAll: List<BenchmarkCandidate>,
    /** Ticked, installed entries (Run Selected). */
    val runSelected: List<BenchmarkCandidate>,
    val runSelectedEnabled: Boolean,
    val runSelectedLabel: String,
    val showRerunAll: Boolean,
    val rerunAllEnabled: Boolean,
    val showViewResults: Boolean,
) {
    /** Control names, for checking that every task exposes the same set. */
    val controls: List<String>
        get() = listOfNotNull(
            "Run Selected",
            "View Results".takeIf { showViewResults },
            "Re-run All".takeIf { showRerunAll },
        )
}

internal object BenchmarkRunControls {
    /** Turn inputs present: STT needs at least one clip; Text/TTS need every prompt filled. */
    fun inputsReady(task: BenchmarkTask, prompts: List<String>, clipCount: Int): Boolean =
        if (task == BenchmarkTask.STT) clipCount > 0 else prompts.isNotEmpty() && prompts.all { it.isNotBlank() }

    fun state(
        selected: Collection<BenchmarkCandidate>,
        untickedKeys: Set<String>,
        resultKeys: Set<String>,
        inputsReady: Boolean,
        running: Boolean,
    ): BenchmarkRunControlsState {
        val runnable = selected.filter { it.isModelAvailable }
        val ticked = BenchmarkRunSelection.toRun(selected, untickedKeys)
        val hasResults = resultKeys.isNotEmpty()
        return BenchmarkRunControlsState(
            runnable = runnable,
            rerunAll = selected.toList(),
            runSelected = ticked,
            runSelectedEnabled = !running && ticked.isNotEmpty() && inputsReady,
            runSelectedLabel = "Run Selected (${ticked.size})",
            showRerunAll = hasResults,
            rerunAllEnabled = !running && runnable.isNotEmpty() && inputsReady,
            showViewResults = hasResults,
        )
    }
}
