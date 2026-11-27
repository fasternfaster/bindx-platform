package org.bindx.chat.tools

/**
 * Text extracted from an attached TXT, Markdown, CSV, HTML, DOCX, or PDF file.
 * HTML uses the page extractor. A DOCX is converted to HTML first.
 * A PDF is converted by page.
 * The first section and the read ceiling live here so the prompt and the tools share one cut.
 */
internal enum class DocumentKind(val mime: String) {
    TEXT("text/plain"),
    MARKDOWN("text/markdown"),
    CSV("text/csv"),
    HTML("text/html"),
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    PDF("application/pdf"),
}

internal object DocumentText {
    const val SECTION_LINES = 40
    const val READ_LINES = 80
    const val READ_CHARS = 2_000
    const val PASTE_CAP = 64 * 1024

    private val HEADING = Regex("""^#{1,6}\s+\S""")
    private val PAGE_HEADING = Regex("""^#\s+Page\s+\d+(?:\s+\(scan\))?$""")

    /** TXT, MD, CSV, HTML, DOCX, and PDF. DOC and EPUB stay out of this cache. */
    fun kind(name: String, mime: String): DocumentKind? {
        val ext = name.substringAfterLast('.', "").lowercase()
        when (ext) {
            "txt" -> return DocumentKind.TEXT
            "md", "markdown" -> return DocumentKind.MARKDOWN
            "csv" -> return DocumentKind.CSV
            "html", "htm" -> return DocumentKind.HTML
            "docx" -> return DocumentKind.DOCX
            "pdf" -> return DocumentKind.PDF
            "doc", "epub" -> return null
        }
        return when (mime.lowercase().substringBefore(';').trim()) {
            "text/plain" -> DocumentKind.TEXT
            "text/markdown", "text/x-markdown" -> DocumentKind.MARKDOWN
            "text/csv", "application/csv" -> DocumentKind.CSV
            "text/html", "application/xhtml+xml" -> DocumentKind.HTML
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> DocumentKind.DOCX
            "application/pdf" -> DocumentKind.PDF
            else -> null
        }
    }

    fun extract(kind: DocumentKind, bytes: ByteArray): String {
        if (kind == DocumentKind.DOCX) error("A DOCX is converted with its images.")
        if (kind == DocumentKind.PDF) error("A PDF is converted by page.")
        val decoded = String(bytes, Charsets.UTF_8).replace("\u0000", "")
        val normalized = normalize(decoded)
        val text = if (kind == DocumentKind.HTML) PageText.extract(normalized) else normalized
        return normalize(text)
    }

    fun linesOf(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val raw = text.split('\n')
        return if (text.endsWith('\n') && raw.last().isEmpty()) raw.dropLast(1) else raw
    }

    fun indexLine(docId: String, name: String, lineCount: Int, byteCount: Long = 0L): String {
        val label = cleanLabel(name)
        val noun = if (lineCount == 1) "line" else "lines"
        val size = if (byteCount > 0L) ", $byteCount bytes" else ""
        return "[$docId \u2014 $label, $lineCount $noun$size]"
    }

    fun indexLineWithHint(docId: String, name: String, lineCount: Int, byteCount: Long = 0L): String {
        if (lineCount < 1) return indexLine(docId, name, lineCount, byteCount)
        val label = cleanLabel(name)
        val noun = if (lineCount == 1) "line" else "lines"
        val size = if (byteCount > 0L) ", $byteCount bytes" else ""
        return "[$docId \u2014 $label, $lineCount $noun$size | call read_document_chunk(doc_id=\"$docId\") or search_document(doc_id=\"$docId\", query=\"...\") to read]"
    }

    fun previewHeader(
        docId: String,
        name: String,
        end: Int,
        total: Int,
        byteCount: Long = 0L,
        truncated: Boolean = false,
    ): String {
        if (end >= total && !truncated) return indexLine(docId, name, total, byteCount)
        val label = cleanLabel(name)
        val size = if (byteCount > 0L) ", $byteCount bytes" else ""
        val tail = if (end < total) {
            "call read_document_chunk(doc_id=\"$docId\", offset=${end + 1}) or search_document(doc_id=\"$docId\", query=\"...\") for more"
        } else {
            "truncated \u2014 call search_document(doc_id=\"$docId\", query=\"...\") to search"
        }
        return "[$docId \u2014 $label, lines 1\u2013$end of $total$size | $tail]"
    }

    private fun cleanLabel(name: String): String =
        name.replace(Regex("""\s+"""), " ").trim().ifEmpty { "document" }

    /** Hits past the cap. [extra] is the number already counted and left out. */
    fun moreMatches(extra: Int): String {
        val noun = if (extra == 1) "line matches" else "lines match"
        return "$extra more $noun."
    }

    /**
     * Lines from [startLine] through the next heading, or [maxLines], and inside [maxChars].
     * The next heading is not included. A shorter span comes back whole.
     */
    fun section(lines: List<String>, startLine: Int, maxLines: Int, maxChars: Int): Page {
        return take(lines, startLine, maxLines, maxChars, stopAtHeading = true)
    }

    /** One explicit range. A heading does not end it. */
    fun range(lines: List<String>, startLine: Int, maxLines: Int, maxChars: Int): Page {
        return take(lines, startLine, maxLines, maxChars, stopAtHeading = false)
    }

