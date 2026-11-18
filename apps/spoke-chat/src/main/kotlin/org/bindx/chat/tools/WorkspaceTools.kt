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
                val children = located.entry.children().sortedWith(childOrder)
                if (children.isEmpty()) return@guard ToolRun("This folder is empty.", error = false)
                val lines = children.take(LIST_CAP).map { child ->
                    if (child.isDirectory) "${child.name}/" else child.name
                }
                val more = if (children.size > LIST_CAP) "\nMore entries are in this folder." else ""
                ToolRun(lines.joinToString("\n") + more, error = false)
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
        val offset = when (val parsed = argInt(arguments, "offset_line")) {
            ArgInt.Absent -> 1
            is ArgInt.Ok -> parsed.value
            ArgInt.Bad -> return@guard fail("offset_line starts at 1.")
        }
        val maxLines = when (val parsed = argInt(arguments, "max_lines")) {
            ArgInt.Absent -> null
            is ArgInt.Ok -> parsed.value
            ArgInt.Bad -> return@guard fail("max_lines is a positive number.")
        }
        when (val located = locate(root, path)) {
            is Located.Bad -> fail(located.message)
            is Located.Absent -> fail("That file is not in the workspace.")
            is Located.At -> {
                if (located.entry.isDirectory) return@guard fail("That path is a folder.")
                when (val text = readSource(located.entry)) {
                    FileText.Binary -> fail("That file is not text.")
                    is FileText.Ok -> {
                        if (text.body.isEmpty()) return@guard ToolRun("This file is empty.", error = false)
                        pageOf(text.body, offset, maxLines, text.cut, budget.textChars)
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
        val query = queryOf(arguments)
        if (query.isEmpty()) return@guard fail("Say what to look for.")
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
            val needle = query.lowercase()
            text.body.split('\n').forEachIndexed { index, line ->
                if (stopped) return@forEachIndexed
                val at = line.lowercase().indexOf(needle)
                if (at < 0) return@forEachIndexed
                if (hits.size == budget.searchHits) {
                    extra++
                    return@forEachIndexed
                }
                hits.add("$relative:${index + 1}: ${snippet(line, at, needle.length)}")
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
        if (extra > 0) hits.add("More lines match. Narrow the words.")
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
        val old = SpokeToolRunner.stringField(arguments, "old_string", "old_str", "old")
            ?: return@guardPlan WorkspacePlan.Failed(fail("Say the passage to replace."))
        if (old.isEmpty()) return@guardPlan WorkspacePlan.Failed(fail("Say the passage to replace."))
        val replacement = SpokeToolRunner.stringField(arguments, "new_string", "new_str", "new")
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
                        if (passage.count == 0) {
                            return@guardPlan WorkspacePlan.Failed(fail("That passage is not in the file."))
                        }
                        if (passage.count > 1) {
                            return@guardPlan WorkspacePlan.Failed(
                                fail("That passage occurs more than once. Include more of the file."),
                            )
                        }
                        val shown = canonical(path)
                        WorkspacePlan.Ready(
                            WorkspaceProposal.Edit(
                                path = shown,
                                old = passage.text,
                                replacement = passage.replacement,
                                detail = "Replaces one passage in $shown.",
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

    fun queryOf(arguments: String): String {
        val field = SpokeToolRunner.stringField(arguments, "query")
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
                        if (count(text.body, proposal.old) != 1) {
                            return fail("That passage is not in the file once.")
                        }
                        val updated = replaceOnce(text.body, proposal.old, proposal.replacement)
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

    private fun pageOf(text: String, offset: Int, maxLines: Int?, sourceCut: Boolean, cap: Int): ToolRun {
        val raw = text.split('\n')
        val lines = if (text.endsWith('\n') && raw.last().isEmpty()) raw.dropLast(1) else raw
        if (offset > lines.size) {
            val message = if (sourceCut) {
                "This read stops at line ${lines.size}. The file is longer than $READ_BYTES bytes."
            } else {
                "That file ends before line $offset."
            }
            return ToolRun(message, error = false)
        }
        val stop = if (maxLines == null) lines.size else (offset - 1 + maxLines).coerceAtMost(lines.size)
        val out = StringBuilder()
        var index = offset - 1
        var truncated = false
        while (index < stop) {
            val row = "${index + 1}|${lines[index]}"
            val extra = row.length + if (out.isEmpty()) 0 else 1
            if (out.length + extra > cap) {
                if (out.isEmpty()) out.append(row.take(cap))
                truncated = true
                break
            }
            if (out.isNotEmpty()) out.append('\n')
            out.append(row)
            index++
        }
        val note = when {
            truncated -> "\n\nCut to $cap characters."
            index >= lines.size && sourceCut ->
                "\n\nThis read stops at line ${lines.size}. The file is longer than $READ_BYTES bytes."
            else -> ""
        }
        return ToolRun(out.toString() + note, error = false)
    }

    /** A positive JSON integer, or [ArgInt.Absent] when the field is missing. */
    private fun argInt(arguments: String, key: String): ArgInt {
        val raw = SpokeToolRunner.stringField(arguments, key)?.trim() ?: return ArgInt.Absent
        val value = raw.toIntOrNull() ?: return ArgInt.Bad
        if (value < 1) return ArgInt.Bad
        return ArgInt.Ok(value)
    }

    private data class PassageMatch(val text: String, val replacement: String, val count: Int)

    private val READ_PREFIX = Regex("""^\d+\|""")

    /**
     * A read_file line is N|text. When that numbered copy is not in the file and every
     * line of [raw] has the prefix, the prefix is not part of the passage. The same
     * prefix is removed from [replacement] before the approval preview.
     */
    private fun matchedPassage(body: String, raw: String, replacement: String): PassageMatch {
        val direct = count(body, raw)
        if (direct > 0) return PassageMatch(raw, replacement, direct)
        val stripped = stripReadPrefixes(raw)
        if (stripped.isNullOrEmpty()) return PassageMatch(raw, replacement, 0)
        val strippedCount = count(body, stripped)
        if (strippedCount == 0) return PassageMatch(raw, replacement, 0)
        return PassageMatch(stripped, stripPresentPrefixes(replacement), strippedCount)
    }

    /** Null unless every line matches a read_file line prefix. */
    private fun stripReadPrefixes(raw: String): String? {
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        if (lines.isEmpty() || lines.any { !READ_PREFIX.containsMatchIn(it) }) return null
        return lines.joinToString("\n") { READ_PREFIX.replaceFirst(it, "") }
    }

    private fun stripPresentPrefixes(raw: String): String {
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        return lines.joinToString("\n") { line ->
            if (READ_PREFIX.containsMatchIn(line)) READ_PREFIX.replaceFirst(line, "") else line
        }
    }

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
        if (trimmed.startsWith("/") || trimmed.contains(':')) return null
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

private sealed class ArgInt {
    data object Absent : ArgInt()
    data object Bad : ArgInt()
    data class Ok(val value: Int) : ArgInt()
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
        override val detail: String,
        override val preview: String,
    ) : WorkspaceProposal()
}
