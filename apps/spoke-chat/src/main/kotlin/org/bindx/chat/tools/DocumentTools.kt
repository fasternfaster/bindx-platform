package org.bindx.chat.tools

import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree

/** Documents attached on this chat, and the cache that holds their text. */
internal class ChatDocuments(
    val ids: Set<String>,
    val library: DocumentLibrary,
    val namesById: Map<String, String> = emptyMap(),
) {
    /** Returns `(docId, name)` if [path] matches an attached document on this chat. */
    fun matchAttachedPath(path: String): Pair<String, String>? {
        val raw = path.trim()
        if (raw.isEmpty()) return null
        val normalized = raw.removePrefix("./").trimStart('/')
        val basename = normalized.substringAfterLast('/').substringAfterLast('\\')
        for ((id, name) in namesById) {
            if (id !in ids) continue
            val cleanName = name.trim()
            if (id.equals(normalized, ignoreCase = true) ||
                cleanName.equals(normalized, ignoreCase = true) ||
                (basename.isNotEmpty() && cleanName.equals(basename, ignoreCase = true))
            ) {
                return id to cleanName.ifEmpty { id }
            }
        }
        return null
    }
}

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
            val totalLines = library.lineCount(id)
            val available = totalLines >= 0
            val count = if (available) totalLines else att.lineCount
            if (pasteConverted) {
                val pasted = if (available) library.pasteText(id, DocumentText.PASTE_CAP) else null
                val index = DocumentText.indexLine(id, att.name, count, att.sizeBytes)
                parts.add(if (pasted == null) index else converted(att.name, pasted))
                continue
            }
            if (!includeSections || !available || totalLines == 0 || remaining < 1) {
                parts.add(DocumentText.indexLineWithHint(id, att.name, count, att.sizeBytes))
                continue
            }
            val section = library.readLines(id, 1, limits.sectionLines, remaining, stopAtHeading = true)
            if (section == null || section.text.isEmpty()) {
                parts.add(DocumentText.indexLineWithHint(id, att.name, count, att.sizeBytes))
                continue
            }
            remaining -= section.text.length
            val header = DocumentText.previewHeader(id, att.name, section.end, totalLines, att.sizeBytes, section.truncated)
            parts.add(header + "\n" + section.text)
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

    /** Maps each cached `docId` on this chat to its attachment display name. */
    fun namesByIdIn(tree: ConversationTree, pending: List<AttachmentItem> = emptyList()): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (node in tree.nodes.values) {
            for (att in node.attachments) {
                val id = att.docId ?: continue
                if (id.isNotBlank()) out.putIfAbsent(id, att.name)
            }
        }
        for (att in pending) {
            val id = att.docId ?: continue
            if (id.isNotBlank()) out.putIfAbsent(id, att.name)
        }
        return out
    }
}

internal object DocumentTools {
    private const val NOT_ATTACHED = "That document is not attached to this chat."
    private const val NOT_AVAILABLE = "That document is not available."

    fun read(arguments: String, documents: ChatDocuments?, contextTokens: Int): ToolRun {
        val id = SpokeToolRunner.stringField(arguments, "doc_id")?.trim().orEmpty()
        if (id.isEmpty()) return fail("Say which document to read.")
        if (documents == null || id !in documents.ids) return fail(NOT_ATTACHED)
        val totalLines = documents.library.lineCount(id)
        if (totalLines < 0) return fail(NOT_AVAILABLE)
        if (totalLines == 0) return ToolRun(DocumentText.emptyHeader(id), error = false)
        val offset = when (val parsed = SpokeToolRunner.positiveInt(arguments, "offset", "offset_line")) {
            ParsedInt.Absent -> 1
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return fail("offset starts at 1.")
        }
        val limits = DocumentText.limitsFor(contextTokens)
        val limit = when (val parsed = SpokeToolRunner.positiveInt(arguments, "limit", "max_lines")) {
            ParsedInt.Absent -> null
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return fail("limit is a positive number.")
        }
        if (offset > totalLines) return ToolRun("That document ends before line $offset.", error = false)
        val maxLines = if (limit == null) limits.sectionLines else limit.coerceAtMost(limits.readLines)
        val page = documents.library.readLines(
            id,
            offset,
            maxLines,
            limits.readChars,
            stopAtHeading = limit == null,
        ) ?: return fail(NOT_AVAILABLE)
        val bytes = documents.library.sourceBytes(id)
        val continueHint = if (page.end < totalLines) {
            "call read_document_chunk(doc_id=\"$id\", offset=${page.end + 1}) to continue"
        } else {
            null
        }
        val header = DocumentText.header(id, page.start, page.end, totalLines, bytes, continueHint)
        return ToolRun(header + "\n" + page.text, error = false)
    }

    fun search(arguments: String, documents: ChatDocuments?, contextTokens: Int): ToolRun {
        val id = SpokeToolRunner.stringField(arguments, "doc_id")?.trim().orEmpty()
        if (id.isEmpty()) return fail("Say which document to search.")
        val query = SpokeToolRunner.stringField(arguments, "query")?.trim().orEmpty()
        if (query.isEmpty()) return fail("Say what to look for.")
        if (documents == null || id !in documents.ids) return fail(NOT_ATTACHED)
        val limits = DocumentText.limitsFor(contextTokens)
        val found = documents.library.search(id, query, limits.searchHits) ?: return fail(NOT_AVAILABLE)
        if (found.hits.isEmpty()) {
            return ToolRun("No line contains \"${ToolRoundText.oneLine(query)}\".", error = false)
        }
        val linesOut = ArrayList(found.hits)
        if (found.extra > 0) linesOut.add(DocumentText.moreMatches(found.extra))
        return ToolRun(linesOut.joinToString("\n"), error = false)
    }

    private fun fail(message: String) = ToolRun(message, error = true)
}
