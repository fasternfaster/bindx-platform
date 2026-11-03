package org.bindx.manager.ui.components.playground

import android.content.Context

/**
 * Column visibility for the Performance Summary. Per-turn columns (prefill0, prefill1, ...) toggle as one group.
 * Model is always shown. The choice is saved; Copy MD exports the visible columns only, matching the screen.
 */
internal object BenchmarkMatrixColumns {
    const val ALWAYS_VISIBLE = "model"

    /** Hidden until the user turns them on, so a single-turn text matrix fits a landscape phone. */
    val DEFAULT_HIDDEN: Set<String> = setOf("format", "tokens", "peakram", "dtemp", "tpsdrop")

    private const val PREFS = "bindx_benchmarks_store"
    private const val KEY_HIDDEN = "matrix_hidden_columns"

    /** "prefill0" -> "prefill"; ids without a turn index are their own group. */
    fun groupOf(id: String): String = id.trimEnd { it.isDigit() }

    /** One menu entry per group, in column order: (group, label). */
    fun groups(columns: List<SummaryMatrixColumn>): List<Pair<String, String>> =
        columns.filter { it.id != ALWAYS_VISIBLE }
            .distinctBy { groupOf(it.id) }
            .map { c -> groupOf(c.id) to label(c) }

    private fun label(c: SummaryMatrixColumn): String = when (groupOf(c.id)) {
        "prefill" -> "Prefill t/s"
        "gen" -> "Gen t/s"
        "ttft" -> "TTFT"
        else -> c.title
    }

    fun visible(columns: List<SummaryMatrixColumn>, hidden: Set<String>): List<SummaryMatrixColumn> =
        columns.filter { it.id == ALWAYS_VISIBLE || groupOf(it.id) !in hidden }

    fun toggle(hidden: Set<String>, group: String): Set<String> = when (group) {
        ALWAYS_VISIBLE -> hidden
        in hidden -> hidden - group
        else -> hidden + group
    }

    fun loadHidden(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_HIDDEN)) return DEFAULT_HIDDEN
        return prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty().toSet() - ALWAYS_VISIBLE
    }

    fun saveHidden(context: Context, hidden: Set<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY_HIDDEN, HashSet(hidden - ALWAYS_VISIBLE)).apply()
    }
}
