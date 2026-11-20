package org.bindx.chat.tools

import java.io.IOException

/**
 * List, read, and search stay inside the granted tree. Write and edit build a
 * proposal and change nothing until [apply].
 */
internal object WorkspaceTools {
    const val NO_FOLDER = "No workspace folder is chosen."
    const val NEEDS_CONFIRM = "This change needs confirmation."
    const val LEAVES = "That path leaves the workspace."

    const val LIST_CAP = 200
    const val READ_CAP = 12_000
    const val WRITE_CAP = 12_000
    const val READ_BYTES = 256 * 1024
    const val SEARCH_FILES = 200
    const val SEARCH_HITS = 8
    private const val SNIPPET = 160
    private const val PREVIEW_SIDE = 400

    fun list(root: WorkspaceEntry, arguments: String): ToolRun = guard {
        when (val located = locate(root, pathOf(arguments))) {
            is Located.Bad -> fail(located.message)
            is Located.Absent -> fail("That folder is not in the workspace.")
            is Located.At -> {
                if (!located.entry.isDirectory) return@guard fail("That path is a file.")
                val glob = SpokeToolRunner.stringField(arguments, "glob", "pattern")?.trim().orEmpty()
                val rootRelative = WorkspacePaths.segments(pathOf(arguments)).orEmpty().joinToString("/")
                val children = located.entry.children().sortedWith(childOrder)
                if (children.isEmpty()) return@guard ToolRun("This folder is empty.", error = false)
                if (glob.isEmpty()) {
                    val lines = children.take(LIST_CAP).map { child ->
                        if (child.isDirectory) "${child.name}/" else child.name
                    }
                    val more = if (children.size > LIST_CAP) "\nMore entries are in this folder." else ""
                    return@guard ToolRun(lines.joinToString("\n") + more, error = false)
                }
                val matches = ArrayList<String>()
                var extra = false
                fun add(shown: String) {
                    if (extra) return
                    if (matches.size == LIST_CAP) {
                        extra = true
                        return
                    }
                    matches.add(shown)
                }
                fun walk(entry: WorkspaceEntry, relative: String) {
                    if (extra) return
                    for (child in entry.children().sortedWith(childOrder)) {
                        if (extra) return
                        val childPath = if (relative.isEmpty()) child.name else "$relative/${child.name}"
                        if (globMatches(glob, childPath)) {
                            add(if (child.isDirectory) "$childPath/" else childPath)
                        }
                        if (child.isDirectory && glob.contains("**")) walk(child, childPath)
                    }
                }
                walk(located.entry, rootRelative)
                if (matches.isEmpty()) return@guard ToolRun("No names match that pattern.", error = false)
                val more = if (extra) "\nMore entries are in this folder." else ""
                ToolRun(matches.joinToString("\n") + more, error = false)
            }
        }
    }

    fun read(
        root: WorkspaceEntry,
        arguments: String,
        budget: ResultCaps.Budget = ResultCaps.forWindow(0),
    ): ToolRun = guard {
        val path = pathOf(arguments)
        if (path.isEmpty()) return@guard fail("Say which file to read.")
        val offset = when (val parsed = SpokeToolRunner.positiveInt(arguments, "offset", "offset_line")) {
            ParsedInt.Absent -> 1
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return@guard fail("offset starts at 1.")
        }
        val maxLines = when (val parsed = SpokeToolRunner.positiveInt(arguments, "limit", "max_lines")) {
            ParsedInt.Absent -> null
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return@guard fail("limit is a positive number.")
        }
        when (val located = locate(root, path)) {
            is Located.Bad -> fail(located.message)
            is Located.Absent -> fail("That file is not in the workspace.")
            is Located.At -> {
                if (located.entry.isDirectory) return@guard fail("That path is a folder.")
                when (val text = readSource(located.entry)) {
                    FileText.Binary -> fail("That file is not text.")
                    is FileText.Ok -> {
                        if (text.body.isEmpty()) {
                            return@guard ToolRun("[${canonical(path)} \u2014 empty file]", error = false)
                        }
                        pageOf(
                            path,
                            text.body,
                            offset,
                            maxLines,
                            text.cut,
                            budget.textChars,
                            located.entry.byteLength(),
                        )
                    }
                }
            }
        }
    }

