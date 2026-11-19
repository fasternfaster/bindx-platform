package org.bindx.chat.tools

import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree

/** Documents attached on this chat, and the cache that holds their text. */
internal class ChatDocuments(
    val ids: Set<String>,
    val library: DocumentLibrary,
)

/**
 * The index line and first section the attach turn sends, and the index line
 * a later turn sends. The stored bubble stays the user's text.
 */
internal object DocumentPrompt {
    fun block(
        attachments: List<AttachmentItem>,
        includeSections: Boolean,
        library: DocumentLibrary,
        contextTokens: Int,
        pasteConverted: Boolean = false,
    ): String {
        val docs = attachments.filter { !it.docId.isNullOrBlank() }
        if (docs.isEmpty()) return ""
        val limits = DocumentText.limitsFor(contextTokens)
        var remaining = limits.sectionChars
        val parts = ArrayList<String>(docs.size)
        for (att in docs) {
            val id = att.docId ?: continue
            val text = library.text(id)
            val lines = if (text == null) emptyList() else DocumentText.linesOf(text)
            val count = if (text == null) att.lineCount else lines.size
            val index = DocumentText.indexLine(id, att.name, count, att.sizeBytes)
            if (pasteConverted) {
                parts.add(if (text == null) index else converted(att.name, text))
                continue
            }
            if (!includeSections || text == null || lines.isEmpty() || remaining < 1) {
                parts.add(index)
                continue
            }
            val section = DocumentText.section(lines, 1, limits.sectionLines, remaining)
            if (section.text.isEmpty()) {
                parts.add(index)
                continue
            }
            remaining -= section.text.length
            parts.add(index + "\n" + section.text)
        }
        return parts.joinToString("\n\n")
    }

    /** The extracted text, once the document tools are not offered on this turn. */
    private fun converted(name: String, text: String): String {
        val label = name.replace(Regex("""\s+"""), " ").trim().ifEmpty { "document" }
        return "[Attached Document: $label]\n$text"
    }

    /** Every cached document still on this chat, including one waiting in the composer. */
    fun idsIn(tree: ConversationTree, pending: List<AttachmentItem> = emptyList()): Set<String> {
        val saved = tree.nodes.values.flatMap { it.attachments }.mapNotNull { it.docId }
        return (saved + pending.mapNotNull { it.docId }).toSet()
    }
}

internal object DocumentTools {
    private const val NOT_ATTACHED = "That document is not attached to this chat."
    private const val NOT_AVAILABLE = "That document is not available."

    fun read(arguments: String, documents: ChatDocuments?, contextTokens: Int): ToolRun {
        val id = SpokeToolRunner.stringField(arguments, "doc_id")?.trim().orEmpty()
        if (id.isEmpty()) return fail("Say which document to read.")
        val text = open(id, documents) ?: return fail(reason(id, documents))
        val lines = DocumentText.linesOf(text)
        if (lines.isEmpty()) return ToolRun(DocumentText.emptyHeader(id), error = false)
        val offset = when (val parsed = positiveInt(arguments, "offset")) {
            Arg.Absent -> 1
            is Arg.Ok -> parsed.value
            Arg.Bad -> return fail("offset starts at 1.")
        }
        val limits = DocumentText.limitsFor(contextTokens)
        val limit = when (val parsed = positiveInt(arguments, "limit")) {
            Arg.Absent -> null
            is Arg.Ok -> parsed.value
            Arg.Bad -> return fail("limit is a positive number.")
        }
        if (offset > lines.size) return ToolRun("That document ends before line $offset.", error = false)
        val page = if (limit == null) {
            DocumentText.section(lines, offset, limits.sectionLines, limits.readChars)
        } else {
            DocumentText.range(lines, offset, limit.coerceAtMost(limits.readLines), limits.readChars)
        }
        val bytes = documents?.library?.sourceBytes(id) ?: -1L
        val header = DocumentText.header(id, page.start, page.end, lines.size, bytes)
        return ToolRun(header + "\n" + page.text, error = false)
    }

    fun search(arguments: String, documents: ChatDocuments?, contextTokens: Int): ToolRun {
        val id = SpokeToolRunner.stringField(arguments, "doc_id")?.trim().orEmpty()
        if (id.isEmpty()) return fail("Say which document to search.")
        val query = SpokeToolRunner.stringField(arguments, "query")?.trim().orEmpty()
        if (query.isEmpty()) return fail("Say what to look for.")
        val text = open(id, documents) ?: return fail(reason(id, documents))
        val lines = DocumentText.linesOf(text)
        val limits = DocumentText.limitsFor(contextTokens)
        val found = DocumentText.search(lines, query, limits.searchHits)
        if (found.hits.isEmpty()) {
            return ToolRun("No line contains \"${ToolRoundText.oneLine(query)}\".", error = false)
        }
        val linesOut = ArrayList(found.hits)
        if (found.extra > 0) linesOut.add(DocumentText.moreMatches(found.extra))
        return ToolRun(linesOut.joinToString("\n"), error = false)
    }

    private fun open(id: String, documents: ChatDocuments?): String? {
        if (documents == null || id !in documents.ids) return null
        return documents.library.text(id)
    }

    private fun reason(id: String, documents: ChatDocuments?): String {
        if (documents != null && id in documents.ids) return NOT_AVAILABLE
        return NOT_ATTACHED
    }

    private fun fail(message: String) = ToolRun(message, error = true)

    private fun positiveInt(arguments: String, key: String): Arg {
        val raw = SpokeToolRunner.stringField(arguments, key)?.trim() ?: return Arg.Absent
        val value = raw.toIntOrNull() ?: return Arg.Bad
        if (value < 1) return Arg.Bad
        return Arg.Ok(value)
    }

    private sealed class Arg {
        data object Absent : Arg()
        data object Bad : Arg()
        data class Ok(val value: Int) : Arg()
    }
}
