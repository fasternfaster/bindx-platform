package org.bindx.chat.tools

import java.io.IOException

/**
 * List, read, and search stay inside the granted tree. Write and edit build a
 * proposal and change nothing until [apply].
 */
internal object WorkspaceTools {
    const val NO_FOLDER = "No workspace folder is chosen."
    const val DECLINED = "The user declined this change."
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

    fun read(root: WorkspaceEntry, arguments: String): ToolRun = guard {
        val path = pathOf(arguments)
        if (path.isEmpty()) return@guard fail("Say which file to read.")
        when (val located = locate(root, path)) {
            is Located.Bad -> fail(located.message)
            is Located.Absent -> fail("That file is not in the workspace.")
            is Located.At -> {
                if (located.entry.isDirectory) return@guard fail("That path is a folder.")
                when (val text = readCapped(located.entry)) {
                    FileText.Binary -> fail("That file is not text.")
                    is FileText.Ok -> {
                        if (text.body.isEmpty()) return@guard ToolRun("This file is empty.", error = false)
                        val note = if (text.cut) "\n\nCut to $READ_CAP characters." else ""
                        ToolRun(text.body + note, error = false)
                    }
                }
            }
        }
    }

    fun search(root: WorkspaceEntry, arguments: String): ToolRun = guard {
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
                readCapped(entry)
            } catch (_: IOException) {
                return
            }
            if (text !is FileText.Ok) return
            val needle = query.lowercase()
            text.body.split('\n').forEachIndexed { index, line ->
                if (stopped) return@forEachIndexed
                val at = line.lowercase().indexOf(needle)
                if (at < 0) return@forEachIndexed
                if (hits.size == SEARCH_HITS) {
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
        ToolRun(hits.joinToString("\n"), error = false)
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
        val old = SpokeToolRunner.stringField(arguments, "old")
            ?: return@guardPlan WorkspacePlan.Failed(fail("Say the passage to replace."))
        if (old.isEmpty()) return@guardPlan WorkspacePlan.Failed(fail("Say the passage to replace."))
        val replacement = SpokeToolRunner.stringField(arguments, "new")
            ?: return@guardPlan WorkspacePlan.Failed(fail("Say the replacement text."))
        when (val located = locate(root, path)) {
            is Located.Bad -> WorkspacePlan.Failed(fail(located.message))
            is Located.Absent -> WorkspacePlan.Failed(fail("That file is not in the workspace."))
            is Located.At -> {
                if (located.entry.isDirectory) return@guardPlan WorkspacePlan.Failed(fail("That path is a folder."))
                when (val text = readCapped(located.entry)) {
                    FileText.Binary -> WorkspacePlan.Failed(fail("That file is not text."))
                    is FileText.Ok -> {
                        if (text.cut) return@guardPlan WorkspacePlan.Failed(fail("This file is too large to edit."))
                        val count = count(text.body, old)
                        if (count == 0) return@guardPlan WorkspacePlan.Failed(fail("That passage is not in the file."))
                        if (count > 1) {
                            return@guardPlan WorkspacePlan.Failed(
                                fail("That passage occurs more than once. Include more of the file."),
                            )
                        }
                        val updated = replaceOnce(text.body, old, replacement)
                        if (updated.length > WRITE_CAP) {
                            return@guardPlan WorkspacePlan.Failed(fail("The text is longer than $WRITE_CAP characters."))
                        }
                        val shown = canonical(path)
                        WorkspacePlan.Ready(
                            WorkspaceProposal.Edit(
                                path = shown,
                                old = old,
                                replacement = replacement,
                                detail = "Replaces one passage in $shown.",
                                preview = "Old:\n${clip(old)}\n\nNew:\n${clip(replacement)}",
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
                when (val text = readCapped(located.entry)) {
                    FileText.Binary -> return fail("That file is not text.")
                    is FileText.Ok -> {
                        if (text.cut) return fail("This file is too large to edit.")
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
        return WorkspaceProposal.Write(
            path = shown,
            content = content,
            creates = creates,
            detail = if (creates) "Creates $shown." else "Replaces $shown.",
            preview = if (content.isEmpty()) "(empty)" else clip(content),
        )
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

    private fun readCapped(entry: WorkspaceEntry): FileText {
        val bytes = entry.readBytes(READ_BYTES + 1)
        val overBytes = bytes.size > READ_BYTES
        val data = if (overBytes) bytes.copyOf(READ_BYTES) else bytes
        if (data.any { it == 0.toByte() }) return FileText.Binary
        val text = String(data, Charsets.UTF_8)
        val cut = overBytes || text.length > READ_CAP
        val body = if (text.length > READ_CAP) text.take(READ_CAP) else text
        return FileText.Ok(body, cut)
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
