package org.bindx.chat.tools

/**
 * Optional headless smoke verifier plugged in by Phase 2 (`SPOKE-28.2`).
 * Returns a short status suffix (e.g. "Check: OK (0 errors)." or "Check FAILED: ...") or null when skipped.
 */
internal fun interface CanvasSmokeChecker {
    fun verify(html: String): CanvasSmokeResult?
}

internal data class CanvasSmokeResult(
    val summary: String,
    val hasErrors: Boolean = false,
    val blockedHosts: List<String> = emptyList(),
)

/**
 * Tool handlers for the single-file (`index.html`) interactive canvas (`SPOKE-28.1`).
 */
internal object CanvasTools {
    const val NO_SESSION = "Canvas is not available in this chat."
    const val WRITE_CAP = 64_000
    const val SEARCH_HITS = 20
    private const val SNIPPET_CAP = 180

    fun promptNote(session: CanvasSession?): String {
        val active = session?.activeContextLine()
        return if (active != null) {
            "$active For interactive HTML/CSS/JS updates, inspect with canvas_read or canvas_search and apply targeted patches with canvas_edit rather than pasting full HTML in chat."
        } else {
            "When creating interactive HTML/CSS/JS demos meant for live preview and iteration, use canvas_write to create index.html instead of pasting full HTML in chat, then briefly summarize what you built."
        }
    }

    fun write(
        session: CanvasSession,
        arguments: String,
        smokeCheck: CanvasSmokeChecker? = null,
    ): ToolRun {
        val content = SpokeToolRunner.stringField(arguments, "content", "html", "code")
            ?: return ToolRun("Say the HTML content to write.", error = true)
        if (content.length > WRITE_CAP) {
            return ToolRun("The canvas content is longer than $WRITE_CAP characters.", error = true)
        }
        val label = SpokeToolRunner.stringField(arguments, "label", "summary")
        val outcome = session.writeDraft(content, label)
        val verb = if (outcome.created) "Created" else "Replaced"
        val lineWord = if (outcome.totalLines == 1) "line" else "lines"
        val delta = if (outcome.created) {
            "${outcome.totalLines} $lineWord, ${outcome.bytes} bytes"
        } else {
            "${outcome.totalLines} $lineWord, +${outcome.linesAdded}/-${outcome.linesRemoved}"
        }
        val checkSuffix = smokeCheck?.verify(content)?.summary?.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
        return ToolRun("$verb index.html draft ($delta).$checkSuffix", error = false)
    }

    fun edit(
        session: CanvasSession,
        arguments: String,
        smokeCheck: CanvasSmokeChecker? = null,
    ): ToolRun {
        val old = SpokeToolRunner.stringField(arguments, "old_text", "old_string", "old_str", "oldText", "old")
            ?: return ToolRun("Say the passage to replace.", error = true)
        val replacement = SpokeToolRunner.stringField(arguments, "new_text", "new_string", "new_str", "newText", "new")
            ?: return ToolRun("Say the replacement text.", error = true)
        if (old.length > WRITE_CAP || replacement.length > WRITE_CAP) {
            return ToolRun("The edit passage is longer than $WRITE_CAP characters.", error = true)
        }
        val replaceAll = SpokeToolRunner.flag(arguments, false, "replace_all", "replaceAll")
        return when (val outcome = session.editDraft(old, replacement, replaceAll)) {
            is CanvasEditOutcome.Failed -> ToolRun(outcome.message, error = true)
            is CanvasEditOutcome.Applied -> {
                val html = session.currentHtml().orEmpty()
                val checkSuffix = smokeCheck?.verify(html)?.summary?.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                val header = "Updated index.html draft (${outcome.totalLines} lines, +${outcome.linesAdded}/-${outcome.linesRemoved}).$checkSuffix"
                val body = if (outcome.snippet.isNotBlank()) "$header\n${outcome.snippet}" else header
                ToolRun(body, error = false)
            }
        }
    }

