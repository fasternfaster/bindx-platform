package org.bindx.chat.tools

import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode

/**
 * Finds earlier turns on the open path by text. The path includes turns a memory
 * anchor has summarized out of the prompt. The reply being written is not a hit.
 */
internal object ChatSearch {
    const val MAX_HITS = 8
    private const val SNIPPET_CHARS = 160

    data class Turn(val role: String, val text: String)

    fun earlierTurns(tree: ConversationTree, currentAiNodeId: String): List<Turn> {
        return tree.getActiveDisplayThread().mapNotNull { display ->
            val node = tree.nodes[display.node.id] ?: return@mapNotNull null
            if (node.id == currentAiNodeId) return@mapNotNull null
            val text = body(node)
            if (text.isBlank()) return@mapNotNull null
            Turn(role = if (node.sender == "USER") "User" else "Assistant", text = text)
        }
    }

    fun body(node: MessageNode): String {
        val parts = ArrayList<String>()
        val visible = node.text.trim()
        if (visible.isNotEmpty()) parts.add(visible)
        for (round in node.toolRounds) {
            val result = round.result.trim()
            if (result.isNotEmpty()) parts.add(result)
        }
        return parts.joinToString("\n")
    }

    fun run(turns: List<Turn>, arguments: String): ToolRun {
        val query = queryOf(arguments)
        if (query.isEmpty()) return ToolRun("Say what to look for.", error = true)
        val needle = query.lowercase()
        val hits = ArrayList<String>()
        var extra = 0
        for ((index, turn) in turns.withIndex()) {
            val flat = flatten(turn.text)
            val at = flat.lowercase().indexOf(needle)
            if (at < 0) continue
            if (hits.size == MAX_HITS) {
                extra++
                continue
            }
            hits.add("${index + 1}. ${turn.role}: ${snippet(flat, at, needle.length)}")
        }
        if (hits.isEmpty()) {
            return ToolRun("No earlier turn contains \"${ToolRoundText.oneLine(query)}\".", error = false)
        }
        if (extra > 0) hits.add("More turns match. Narrow the words.")
        return ToolRun(hits.joinToString("\n"), error = false)
    }

    /** The query field, or the raw text when the model did not send a JSON object. */
    fun queryOf(arguments: String): String {
        val field = SpokeToolRunner.stringField(arguments, "query")
        if (field != null) return field.trim()
        val trimmed = arguments.trim()
        if (trimmed.startsWith("{")) return ""
        return trimmed
    }

    private fun flatten(text: String): String = text.replace(Regex("\\s+"), " ").trim()

    private fun snippet(flat: String, at: Int, needleLength: Int): String {
        val radius = SNIPPET_CHARS / 2
        val start = (at - radius).coerceAtLeast(0)
        var end = (at + needleLength + radius).coerceAtMost(flat.length)
        if (end - start > SNIPPET_CHARS) end = (start + SNIPPET_CHARS).coerceAtMost(flat.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < flat.length) "…" else ""
        return prefix + flat.substring(start, end) + suffix
    }
}
