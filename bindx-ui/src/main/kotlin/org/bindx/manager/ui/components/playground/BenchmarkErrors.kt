package org.bindx.manager.ui.components.playground

import androidx.compose.ui.graphics.Color

/**
 * One place for benchmark run errors (daemon refusals such as "not installed" or an unsupported
 * acceleration profile, stream failures, empty outputs). The results page and the Summary Matrix
 * (and so Copy MD) all read the same message.
 */
object BenchmarkErrors {
    const val STATUS_OK = "OK"
    const val STATUS_SKIPPED = "Skipped"
    const val MATRIX_MAX_CHARS = 48
    val ERROR_COLOR = Color(0xFFFF5252)

    /** The candidate's error: its own, else the first failed turn's; null when it ran cleanly. */
    fun message(r: BenchmarkCandidateResult): String? =
        r.errorMessage?.takeIf { it.isNotBlank() } ?: r.turns.firstNotNullOfOrNull { it.error?.takeIf { e -> e.isNotBlank() } }

    fun hasError(r: BenchmarkCandidateResult): Boolean = message(r) != null

    /** Matrix "Status" cell: "Error: <message>" (shortened, one line), "Skipped", or "OK". */
    fun statusText(r: BenchmarkCandidateResult): String {
        val msg = message(r)
        return when {
            msg != null -> "Error: " + shorten(msg)
            r.skippedReason != null -> STATUS_SKIPPED
            else -> STATUS_OK
        }
    }

    fun shorten(msg: String, max: Int = MATRIX_MAX_CHARS): String {
        val oneLine = msg.replace(Regex("\\s+"), " ").replace("|", "/").trim()
        return if (oneLine.length <= max) oneLine else oneLine.take(max - 1).trimEnd() + "\u2026"
    }

    /** The Status column is shown only when some row failed or was skipped. */
    fun anyIssue(results: List<BenchmarkCandidateResult>): Boolean = results.any { hasError(it) || it.skippedReason != null }
}
