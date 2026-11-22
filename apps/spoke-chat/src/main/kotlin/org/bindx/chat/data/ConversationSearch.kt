package org.bindx.chat.data

data class ConversationSearchHit(
    val sessionId: String,
    val sessionTitle: String,
    val nodeId: String?,
    val sender: String?,
    val snippet: String,
    val branchName: String?,
)

/**
 * Searches saved sessions by session title and across all branches of each [ConversationTree] (`SPOKE-01.6`).
 */
object ConversationSearch {
    fun search(
        query: String,
        sessions: List<SessionSummary>,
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
                    val text = row.node.text
                    val branchHit = row.node.branchName?.contains(needle, ignoreCase = true) == true
                    val textHit = text.isNotBlank() && text.contains(needle, ignoreCase = true)
                    if (textHit || branchHit) {
                        matchedNodeInSession = true
                        hits += ConversationSearchHit(
                            sessionId = session.id,
                            sessionTitle = session.title,
                            nodeId = row.node.id,
                            sender = row.node.sender,
                            snippet = if (textHit) snippetAround(text, needle) else row.node.branchName.orEmpty(),
                            branchName = row.node.branchName,
                        )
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
                )
            }
        }
        return hits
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