    fun search(
        root: WorkspaceEntry,
        arguments: String,
        budget: ResultCaps.Budget = ResultCaps.forWindow(0),
    ): ToolRun = guard {
        val query = patternOf(arguments)
        if (query.isEmpty()) return@guard fail("Say what to look for.")
        val include = SpokeToolRunner.stringField(arguments, "include")?.trim().orEmpty()
        val ignoreCase = SpokeToolRunner.flag(arguments, true, "ignore_case")
        val matcher = compilePattern(query, ignoreCase)
        val path = pathOf(arguments)
        val start = when (val located = locate(root, path)) {
            is Located.Bad -> return@guard fail(located.message)
            is Located.Absent -> return@guard fail("That folder is not in the workspace.")
            is Located.At -> located.entry
        }
        val hits = ArrayList<String>()
        var extra = 0
        var files = 0
        var stopped = false
        val rootRelative = WorkspacePaths.segments(path).orEmpty().joinToString("/")
        fun walk(entry: WorkspaceEntry, relative: String) {
            if (stopped) return
            if (entry.isDirectory) {
                for (child in entry.children().sortedWith(childOrder)) {
                    val childPath = if (relative.isEmpty()) child.name else "$relative/${child.name}"
                    walk(child, childPath)
                }
                return
            }
            if (include.isNotEmpty() && !globMatches(include, relative)) return
            if (files >= SEARCH_FILES) {
                stopped = true
                return
            }
            files++
            val text = try {
                readSource(entry)
            } catch (_: IOException) {
                return
            }
            if (text !is FileText.Ok) return
            text.body.split('\n').forEachIndexed { index, line ->
                if (stopped) return@forEachIndexed
                val found = matcher.find(line) ?: return@forEachIndexed
                if (hits.size == budget.searchHits) {
                    extra++
                    return@forEachIndexed
                }
                hits.add("$relative:${index + 1}: ${snippet(line, found.range.first, found.value.length)}")
            }
        }
        walk(start, rootRelative)
        if (hits.isEmpty()) {
            val where = if (rootRelative.isEmpty()) "the workspace" else "\"${ToolRoundText.oneLine(rootRelative)}\""
            val stop = if (stopped) " Stopped after $SEARCH_FILES files." else ""
            return@guard ToolRun(
                "No file in $where contains \"${ToolRoundText.oneLine(query)}\".$stop",
                error = false,
            )
        }
        if (extra > 0) hits.add(DocumentText.moreMatches(extra) + " Narrow the words.")
        if (stopped) hits.add("Stopped after $SEARCH_FILES files.")
        ToolRun(clipResult(hits.joinToString("\n"), budget.textChars), error = false)
    }

    fun proposeWrite(root: WorkspaceEntry, arguments: String): WorkspacePlan = guardPlan {
        val path = pathOf(arguments)
        if (path.isEmpty()) return@guardPlan WorkspacePlan.Failed(fail("Say which file to write."))
        val content = SpokeToolRunner.stringField(arguments, "content")
            ?: return@guardPlan WorkspacePlan.Failed(fail("Say the text to write."))
        if (content.length > WRITE_CAP) {
            return@guardPlan WorkspacePlan.Failed(fail("The text is longer than $WRITE_CAP characters."))
        }
        when (val located = locate(root, path)) {
            is Located.Bad -> WorkspacePlan.Failed(fail(located.message))
            is Located.At -> {
                if (located.entry.isDirectory) {
                    WorkspacePlan.Failed(fail("That path is a folder."))
                } else {
                    WorkspacePlan.Ready(writeProposal(path, content, creates = false))
                }
            }
            is Located.Absent -> WorkspacePlan.Ready(writeProposal(path, content, creates = true))
        }
    }

