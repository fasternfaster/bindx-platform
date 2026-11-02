package org.bindx.manager.ui.components.playground

import org.bindx.manager.ui.components.ModelChromeStatus

/**
 * States an entry card's third row can show: live run updates and alerts only (Task 12 inventory C1..C15, B6).
 * No OK: 'Results available' on row 2 says that. No metrics.
 */
enum class EntryState { NOT_RUN, QUEUED, COOLING, LOADING, GENERATING, RUNNING, PARTIAL, FAILED, SKIPPED, NOT_INSTALLED, THROTTLED, SPEED_DROP, ACCEL_MISMATCH }

data class EntryStateChip(val state: EntryState, val text: String)

/** The active run: entry keys in run order, the one running now, and what it is doing. */
data class BenchmarkRunProgress(
    val queue: List<String>,
    val currentKey: String?,
    val coolingDown: Boolean,
    val status: ModelChromeStatus?,
)

object BenchmarkEntryState {
    const val ERROR_CHARS = 28
    private val LOADING = setOf(ModelChromeStatus.LOADING_WEIGHTS, ModelChromeStatus.COMPILING_SHADERS, ModelChromeStatus.WARMING_UP, ModelChromeStatus.UNLOADING, ModelChromeStatus.SWAPPING)

    /** Only the states that apply, in row order. A live run state replaces the last result's states. */
    fun chips(cand: BenchmarkCandidate, result: BenchmarkCandidateResult?, run: BenchmarkRunProgress?): List<EntryStateChip> {
        val out = mutableListOf<EntryStateChip>()
        val live = live(cand.uniqueKey, run)
        if (live != null) {
            out += live
        } else {
            outcome(cand, result)?.let { out += it }
            if (result != null && result.skippedReason == null) {
                if (BenchmarkAcceleration.isMismatch(result)) out += EntryStateChip(EntryState.ACCEL_MISMATCH, BenchmarkAcceleration.cellText(result))
                if (BenchmarkThrottle.isThrottled(BenchmarkThrottle.maxStatus(result))) out += EntryStateChip(EntryState.THROTTLED, "Throttled")
                if (BenchmarkThrottle.isTpsDrop(BenchmarkThrottle.minTpsRatio(result))) out += EntryStateChip(EntryState.SPEED_DROP, "Speed drop")
            }
        }
        if (!cand.isModelAvailable) out += EntryStateChip(EntryState.NOT_INSTALLED, "Not installed")
        return out
    }

    /** Queued (after the running entry), or the running entry's step; null when not part of the active run or done. */
    private fun live(key: String, run: BenchmarkRunProgress?): EntryStateChip? {
        run ?: return null
        val pos = run.queue.indexOf(key)
        if (pos < 0) return null
        val current = run.currentKey?.let { run.queue.indexOf(it) } ?: -1
        return when {
            pos > current -> EntryStateChip(EntryState.QUEUED, "Queued")
            pos < current -> null
            run.coolingDown -> EntryStateChip(EntryState.COOLING, "Cooling")
            run.status in LOADING -> EntryStateChip(EntryState.LOADING, "Loading")
            run.status == ModelChromeStatus.GENERATING -> EntryStateChip(EntryState.GENERATING, "Generating")
            else -> EntryStateChip(EntryState.RUNNING, "Running")
        }
    }

    private fun outcome(cand: BenchmarkCandidate, r: BenchmarkCandidateResult?): EntryStateChip? {
        val msg = r?.let { BenchmarkErrors.message(it) }
        return when {
            r?.skippedReason != null -> EntryStateChip(EntryState.SKIPPED, "Skipped: not installed")
            msg != null -> EntryStateChip(EntryState.FAILED, "Failed: " + BenchmarkErrors.shorten(msg, ERROR_CHARS))
            r != null && r.isFinished -> null
            r != null && r.turns.isNotEmpty() -> EntryStateChip(EntryState.PARTIAL, "Partial")
            // Not installed and never run: the Not installed chip says it all.
            cand.isModelAvailable -> EntryStateChip(EntryState.NOT_RUN, "Not run")
            else -> null
        }
    }
}
