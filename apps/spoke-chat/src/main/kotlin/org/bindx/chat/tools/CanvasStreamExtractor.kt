package org.bindx.chat.tools

/**
 * Extracts readable code/HTML from streaming (potentially incomplete) JSON arguments of
 * `canvas_write` and `canvas_edit` tool calls so the UI can render a live code block while
 * the model is still generating the tool call (`SPOKE-28.3`).
 */
internal object CanvasStreamExtractor {
    fun isCanvasDraftTool(name: String?): Boolean =
        name == SpokeTools.CANVAS_WRITE.functionName || name == SpokeTools.CANVAS_EDIT.functionName

    /**
     * Stitches rolling tail previews (e.g. Binder-capped `takeLast(3_500)` updates) onto the
     * accumulated argument buffer so the full draft remains scrollable from line 1.
     */
    fun mergePreview(existing: String, incoming: String): String {
        if (existing.isEmpty()) return incoming
        if (incoming.isEmpty()) return existing
        if (incoming.startsWith(existing)) return incoming
        if (existing.endsWith(incoming)) return existing

        val anchorLen = minOf(64, incoming.length / 2)
        if (anchorLen > 0) {
            val anchor = incoming.substring(0, anchorLen)
            val searchStart = (existing.length - incoming.length).coerceAtLeast(0)
            var pos = existing.indexOf(anchor, startIndex = searchStart)
            while (pos >= 0 && pos < existing.length) {
                val overlap = existing.length - pos
                if (overlap <= incoming.length && existing.regionMatches(pos, incoming, 0, overlap)) {
                    return existing + incoming.substring(overlap)
                }
                pos = existing.indexOf(anchor, startIndex = pos + 1)
            }
        }
        return incoming
    }

    private val numberedLineRegex = Regex("""^\d+\|""")

    /**
     * Strips the `[index.html ...]` range header, `N|` line-number prefixes, and trailing
     * pagination note from a `canvas_read` tool result so it renders cleanly in a code block.
     */
    fun extractReadPreview(result: String): Pair<String?, String> {
        val rawLines = result.lines()
        if (rawLines.isEmpty()) return null to ""
        var start = 0
        val header = if (rawLines.first().startsWith("[index.html") && rawLines.first().endsWith("]")) {
            start = 1
            rawLines.first()
        } else {
            null
        }
        val codeLines = ArrayList<String>(rawLines.size)
        for (i in start until rawLines.size) {
            val line = rawLines[i]
            if (line.startsWith("More lines follow")) break
            if (numberedLineRegex.containsMatchIn(line)) {
                codeLines.add(line.replaceFirst(numberedLineRegex, ""))
            } else if (line.isNotEmpty() || codeLines.isNotEmpty()) {
                codeLines.add(line)
            }
        }
        return header to codeLines.joinToString("\n").trimEnd('\n')
    }

    /**
     * Extracts the best previewable code text from complete or partial JSON [arguments].
     */
    fun extractCodePreview(toolName: String?, arguments: String?): String {
        val raw = arguments.orEmpty()
        if (raw.isBlank()) return ""
        return when (toolName) {
            SpokeTools.CANVAS_WRITE.functionName -> {
                extractJsonStringField(raw, "content")
                    ?: extractJsonStringField(raw, "html")
                    ?: extractJsonStringField(raw, "code")
                    ?: decodeTruncatedJsonStringTail(raw)
                    ?: raw
            }

            SpokeTools.CANVAS_EDIT.functionName -> {
                val oldText = extractJsonStringField(raw, "old_text")
                    ?: extractJsonStringField(raw, "old_string")
                val newText = extractJsonStringField(raw, "new_text")
                    ?: extractJsonStringField(raw, "new_string")
                when {
                    !newText.isNullOrEmpty() && !oldText.isNullOrEmpty() ->
                        buildString {
                            oldText.lines().forEach { append("- ").append(it).append('\n') }
                            newText.lines().forEach { append("+ ").append(it).append('\n') }
                        }.trimEnd('\n')

                    !newText.isNullOrEmpty() -> newText
                    !oldText.isNullOrEmpty() -> oldText
                    else -> decodeTruncatedJsonStringTail(raw) ?: raw
                }
            }

            else -> raw
        }
    }

    /**
     * Incrementally decodes a JSON string value for [fieldName] even when the closing quote
     * or closing brace has not arrived yet.
     */
    internal fun extractJsonStringField(json: String, fieldName: String): String? {
        val needle = "\"$fieldName\""
        val keyIdx = json.indexOf(needle)
        if (keyIdx < 0) return null
        var i = keyIdx + needle.length
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length || json[i] != ':') return null
        i++
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length || json[i] != '"') return null
        return decodeJsonStringBody(json, i + 1)
    }

    /**
     * Decodes a head-truncated JSON string tail (when Binder preview capping slices off the
     * opening `{"content":"` header) so live streaming stays multi-line instead of collapsing
     * into raw single-line JSON escapes.
     */
    internal fun decodeTruncatedJsonStringTail(raw: String): String? {
        if (raw.isEmpty()) return null
        val trimmed = raw.trimStart()
        if (trimmed.startsWith("{") && !raw.contains("\\n")) return null
        val start = if (raw[0] == '"') 1 else 0
        val decoded = decodeJsonStringBody(raw, start)
        val firstNewline = decoded.indexOf('\n')
        return if (firstNewline >= 0 && firstNewline < decoded.lastIndex) {
            decoded.substring(firstNewline + 1)
        } else {
            decoded
        }
    }

    private fun decodeJsonStringBody(json: String, startIndex: Int): String {
        var i = startIndex
        val out = StringBuilder()
        while (i < json.length) {
            val ch = json[i]
            if (ch == '"') {
                return out.toString()
            }
            if (ch == '\\') {
                if (i + 1 >= json.length) break // trailing incomplete escape at stream end
                when (val esc = json[i + 1]) {
                    '"' -> { out.append('"'); i += 2 }
                    '\\' -> { out.append('\\'); i += 2 }
                    '/' -> { out.append('/'); i += 2 }
                    'n' -> { out.append('\n'); i += 2 }
                    'r' -> { out.append('\r'); i += 2 }
                    't' -> { out.append('\t'); i += 2 }
                    'b' -> { out.append('\b'); i += 2 }
                    'f' -> { out.append('\u000C'); i += 2 }
                    'u' -> {
                        if (i + 5 < json.length) {
                            val hex = json.substring(i + 2, i + 6)
                            val code = hex.toIntOrNull(16)
                            if (code != null) out.append(code.toChar())
                            i += 6
                        } else {
                            break // incomplete \uXXXX at stream end
                        }
                    }
                    else -> { out.append(esc); i += 2 }
                }
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString()
    }
}