    fun proposeEdit(root: WorkspaceEntry, arguments: String): WorkspacePlan = guardPlan {
        val path = pathOf(arguments)
        if (path.isEmpty()) return@guardPlan WorkspacePlan.Failed(fail("Say which file to edit."))
        val replaceAll = SpokeToolRunner.flag(arguments, false, "replace_all", "replaceAll")
        val old = SpokeToolRunner.stringField(arguments, "old", "old_string", "old_str", "oldText", "old_text")
            ?: return@guardPlan WorkspacePlan.Failed(fail("Say the passage to replace."))
        if (old.isEmpty()) return@guardPlan WorkspacePlan.Failed(fail("Say the passage to replace."))
        val replacement = SpokeToolRunner.stringField(arguments, "new", "new_string", "new_str", "newText", "new_text")
            ?: return@guardPlan WorkspacePlan.Failed(fail("Say the replacement text."))
        passageCap(old, replacement)?.let { return@guardPlan WorkspacePlan.Failed(fail(it)) }
        when (val located = locate(root, path)) {
            is Located.Bad -> WorkspacePlan.Failed(fail(located.message))
            is Located.Absent -> WorkspacePlan.Failed(fail("That file is not in the workspace."))
            is Located.At -> {
                if (located.entry.isDirectory) return@guardPlan WorkspacePlan.Failed(fail("That path is a folder."))
                when (val text = readSource(located.entry)) {
                    FileText.Binary -> WorkspacePlan.Failed(fail("That file is not text."))
                    is FileText.Ok -> {
                        if (text.cut) {
                            return@guardPlan WorkspacePlan.Failed(fail("This file is longer than $READ_BYTES bytes."))
                        }
                        val passage = matchedPassage(text.body, old, replacement)
                        val shown = canonical(path)
                        if (passage.count == 0) {
                            return@guardPlan WorkspacePlan.Failed(ToolRun(notFound(shown), error = true))
                        }
                        if (passage.count > 1 && !replaceAll) {
                            return@guardPlan WorkspacePlan.Failed(ToolRun(matchedMany(shown, passage.count), error = true))
                        }
                        val noun = if (passage.count == 1) "passage" else "passages"
                        WorkspacePlan.Ready(
                            WorkspaceProposal.Edit(
                                path = shown,
                                old = passage.text,
                                replacement = passage.replacement,
                                replaceAll = replaceAll,
                                detail = "Replaces ${passage.count} $noun in $shown.",
                                preview = "Old:\n${clip(passage.text)}\n\nNew:\n${clip(passage.replacement)}",
                            ),
                        )
                    }
                }
            }
        }
    }

    /** Writes the proposal. Call this only after the user allows it. */
    fun apply(root: WorkspaceEntry, proposal: WorkspaceProposal): ToolRun = guard {
        when (proposal) {
            is WorkspaceProposal.Write -> applyWrite(root, proposal)
            is WorkspaceProposal.Edit -> applyEdit(root, proposal)
        }
    }

