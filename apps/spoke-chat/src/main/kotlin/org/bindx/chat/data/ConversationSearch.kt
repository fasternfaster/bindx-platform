package org.bindx.chat.data

data class ConversationSearchOptions(
    val includeThinking: Boolean = false,
    val includeToolResults: Boolean = false,
)

enum class SearchMatchKind {
    SESSION_TITLE,
    BRANCH_NAME,
    MESSAGE_TEXT,
    FINAL_THINKING,
    TOOL_ROUND_THINKING,
    TOOL_ROUND_PREFACE,
    TOOL_ROUND_DETAIL,
}

data class SearchHitFocus(
    val sessionId: String,
    val nodeId: String,
    val query: String,
    val matchKind: SearchMatchKind,
    val toolRoundId: String? = null,
    val toolRoundIndex: Int? = null,
    val nonce: Long = System.nanoTime(),
)

data class ConversationSearchHit(
    val sessionId: String,
    val sessionTitle: String,
    val nodeId: String?,
    val sender: String?,
    val snippet: String,
    val branchName: String?,
    val matchKind: SearchMatchKind = SearchMatchKind.MESSAGE_TEXT,
    val toolRoundId: String? = null,
    val toolRoundIndex: Int? = null,
    val matchedQuery: String = "",
)

/**
 * Searches saved sessions by session title and across all branches of each [ConversationTree] (`SPOKE-01.6`).
 */
object ConversationSearch {
    fun search(
        query: String,
        sessions: List<SessionSummary>,
        options: ConversationSearchOptions = ConversationSearchOptions(),
        loadTree: (String) -> ConversationTree?,
    ): List<ConversationSearchHit> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val hits = mutableListOf<ConversationSearchHit>()
        for (session in sessions) {
            val titleMatch = session.title.contains(needle, ignoreCase = true)
            val tree = loadTree(session.id)
            var matchedNodeInSession = false
            if (tree != null) {
                for (row in tree.flattenTree()) {
                    val nodeHit = matchNode(session, row.node, needle, options)
                    if (nodeHit != null) {
                        matchedNodeInSession = true
                        hits += nodeHit
                    }
                }
            }
            if (titleMatch && !matchedNodeInSession) {
                hits += ConversationSearchHit(
                    sessionId = session.id,
                    sessionTitle = session.title,
                    nodeId = null,
                    sender = null,
                    snippet = "Session title match",
                    branchName = null,
                    matchKind = SearchMatchKind.SESSION_TITLE,
                    matchedQuery = needle,
                )
            }
        }
        return hits
    }

    private val MARKDOWN_IMAGE_REGEX = Regex("!\\[([^\\r\\n\\]]*)\\]\\([^)\\r\\n]*\\)")
    private val RAW_BASE64_IMAGE_REGEX = Regex(
        "data:image/[a-zA-Z0-9.+_-]+;base64,[A-Za-z0-9+/=]+",
        RegexOption.IGNORE_CASE,
    )

    internal fun stripBase64Images(text: String): String {
        if (!text.contains("![") && !text.contains("data:image/", ignoreCase = true)) return text
        val withoutMarkdown = MARKDOWN_IMAGE_REGEX.replace(text) { match ->
            match.groupValues[1].trim()
        }
        return RAW_BASE64_IMAGE_REGEX.replace(withoutMarkdown, " ")
    }

    private fun matchNode(
        session: SessionSummary,
        node: MessageNode,
        needle: String,
        options: ConversationSearchOptions,
    ): ConversationSearchHit? {
        val searchableText = stripBase64Images(node.text)
        if (searchableText.isNotBlank() && searchableText.contains(needle, ignoreCase = true)) {
            return ConversationSearchHit(
                sessionId = session.id,
                sessionTitle = session.title,
                nodeId = node.id,
                sender = node.sender,
                snippet = snippetAround(searchableText, needle),
                branchName = node.branchName,
                matchKind = SearchMatchKind.MESSAGE_TEXT,
                matchedQuery = needle,
            )
        }
        if (node.branchName?.contains(needle, ignoreCase = true) == true) {
            return ConversationSearchHit(
                sessionId = session.id,
                sessionTitle = session.title,
                nodeId = node.id,
                sender = node.sender,
                snippet = node.branchName.orEmpty(),
                branchName = node.branchName,
                matchKind = SearchMatchKind.BRANCH_NAME,
                matchedQuery = needle,
            )
        }
        if (options.includeThinking) {
            val thinking = node.thinkingText?.let(::stripBase64Images)
            if (!thinking.isNullOrBlank() && thinking.contains(needle, ignoreCase = true)) {
                return ConversationSearchHit(
                    sessionId = session.id,
                    sessionTitle = session.title,
                    nodeId = node.id,
                    sender = node.sender,
                    snippet = snippetAround(thinking, needle),
                    branchName = node.branchName,
                    matchKind = SearchMatchKind.FINAL_THINKING,
                    matchedQuery = needle,
                )
            }
            node.toolRounds.forEachIndexed { index, round ->
                val roundThinking = stripBase64Images(round.thinking)
                if (roundThinking.isNotBlank() && roundThinking.contains(needle, ignoreCase = true)) {
                    return ConversationSearchHit(
                        sessionId = session.id,
                        sessionTitle = session.title,
                        nodeId = node.id,
                        sender = node.sender,
                        snippet = snippetAround(roundThinking, needle),
                        branchName = node.branchName,
                        matchKind = SearchMatchKind.TOOL_ROUND_THINKING,
                        toolRoundId = round.id,
                        toolRoundIndex = index,
                        matchedQuery = needle,
                    )
                }
            }
        }
        if (options.includeToolResults) {
            node.toolRounds.forEachIndexed { index, round ->
                val preface = stripBase64Images(round.preface)
                val result = stripBase64Images(round.result)
                val arguments = stripBase64Images(round.arguments)
                val (kind, matchedText) = when {
                    preface.isNotBlank() && preface.contains(needle, ignoreCase = true) ->
                        SearchMatchKind.TOOL_ROUND_PREFACE to preface

                    result.isNotBlank() && result.contains(needle, ignoreCase = true) ->
                        SearchMatchKind.TOOL_ROUND_DETAIL to result

                    arguments.isNotBlank() && arguments.contains(needle, ignoreCase = true) ->
                        SearchMatchKind.TOOL_ROUND_DETAIL to arguments

                    round.name.isNotBlank() && round.name.contains(needle, ignoreCase = true) ->
                        SearchMatchKind.TOOL_ROUND_DETAIL to round.name

                    else -> null to null
                }
                if (kind != null && matchedText != null) {
                    return ConversationSearchHit(
                        sessionId = session.id,
                        sessionTitle = session.title,
                        nodeId = node.id,
                        sender = node.sender,
                        snippet = snippetAround(matchedText, needle),
                        branchName = node.branchName,
                        matchKind = kind,
                        toolRoundId = round.id,
                        toolRoundIndex = index,
                        matchedQuery = needle,
                    )
                }
            }
        }
        return null
    }

    internal fun snippetAround(text: String, needle: String, maxChars: Int = 90): String {
        val compact = text.replace(Regex("\\s+"), " ").trim()
        if (compact.length <= maxChars) return compact
        val idx = compact.indexOf(needle, ignoreCase = true)
        if (idx < 0) return compact.take(maxChars - 1) + "…"
        val half = (maxChars - needle.length).coerceAtLeast(16) / 2
        val start = (idx - half).coerceAtLeast(0)
        val end = (start + maxChars).coerceAtMost(compact.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < compact.length) "…" else ""
        return prefix + compact.substring(start, end).trim() + suffix
    }
}