    fun header(
        docId: String,
        start: Int,
        end: Int,
        total: Int,
        byteCount: Long = -1L,
        continueHint: String? = null,
    ): String {
        val size = if (byteCount > 0L) ", $byteCount bytes" else ""
        val tail = if (end < total && !continueHint.isNullOrBlank()) " | $continueHint" else ""
        return "[$docId \u2014 lines $start\u2013$end of $total$size$tail]"
    }

    fun emptyHeader(docId: String): String = "[$docId \u2014 empty file]"

    /** Case-insensitive phrase search. Each hit is `line: snippet`. */
    fun search(lines: List<String>, query: String, hitCap: Int): SearchResult =
        searchSequence(lines.asSequence(), query, hitCap)

    /** Streaming case-insensitive phrase search over a line sequence. */
    fun searchSequence(lines: Sequence<String>, query: String, hitCap: Int): SearchResult {
        val needle = query.lowercase()
        val hits = ArrayList<String>()
        var extra = 0
        lines.forEachIndexed { index, line ->
            val at = line.lowercase().indexOf(needle)
            if (at < 0) return@forEachIndexed
            if (hits.size == hitCap) {
                extra++
                return@forEachIndexed
            }
            hits.add("${index + 1}: ${snippet(line, at, needle.length)}")
        }
        return SearchResult(hits, extra)
    }

    fun clipPaste(text: String, maxChars: Int = PASTE_CAP): String {
        if (text.length <= maxChars) return text
        return text.take(maxChars).trimEnd() +
            "\n\n[Truncated at $maxChars characters \u2014 enable Documents tools to search and read the full file.]"
    }

    data class Page(val text: String, val start: Int, val end: Int, val truncated: Boolean = false)

    data class SearchResult(val hits: List<String>, val extra: Int)

    data class Limits(
        val sectionLines: Int,
        val readLines: Int,
        val readChars: Int,
        val searchHits: Int,
        val sectionChars: Int,
    )

    /** The shipped ceilings. A window under 16k shortens them. An unknown window keeps them. */
    fun limitsFor(contextTokens: Int): Limits {
        val budget = ResultCaps.forWindow(contextTokens)
        val window = contextTokens.coerceAtLeast(0)
        if (window == 0 || window >= SpokeTools.SMALL_CONTEXT) {
            return Limits(SECTION_LINES, READ_LINES, READ_CHARS, budget.searchHits, budget.pageChars)
        }
        val readLines = scale(READ_LINES, window)
        return Limits(
            sectionLines = scale(SECTION_LINES, window).coerceAtMost(readLines),
            readLines = readLines,
            readChars = scale(READ_CHARS, window),
            searchHits = budget.searchHits,
            sectionChars = budget.pageChars,
        )
    }

    private fun scale(ceiling: Int, window: Int): Int {
        val shortened = ceiling.toLong() * window / SpokeTools.SMALL_CONTEXT
        return shortened.coerceIn(1L, ceiling.toLong()).toInt()
    }

    private fun take(
        lines: List<String>,
        startLine: Int,
        maxLines: Int,
        maxChars: Int,
        stopAtHeading: Boolean,
    ): Page {
        if (lines.isEmpty() || maxLines < 1 || maxChars < 1) return Page("", startLine, startLine - 1)
        val start = startLine.coerceAtLeast(1)
        if (start > lines.size) return Page("", start, start - 1)
        return takeSequence(lines.asSequence(), start, maxLines, maxChars, stopAtHeading)
    }

    /** Streaming line-range reader over a line sequence. */
    fun takeSequence(
        lines: Sequence<String>,
        startLine: Int,
        maxLines: Int,
        maxChars: Int,
        stopAtHeading: Boolean,
    ): Page {
        if (maxLines < 1 || maxChars < 1) return Page("", startLine, startLine - 1)
        val start = startLine.coerceAtLeast(1)
        val iterator = lines.iterator()
        var index = 0
        while (index < start - 1) {
            if (!iterator.hasNext()) return Page("", start, start - 1)
            iterator.next()
            index++
        }
        if (!iterator.hasNext()) return Page("", start, start - 1)
        val body = StringBuilder()
        var taken = 0
        var fence = false
        var truncated = false
        while (iterator.hasNext() && taken < maxLines) {
            val row = iterator.next()
            val opensFence = row.startsWith("```")
            if (stopAtHeading && taken > 0 && !fence && !opensFence && isHeading(row)) break
            if (opensFence) fence = !fence
            val separator = if (body.isEmpty()) 0 else 1
            if (body.length + separator + row.length > maxChars) {
                val room = maxChars - body.length - separator
                if (body.isEmpty() && room > 0) {
                    body.append(row.take(room))
                    index++
                }
                truncated = true
                break
            }
            if (body.isNotEmpty()) body.append('\n')
            body.append(row)
            index++
            taken++
        }
        return Page(body.toString(), start, index, truncated)
    }

    private fun isHeading(line: String): Boolean =
        HEADING.containsMatchIn(line) && !PAGE_HEADING.matches(line)

    private fun snippet(line: String, at: Int, needleLength: Int): String {
        val width = 160
        val start = (at - width / 2).coerceAtLeast(0)
        var end = (at + needleLength + width / 2).coerceAtMost(line.length)
        if (end - start > width) end = (start + width).coerceAtMost(line.length)
        val prefix = if (start > 0) "\u2026" else ""
        val suffix = if (end < line.length) "\u2026" else ""
        return prefix + line.substring(start, end) + suffix
    }

    private fun normalize(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')
}