    fun pathOf(arguments: String): String {
        val field = SpokeToolRunner.stringField(arguments, "path")
        if (field != null) return field.trim()
        val trimmed = arguments.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("{")) return ""
        return trimmed
    }

    fun queryOf(arguments: String): String = patternOf(arguments)

    fun patternOf(arguments: String): String {
        val field = SpokeToolRunner.stringField(arguments, "pattern", "query")
        if (field != null) return field.trim()
        val trimmed = arguments.trim()
        if (trimmed.startsWith("{")) return ""
        return trimmed
    }

    private fun applyWrite(root: WorkspaceEntry, proposal: WorkspaceProposal.Write): ToolRun {
        when (val located = locate(root, proposal.path)) {
            is Located.Bad -> return fail(located.message)
            is Located.At -> {
                if (located.entry.isDirectory) return fail("That path is a folder.")
                if (!located.entry.writeText(proposal.content)) return fail("Could not write that file.")
                return ToolRun("Replaced ${proposal.path}.", error = false)
            }
            is Located.Absent -> {
                var dir = located.parent
                for (name in located.dirs) {
                    val next = dir.child(name) ?: dir.addDirectory(name) ?: return fail("Could not create that folder.")
                    if (!next.isDirectory) return fail("That path is not a folder.")
                    dir = next
                }
                val file = dir.child(located.name) ?: dir.addFile(located.name) ?: return fail("Could not create that file.")
                if (file.isDirectory) return fail("That path is a folder.")
                if (!file.writeText(proposal.content)) return fail("Could not write that file.")
                return ToolRun("Created ${proposal.path}.", error = false)
            }
        }
    }

    private fun applyEdit(root: WorkspaceEntry, proposal: WorkspaceProposal.Edit): ToolRun {
        when (val located = locate(root, proposal.path)) {
            is Located.Bad -> return fail(located.message)
            is Located.Absent -> return fail("That file is not in the workspace.")
            is Located.At -> {
                if (located.entry.isDirectory) return fail("That path is a folder.")
                passageCap(proposal.old, proposal.replacement)?.let { return fail(it) }
                when (val text = readSource(located.entry)) {
                    FileText.Binary -> return fail("That file is not text.")
                    is FileText.Ok -> {
                        if (text.cut) return fail("This file is longer than $READ_BYTES bytes.")
                        val found = count(text.body, proposal.old)
                        if (found == 0) return ToolRun(notFound(proposal.path), error = true)
                        if (!proposal.replaceAll && found != 1) {
                            return ToolRun(matchedMany(proposal.path, found), error = true)
                        }
                        val updated = if (proposal.replaceAll) {
                            replaceAll(text.body, proposal.old, proposal.replacement)
                        } else {
                            replaceOnce(text.body, proposal.old, proposal.replacement)
                        }
                        if (!located.entry.writeText(updated)) return fail("Could not write that file.")
                        return ToolRun("Updated ${proposal.path}.", error = false)
                    }
                }
            }
        }
    }

    private fun writeProposal(path: String, content: String, creates: Boolean): WorkspaceProposal.Write {
        val shown = canonical(path)
        val action = if (creates) "Creates" else "Replaces"
        return WorkspaceProposal.Write(
            path = shown,
            content = content,
            creates = creates,
            detail = "$action $shown. ${sizeLabel(content)}.",
            preview = if (content.isEmpty()) "(empty)" else clip(content),
        )
    }

    private fun sizeLabel(content: String): String {
        val lines = if (content.isEmpty()) 0 else content.split('\n').size
        val bytes = content.toByteArray(Charsets.UTF_8).size
        val lineWord = if (lines == 1) "line" else "lines"
        val byteWord = if (bytes == 1) "byte" else "bytes"
        return "$lines $lineWord, $bytes $byteWord"
    }

    private fun canonical(path: String): String =
        WorkspacePaths.segments(path).orEmpty().joinToString("/")

    private fun locate(root: WorkspaceEntry, raw: String): Located {
        val segments = WorkspacePaths.segments(raw) ?: return Located.Bad(LEAVES)
        var current = root
        for ((index, name) in segments.withIndex()) {
            val child = current.child(name)
            val last = index == segments.lastIndex
            if (child == null) {
                if (!current.isDirectory) return Located.Bad("That path is not a folder.")
                val rest = segments.subList(index, segments.size)
                return Located.Absent(current, rest.dropLast(1), rest.last())
            }
            if (last) return Located.At(child)
            if (!child.isDirectory) return Located.Bad("That path is not a folder.")
            current = child
        }
        return Located.At(root)
    }

    /** Text through [READ_BYTES]. [FileText.Ok.cut] means the file continues past that. */
    private fun readSource(entry: WorkspaceEntry): FileText {
        val bytes = entry.readBytes(READ_BYTES + 1)
        val overBytes = bytes.size > READ_BYTES
        val data = if (overBytes) bytes.copyOf(READ_BYTES) else bytes
        if (data.any { it == 0.toByte() }) return FileText.Binary
        return FileText.Ok(String(data, Charsets.UTF_8), overBytes)
    }

    /** `old` and `new` stay inside [WRITE_CAP]. The surrounding file is not rewritten as a new document. */
    private fun passageCap(old: String, replacement: String): String? {
        if (old.length > WRITE_CAP) return "The passage is longer than $WRITE_CAP characters."
        if (replacement.length > WRITE_CAP) return "The replacement is longer than $WRITE_CAP characters."
        return null
    }

    private fun clipResult(text: String, cap: Int): String {
        if (text.length <= cap) return text
        return text.take(cap).trimEnd() + "\n\nCut to $cap characters."
    }

    /**
     * One range header, then `N|text` lines. The header is outside [cap].
     * The end line is the last line that contributed text, including a line cut to fit [cap].
     */
    private fun pageOf(
        path: String,
        text: String,
        offset: Int,
        maxLines: Int?,
        sourceCut: Boolean,
        cap: Int,
        byteCount: Long,
    ): ToolRun {
        val raw = text.split('\n')
        val lines = if (text.endsWith('\n') && raw.last().isEmpty()) raw.dropLast(1) else raw
        val start = offset.coerceAtLeast(1)
        if (start > lines.size) {
            val message = if (sourceCut) {
                pastTheRead(lines.size, byteCount)
            } else {
                "That file ends before line $start."
            }
            return ToolRun(message, error = false)
        }
        val stop = if (maxLines == null) lines.size else (start - 1 + maxLines).coerceAtMost(lines.size)
        val body = StringBuilder()
        var index = start - 1
        var charCut = false
        while (index < stop) {
            val row = "${index + 1}|${lines[index]}"
            val separator = if (body.isEmpty()) 0 else 1
            if (body.length + separator + row.length > cap) {
                val room = cap - body.length - separator
                if (body.isEmpty() && room > 0) {
                    body.append(row.take(room))
                    index++
                }
                charCut = true
                break
            }
            if (body.isNotEmpty()) body.append('\n')
            body.append(row)
            index++
        }
        val end = index
        val moreLines = end < lines.size
        val header = readHeader(canonical(path), start, end, lines.size, byteCount, cap, charCut, moreLines)
        val note = if (index >= lines.size && sourceCut) {
            "\n\n" + pastTheRead(lines.size, byteCount)
        } else {
            ""
        }
        return ToolRun(header + "\n" + body.toString() + note, error = false)
    }

    private fun readHeader(
        path: String,
        start: Int,
        end: Int,
        total: Int,
        byteCount: Long,
        cap: Int,
        charCut: Boolean,
        moreLines: Boolean,
    ): String {
        val size = if (byteCount > 0L) ", $byteCount bytes" else ""
        val next = end + 1
        val tail = when {
            charCut && moreLines ->
                " | truncated at $cap chars \u2014 call read_file with offset=$next to continue]"
            charCut -> " | truncated at $cap chars]"
            moreLines -> " | call read_file with offset=$next to continue]"
            else -> "]"
        }
        return "[$path \u2014 Lines $start-$end of $total$size$tail"
    }

    /** `glob` matches [text]. A pattern with no slash also matches the file name. `**` crosses folders. */
    private fun globMatches(glob: String, text: String): Boolean {
        if (globMatch(glob, text)) return true
        if (!glob.contains('/')) return globMatch(glob, text.substringAfterLast('/'))
        return false
    }

    private fun globMatch(glob: String, text: String): Boolean {
        val pattern = StringBuilder("^")
        var index = 0
        while (index < glob.length) {
            if (index + 1 < glob.length && glob[index] == '*' && glob[index + 1] == '*') {
                pattern.append(".*")
                index += 2
                if (index < glob.length && glob[index] == '/') index++
                continue
            }
            when (glob[index]) {
                '*' -> pattern.append("[^/]*")
                '?' -> pattern.append("[^/]")
                else -> pattern.append(Regex.escape(glob[index].toString()))
            }
            index++
        }
        pattern.append("$")
        return Regex(pattern.toString()).matches(text)
    }

    private fun pastTheRead(lines: Int, byteCount: Long): String {
        val size = if (byteCount > 0L) {
            " The file is $byteCount bytes."
        } else {
            " The file is longer than $READ_BYTES bytes."
        }
        return "This read stops at line $lines.$size This read kept the first $READ_BYTES bytes."
    }

    private fun notFound(path: String) =
        "old_string not found in $path. Read the file first to verify exact whitespace and indentation."

    private fun matchedMany(path: String, count: Int) =
        "old_string matched $count times in $path. Include more surrounding context lines to make it unique, or set replace_all=true."

    private fun compilePattern(pattern: String, ignoreCase: Boolean): Regex {
        val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
        return try {
            Regex(pattern, options)
        } catch (_: IllegalArgumentException) {
            Regex(Regex.escape(pattern), options)
        }
    }

    private data class PassageMatch(val text: String, val replacement: String, val count: Int)

    /** A copied read_file range header, including a truncation clause. */
    private val RANGE_HEADER = Regex("^\\[.+ \u2014 [Ll]ines \\d+[\u2013-]\\d+ of \\d+[^\\]]*\\]\\r?\\n")

    /** `N|text`, `N: text`, or a tab after the number. Blank lines are allowed around these. */
    private val LINE_PREFIX = Regex("""^\s*\d+(\||:\s|\t)""")

    /**
     * Header lines are not file text. A line-number prefix is removed only after an exact
     * match fails, and only when every non-blank line has one. [replacement] loses that
     * prefix only when its non-blank lines all have it too.
     */
    private fun matchedPassage(body: String, raw: String, replacement: String): PassageMatch {
        val old = RANGE_HEADER.replaceFirst(raw, "")
        val updated = RANGE_HEADER.replaceFirst(replacement, "")
        val direct = count(body, old)
        if (direct > 0) return PassageMatch(old, updated, direct)
        if (!numberedCopy(old)) return PassageMatch(old, updated, 0)
        val stripped = stripLinePrefixes(old)
        if (stripped.isEmpty()) return PassageMatch(old, updated, 0)
        val strippedCount = count(body, stripped)
        if (strippedCount == 0) return PassageMatch(old, updated, 0)
        val cleaned = if (numberedCopy(updated)) stripLinePrefixes(updated) else updated
        return PassageMatch(stripped, cleaned, strippedCount)
    }

    /** True when there is passage text and every non-blank line starts with [LINE_PREFIX]. */
    private fun numberedCopy(raw: String): Boolean {
        var saw = false
        for (line in splitLines(raw)) {
            if (line.isBlank()) continue
            if (!LINE_PREFIX.containsMatchIn(line)) return false
            saw = true
        }
        return saw
    }

    private fun stripLinePrefixes(raw: String): String =
        splitLines(raw).joinToString("\n") { LINE_PREFIX.replaceFirst(it, "") }

    private fun splitLines(raw: String): List<String> =
        raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')

    private fun count(text: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var found = 0
        var from = 0
        while (from <= text.length - needle.length) {
            val at = text.indexOf(needle, from)
            if (at < 0) break
            found++
            from = at + needle.length
        }
        return found
    }

    private fun replaceOnce(text: String, old: String, replacement: String): String {
        val at = text.indexOf(old)
        if (at < 0) return text
        return text.substring(0, at) + replacement + text.substring(at + old.length)
    }

    private fun replaceAll(text: String, old: String, replacement: String): String {
        if (old.isEmpty()) return text
        val out = StringBuilder()
        var from = 0
        while (from <= text.length - old.length) {
            val at = text.indexOf(old, from)
            if (at < 0) break
            out.append(text, from, at)
            out.append(replacement)
            from = at + old.length
        }
        out.append(text, from, text.length)
        return out.toString()
    }

    private fun snippet(line: String, at: Int, needleLength: Int): String {
        val start = (at - SNIPPET / 2).coerceAtLeast(0)
        var end = (at + needleLength + SNIPPET / 2).coerceAtMost(line.length)
        if (end - start > SNIPPET) end = (start + SNIPPET).coerceAtMost(line.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < line.length) "…" else ""
        return prefix + line.substring(start, end) + suffix
    }

    private fun clip(text: String): String {
        if (text.length <= PREVIEW_SIDE) return text
        return text.take(PREVIEW_SIDE) + "…"
    }

    private fun fail(message: String) = ToolRun(message, error = true)

    private fun guard(block: () -> ToolRun): ToolRun = try {
        block()
    } catch (_: IOException) {
        fail("Could not read the workspace.")
    } catch (_: SecurityException) {
        fail("The workspace folder is no longer granted.")
    }

    private fun guardPlan(block: () -> WorkspacePlan): WorkspacePlan = try {
        block()
    } catch (_: IOException) {
        WorkspacePlan.Failed(fail("Could not read the workspace."))
    } catch (_: SecurityException) {
        WorkspacePlan.Failed(fail("The workspace folder is no longer granted."))
    }

    private val childOrder = compareBy<WorkspaceEntry> { !it.isDirectory }.thenBy { it.name.lowercase() }
}

