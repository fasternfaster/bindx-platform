package org.bindx.chat.data

/**
 * Which transcript messages a compaction summarizes, which stay verbatim, and the
 * request text sent to the active model. A step is one message. The trailing
 * unanswered user turn is not one of those steps, and a Context Memory Anchor is not either.
 */
object CompactionSplit {
    const val ANCHOR_ROUTE = "Context Memory Anchor"
    const val MAX_PRESERVED_STEPS = 32
    const val DEFAULT_PROMPT =
        "Summarize the preceding conversation into a dense memory anchor. " +
            "Keep the decisions, names, numbers, and open questions needed to continue. " +
            "Drop greetings and repeated wording."

    fun resolvePrompt(saved: String?): String {
        val trimmed = saved?.trim().orEmpty()
        return trimmed.ifEmpty { DEFAULT_PROMPT }
    }

    fun clampPreserved(value: Int): Int = value.coerceIn(0, MAX_PRESERVED_STEPS)

    /** Null when [raw] is blank or not an integer, so the stored count stays as it was. */
    fun parsePreserved(raw: String): Int? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val parsed = trimmed.toIntOrNull() ?: return null
        return clampPreserved(parsed)
    }

    fun plan(
        messages: List<CompactionMessage>,
        preservedSteps: Int,
        savedPrompt: String?,
    ): CompactionPlan {
        val prompt = resolvePrompt(savedPrompt)
        val anchorAt = messages.indexOfLast { it.route == ANCHOR_ROUTE }
        val window = if (anchorAt >= 0) messages.subList(anchorAt, messages.size) else messages
        val trailing = window.lastOrNull()?.takeIf { it.sender == "USER" }
        val body = if (trailing != null) window.dropLast(1) else window
        val slots = clampPreserved(preservedSteps)
        val preserved = ArrayDeque<CompactionMessage>()
        val summarized = ArrayDeque<CompactionMessage>()
        var remaining = slots
        for (message in body.asReversed()) {
            if (message.route != ANCHOR_ROUTE && remaining > 0) {
                preserved.addFirst(message)
                remaining -= 1
            } else {
                summarized.addFirst(message)
            }
        }
        val summarizedList = summarized.toList()
        val requestText = buildString {
            append(prompt)
            if (summarizedList.isNotEmpty()) {
                append("\n\n")
                append(summarizedList.joinToString("\n\n") { block(it) })
            }
        }
        return CompactionPlan(
            prompt = prompt,
            summarized = summarizedList,
            preserved = preserved.toList(),
            trailingUnanswered = trailing,
            requestText = requestText,
        )
    }

    /** Drops closed think blocks so the anchor stores the summary, not the trace. */
    fun visibleAnswer(raw: String): String {
        val closed = Regex(
            """(?is)<\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>.*?<\s*/\s*(?:think(?:ing)?|redacted_reasoning)\s*>""",
        )
        return closed.replace(raw, " ").trim()
    }

    private fun block(message: CompactionMessage): String {
        val role = when {
            message.route == ANCHOR_ROUTE -> "Context Memory Anchor"
            message.sender == "USER" -> "User"
            else -> "Assistant"
        }
        return "$role:\n${message.text.trim()}"
    }
}

data class CompactionMessage(
    val id: String,
    val sender: String,
    val text: String,
    val route: String? = null,
)

data class CompactionPlan(
    val prompt: String,
    val summarized: List<CompactionMessage>,
    val preserved: List<CompactionMessage>,
    val trailingUnanswered: CompactionMessage?,
    val requestText: String,
) {
    /** Nothing but a prior anchor, or nothing at all, is not a model turn. */
    val sendsToModel: Boolean
        get() = summarized.isNotEmpty() &&
            !(summarized.all { it.route == CompactionSplit.ANCHOR_ROUTE } && preserved.isEmpty())

    /** First message that stays under the new anchor, or null when the anchor is the new leaf. */
    val moveUnderId: String?
        get() = preserved.firstOrNull()?.id ?: trailingUnanswered?.id
}
