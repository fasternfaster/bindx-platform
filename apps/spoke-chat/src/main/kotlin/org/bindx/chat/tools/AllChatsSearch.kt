package org.bindx.chat.tools

import org.bindx.chat.data.ChatSessionManager

internal data class ChatMessageRecord(
    val sender: String,
    val text: String,
    val timestamp: Long,
)

internal data class ChatRecord(
    val sessionId: String,
    val title: String,
    val updatedAt: Long,
    val messages: List<ChatMessageRecord>,
)

internal interface AllChatsSource {
    fun loadAllChats(): List<ChatRecord>
}

internal class AndroidAllChatsSource(
    private val sessionManager: ChatSessionManager,
) : AllChatsSource {
    override fun loadAllChats(): List<ChatRecord> {
        val summaries = sessionManager.getSessions()
        return summaries.mapNotNull { summary ->
            val tree = sessionManager.loadSessionTree(summary.id) ?: return@mapNotNull null
            val thread = tree.getActiveDisplayThread()
            val records = thread.mapNotNull { display ->
                val node = display.node
                if (node.route == "Context Memory Anchor" || node.text.isBlank()) return@mapNotNull null
                ChatMessageRecord(
                    sender = if (node.sender == "USER") "User" else "Assistant",
                    text = node.text,
                    timestamp = node.timestamp,
                )
            }
            ChatRecord(
                sessionId = summary.id,
                title = summary.title.ifBlank { "Untitled Chat" },
                updatedAt = summary.updatedAt,
                messages = records,
            )
        }
    }
}

/**
 * Client-side search across all saved local conversations (`SPOKE-24`).
 * Strips base64 image payloads and URLs to preserve privacy and token hygiene.
 */
internal object AllChatsSearch {
    private const val DEFAULT_LIMIT = 8
    private const val MAX_LIMIT = 15
    private const val SNIPPET_RADIUS = 110
    private val DATA_IMAGE_REGEX = Regex("""!\[[^\]]*]\(data:image/[^)]+\)|data:image/\S+""")
    private val URL_REGEX = Regex("""https?://\S+""")
    private val QUOTE_MARKER_REGEX = Regex("""\[\[quote:[A-Za-z0-9_-]+]]""")

    fun sanitizeForSearch(text: String): String {
        if (text.isBlank()) return ""
        return text
            .replace(DATA_IMAGE_REGEX, " ")
            .replace(URL_REGEX, " ")
            .replace(QUOTE_MARKER_REGEX, " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun run(
        source: AllChatsSource?,
        arguments: String,
        maxChars: Int = 2400,
    ): ToolRun {
        val query = SpokeToolRunner.stringField(arguments, "query")?.trim().orEmpty()
        if (query.isEmpty()) {
            return ToolRun("Provide a search query.", error = true)
        }
        if (source == null) {
            return ToolRun("Saved chats are not available.", error = true)
        }
        val limit = (SpokeToolRunner.intField(arguments, "limit") ?: DEFAULT_LIMIT)
            .coerceIn(1, MAX_LIMIT)
        val terms = query.lowercase().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val chats = source.loadAllChats()
        if (chats.isEmpty()) {
            return ToolRun("No saved conversations yet.", error = false)
        }

        val hits = ArrayList<String>()
        for (chat in chats) {
            if (hits.size >= limit) break
            val cleanTitle = sanitizeForSearch(chat.title).ifBlank { "Untitled Chat" }
            val titleMatched = matchesTerms(cleanTitle, terms)
            var chatHadMessageHit = false

            for (msg in chat.messages) {
                if (hits.size >= limit) break
                val cleanText = sanitizeForSearch(msg.text)
                if (cleanText.isEmpty()) continue
                if (matchesTerms(cleanText, terms)) {
                    val snippet = excerptAround(cleanText, terms)
                    hits.add("[Chat: \"$cleanTitle\"] ${msg.sender}: $snippet")
                    chatHadMessageHit = true
                }
            }

            if (!chatHadMessageHit && titleMatched && hits.size < limit) {
                val preview = chat.messages.firstOrNull { sanitizeForSearch(it.text).isNotEmpty() }
                    ?.let { "${it.sender}: ${sanitizeForSearch(it.text).take(140)}" }
                    ?: "(empty chat)"
                hits.add("[Chat: \"$cleanTitle\"] $preview")
            }
        }

        if (hits.isEmpty()) {
            return ToolRun("No saved conversations match \"$query\".", error = false)
        }

        val sb = StringBuilder()
        for (hit in hits) {
            if (sb.isNotEmpty() && sb.length + hit.length + 1 > maxChars) break
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(hit.take(maxChars))
        }
        return ToolRun(sb.toString(), error = false)
    }

    private fun matchesTerms(text: String, terms: List<String>): Boolean {
        val lower = text.lowercase()
        return terms.all { lower.contains(it) }
    }

    private fun excerptAround(text: String, terms: List<String>): String {
        if (text.length <= SNIPPET_RADIUS * 2) return text
        val lower = text.lowercase()
        val firstIdx = terms.mapNotNull { t -> lower.indexOf(t).takeIf { it >= 0 } }.minOrNull() ?: 0
        val start = (firstIdx - SNIPPET_RADIUS).coerceAtLeast(0)
        val end = (start + SNIPPET_RADIUS * 2).coerceAtMost(text.length)
        return buildString {
            if (start > 0) append("…")
            append(text.substring(start, end).trim())
            if (end < text.length) append("…")
        }
    }
}