internal object WorkspacePaths {
    fun segments(raw: String): List<String>? {
        val trimmed = raw.trim().replace('\\', '/')
        if (trimmed.length > 512) return null
        // A leading slash or ./ is the workspace root. .. and a colon still leave the tree.
        if (trimmed.contains(':')) return null
        if (trimmed.contains('\u0000')) return null
        if (trimmed.isEmpty() || trimmed == ".") return emptyList()
        val kept = ArrayList<String>()
        for (part in trimmed.split('/')) {
            if (part.isEmpty() || part == ".") continue
            if (part == "..") return null
            kept.add(part)
        }
        return kept
    }
}

internal sealed class Located {
    data class At(val entry: WorkspaceEntry) : Located()
    data class Absent(val parent: WorkspaceEntry, val dirs: List<String>, val name: String) : Located()
    data class Bad(val message: String) : Located()
}

private sealed class FileText {
    data class Ok(val body: String, val cut: Boolean) : FileText()
    data object Binary : FileText()
}

internal sealed class WorkspacePlan {
    data class Ready(val proposal: WorkspaceProposal) : WorkspacePlan()
    data class Failed(val run: ToolRun) : WorkspacePlan()
}

/** A change the user still has to allow. Building one does not touch the file. */
internal sealed class WorkspaceProposal {
    abstract val path: String
    abstract val detail: String
    abstract val preview: String
    val title: String
        get() = when (this) {
            is Write -> "Write file"
            is Edit -> "Edit file"
        }

    data class Write(
        override val path: String,
        val content: String,
        val creates: Boolean,
        override val detail: String,
        override val preview: String,
    ) : WorkspaceProposal()

    data class Edit(
        override val path: String,
        val old: String,
        val replacement: String,
        val replaceAll: Boolean = false,
        override val detail: String,
        override val preview: String,
    ) : WorkspaceProposal()
}
