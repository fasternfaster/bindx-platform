package org.bindx.chat.tools

/**
 * How much of one tool result the loaded model is given.
 * The shipped caps are the ceiling. A window under [SpokeTools.SMALL_CONTEXT] shortens
 * each cap by `window / 16384`. A larger window, and an unknown window, keep the ceiling.
 * A token is four characters. One result stays shorter than the window.
 */
internal object ResultCaps {
    const val CHARS_PER_TOKEN = 4

    data class Budget(
        val textChars: Int,
        val pageChars: Int,
        val searchHits: Int,
        val webSnippets: Int,
    ) {
        /** Trims [text] to [textChars], noting the cap when truncated. */
        fun clip(text: String): String {
            if (text.length <= textChars) return text
            val cap = textChars.coerceAtLeast(1)
            return text.take(cap).trimEnd() + "\n\nCut to $cap characters."
        }
    }

    fun forWindow(contextTokens: Int): Budget {
        val textCeiling = WorkspaceTools.READ_CAP
        val pageCeiling = WebTools.PAGE_CAP
        val hitsCeiling = WorkspaceTools.SEARCH_HITS
        val snippetsCeiling = WebTools.MAX_RESULTS
        val window = contextTokens.coerceAtLeast(0)
        if (window == 0 || window >= SpokeTools.SMALL_CONTEXT) {
            return Budget(textCeiling, pageCeiling, hitsCeiling, snippetsCeiling)
        }
        val text = scaleChars(textCeiling, window)
        val pageShare = (text.toLong() * pageCeiling / textCeiling).toInt().coerceAtLeast(1)
        val page = scaleChars(pageCeiling, window).coerceAtMost(pageShare)
        return Budget(
            textChars = text,
            pageChars = page,
            searchHits = scaleCount(hitsCeiling, window),
            webSnippets = scaleCount(snippetsCeiling, window),
        )
    }

    /** Matches [WebTools.search] clamping for [requestedCount] under [contextTokens]. */
    fun effectiveWebSearchResults(requestedCount: Int, contextTokens: Int): Int {
        val clamped = WebTools.clampResults(requestedCount)
        val budget = forWindow(contextTokens)
        return if (budget.webSnippets < WebTools.MAX_RESULTS) {
            clamped.coerceAtMost(budget.webSnippets.coerceAtLeast(1))
        } else {
            clamped
        }
    }

    /** A code job stays inside the shipped output cap. A short cap is kept. */
    fun clampText(chars: Int): Int {
        if (chars < 1) return CodeLimits.OUTPUT_CAP
        return chars.coerceAtMost(CodeLimits.OUTPUT_CAP)
    }

    private fun scaleChars(ceiling: Int, window: Int): Int {
        val shortened = ceiling.toLong() * window / SpokeTools.SMALL_CONTEXT
        val room = window.toLong() * CHARS_PER_TOKEN - 1
        return shortened.coerceAtMost(room).coerceIn(1L, ceiling.toLong()).toInt()
    }

    private fun scaleCount(ceiling: Int, window: Int): Int {
        val shortened = ceiling.toLong() * window / SpokeTools.SMALL_CONTEXT
        return shortened.coerceIn(1L, ceiling.toLong()).toInt()
    }
}