    fun read(
        session: CanvasSession,
        arguments: String,
        budget: ResultCaps.Budget = ResultCaps.forWindow(0),
    ): ToolRun {
        val version = when (val parsed = SpokeToolRunner.positiveInt(arguments, "version")) {
            ParsedInt.Absent -> null
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return ToolRun("version starts at 1.", error = true)
        }
        val html = if (version != null) {
            session.revision(version)?.html
                ?: return ToolRun("Canvas version v$version does not exist.", error = true)
        } else {
            session.currentHtml()
                ?: return ToolRun("The canvas is empty. Use canvas_write to create index.html first.", error = false)
        }
        if (html.isEmpty()) {
            return ToolRun("[index.html — empty canvas]", error = false)
        }
        val offset = when (val parsed = SpokeToolRunner.positiveInt(arguments, "offset", "offset_line")) {
            ParsedInt.Absent -> 1
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return ToolRun("offset starts at 1.", error = true)
        }
        val maxLines = when (val parsed = SpokeToolRunner.positiveInt(arguments, "limit", "max_lines")) {
            ParsedInt.Absent -> null
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return ToolRun("limit is a positive number.", error = true)
        }
        val lines = CanvasDiff.splitLines(html)
        val start = offset.coerceAtLeast(1)
        if (start > lines.size) {
            return ToolRun("index.html ends at line ${lines.size} (before line $start).", error = false)
        }
        val stop = if (maxLines == null) lines.size else (start - 1 + maxLines).coerceAtMost(lines.size)
        val cap = budget.textChars
        val body = StringBuilder()
        var index = start - 1
        var charCut = false
        while (index < stop) {
            val row = "${index + 1}|${lines[index]}"
            val sep = if (body.isEmpty()) 0 else 1
            if (body.length + sep + row.length > cap) {
                val room = cap - body.length - sep
                if (body.isEmpty() && room > 0) {
                    body.append(row.take(room))
                    index++
                }
                charCut = true
                break
            }
            if (sep > 0) body.append('\n')
            body.append(row)
            index++
        }
        val end = index.coerceAtLeast(start)
        val tag = if (version != null) "index.html v$version" else "index.html"
        val header = "[$tag — lines $start-$end of ${lines.size}]"
        val tail = if (end < lines.size) {
            val next = end + 1
            if (charCut) "\n\nMore lines follow (cut to $cap chars). Call canvas_read with offset=$next."
            else "\n\nMore lines follow. Call canvas_read with offset=$next."
        } else {
            ""
        }
        return ToolRun("$header\n$body$tail", error = false)
    }

    fun search(
        session: CanvasSession,
        arguments: String,
        budget: ResultCaps.Budget = ResultCaps.forWindow(0),
    ): ToolRun {
        val pattern = SpokeToolRunner.stringField(arguments, "pattern", "query")?.trim().orEmpty()
        if (pattern.isEmpty()) return ToolRun("Say what to search for in the canvas.", error = true)
        val html = session.currentHtml()
            ?: return ToolRun("The canvas is empty. Use canvas_write to create index.html first.", error = false)
        val ignoreCase = SpokeToolRunner.flag(arguments, true, "ignore_case", "ignoreCase")
        val regex = runCatching {
            val opts = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
            Regex(pattern, opts)
        }.getOrNull()
        val lines = CanvasDiff.splitLines(html)
        val hits = ArrayList<String>()
        var extra = false
        for ((idx, line) in lines.withIndex()) {
            val matched = if (regex != null) {
                regex.containsMatchIn(line)
            } else {
                line.contains(pattern, ignoreCase = ignoreCase)
            }
            if (matched) {
                if (hits.size >= SEARCH_HITS) {
                    extra = true
                    break
                }
                val clipped = if (line.length > SNIPPET_CAP) line.take(SNIPPET_CAP) + "…" else line
                hits.add("${idx + 1}|$clipped")
            }
        }
        if (hits.isEmpty()) return ToolRun("No matches for \"$pattern\" in index.html.", error = false)
        val more = if (extra) "\nMore matches exist. Narrow the pattern or use canvas_read." else ""
        val result = hits.joinToString("\n") + more
        val clipped = if (result.length > budget.textChars) {
            result.take(budget.textChars).trimEnd() + "\n\nCut to ${budget.textChars} characters."
        } else {
            result
        }
        return ToolRun(clipped, error = false)
    }

    fun snapshot(
        session: CanvasSession,
        arguments: String,
        messageId: String = "",
    ): ToolRun {
        val label = SpokeToolRunner.stringField(arguments, "label", "summary").orEmpty()
        val resetTo = when (val parsed = SpokeToolRunner.positiveInt(arguments, "reset_to_version", "base_version")) {
            ParsedInt.Absent -> null
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return ToolRun("reset_to_version starts at 1.", error = true)
        }
        return when (val outcome = session.snapshot(label = label, resetToVersion = resetTo, messageId = messageId)) {
            is CanvasSnapshotOutcome.Failed -> ToolRun(outcome.message, error = true)
            is CanvasSnapshotOutcome.Committed -> {
                val rev = outcome.revision
                val labelPart = if (rev.label.isNotBlank()) " (${rev.label})" else ""
                val resetPart = outcome.resetToVersion?.let { " Working draft reset to v$it." }.orEmpty()
                ToolRun("Saved canvas snapshot v${rev.version}$labelPart.${resetPart}", error = false)
            }
        }
    }
}
