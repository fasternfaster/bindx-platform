package org.bindx.manager.ui.components.playground

/**
 * Opening another benchmark drops whatever is only in memory. Offer to save when a run is still going,
 * or when the open results are not already stored on this benchmark's slot.
 */
internal object BenchmarkSwitch {
    fun needsOffer(running: Boolean, current: SavedBenchmarkConfig, stored: SavedBenchmarkConfig?): Boolean {
        if (running) return true
        if (BenchmarkEntries.savedResultCount(current) == 0) return false
        if (stored == null) return true
        return signature(current) != signature(stored)
    }

    private fun signature(config: SavedBenchmarkConfig): List<String> =
        config.savedResults.map { result ->
            val turns = result.turns.joinToString(",") { turn ->
                "${turn.durationMs}:${turn.audioPath}:${turn.error}:${turn.response}"
            }
            listOf(
                result.candidateKey,
                result.isFinished,
                result.errorMessage,
                result.skippedReason,
                result.turns.size,
                result.totalDurationMs,
                turns,
            ).joinToString("|")
        }
}
