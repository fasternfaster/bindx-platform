package org.bindx.chat.tools

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceToolsTest {
    @Test
    fun pathsStayInsideTheWorkspace() {
        assertNull(WorkspacePaths.segments("../secret"))
        assertNull(WorkspacePaths.segments("notes/../../secret"))
        assertNull(WorkspacePaths.segments("C:/Windows"))
        assertNull(WorkspacePaths.segments("notes/\u0000secret"))
        assertEquals(listOf("etc", "passwd"), WorkspacePaths.segments("/etc/passwd"))
        assertEquals(listOf("src", "Main.kt"), WorkspacePaths.segments("/./src/Main.kt"))
        assertEquals(listOf("notes", "today.txt"), WorkspacePaths.segments("notes\\today.txt"))
        assertEquals(listOf("notes", "today.txt"), WorkspacePaths.segments("./notes/./today.txt"))
        assertEquals(emptyList<String>(), WorkspacePaths.segments("."))
    }

    @Test
    fun aParentPathDoesNotReadASibling() {
        val root = folder("root")
        file(root, "secret.txt", "hidden")
        val notes = root.subdir("notes")
        file(notes, "a.txt", "visible")
        val ran = WorkspaceTools.read(root, """{"path":"notes/../secret.txt"}""")
        assertTrue(ran.error)
        assertEquals(WorkspaceTools.LEAVES, ran.text)
    }

    @Test
    fun listIsOneFolderAndPutsDirectoriesFirst() {
        val root = folder("root")
        file(root, "b.txt", "b")
        root.subdir("a")
        assertEquals("a/\nb.txt", WorkspaceTools.list(root, "{}").text)
        assertEquals("This folder is empty.", WorkspaceTools.list(root, """{"path":"a"}""").text)
        val fileList = WorkspaceTools.list(root, """{"path":"b.txt"}""")
        assertTrue(fileList.error)
        assertEquals("That path is a file.", fileList.text)
    }

    @Test
    fun readCutsALongFileAndRefusesBinary() {
        val root = folder("root")
        file(root, "long.txt", "x".repeat(WorkspaceTools.READ_CAP + 1))
        val cut = WorkspaceTools.read(root, """{"path":"long.txt"}""")
        assertFalse(cut.error)
        val longHeader = rangeHeader(
            "long.txt",
            1,
            1,
            1,
            WorkspaceTools.READ_CAP + 1,
            " | truncated at ${WorkspaceTools.READ_CAP} chars",
        )
        assertTrue(cut.text.startsWith(longHeader + "\n"))
        assertEquals(WorkspaceTools.READ_CAP, cut.text.removePrefix(longHeader + "\n").length)
        assertTrue(cut.text.contains("1|"))
        file(root, "bin.dat", "hello\u0000")
        val binary = WorkspaceTools.read(root, """{"path":"bin.dat"}""")
        assertTrue(binary.error)
        assertEquals("That file is not text.", binary.text)
    }

    @Test
    fun readReturnsTheFileTextUnderALineRangeHeader() {
        val root = folder("root")
        file(root, "note.txt", "alpha\nbeta\ngamma\n")
        val start = WorkspaceTools.read(root, """{"path":"note.txt"}""")
        assertFalse(start.error)
        val noteBytes = "alpha\nbeta\ngamma\n".toByteArray(Charsets.UTF_8).size
        assertEquals(rangeHeader("note.txt", 1, 3, 3, noteBytes) + "\n1|alpha\n2|beta\n3|gamma", start.text)
        val page = WorkspaceTools.read(root, """{"path":"note.txt","offset":2,"limit":1}""")
        assertFalse(page.error)
        assertEquals(
            rangeHeader("note.txt", 2, 2, 3, noteBytes, " | call read_file with offset=3 to continue") + "\n2|beta",
            page.text,
        )
        val aliased = WorkspaceTools.read(root, """{"path":"/note.txt","offset_line":2,"max_lines":1}""")
        assertEquals(page.text, aliased.text)
        file(root, "empty.txt", "")
        val empty = WorkspaceTools.read(root, """{"path":"empty.txt"}""")
        assertFalse(empty.error)
        assertEquals("[empty.txt \u2014 empty file]", empty.text)
        val past = WorkspaceTools.read(root, """{"path":"note.txt","offset_line":4}""")
        assertFalse(past.error)
        assertEquals("That file ends before line 4.", past.text)
        val badOffset = WorkspaceTools.read(root, """{"path":"note.txt","offset_line":0}""")
        assertTrue(badOffset.error)
        assertEquals("offset starts at 1.", badOffset.text)
        val badLines = WorkspaceTools.read(root, """{"path":"note.txt","max_lines":"two"}""")
        assertTrue(badLines.error)
        assertEquals("limit is a positive number.", badLines.text)
        val viaRunner = SpokeToolRunner.run(
            "read_file",
            """{"path":"note.txt","offset":0}""",
            ToolTurnContext(workspace = root),
        )
        assertEquals("Error: offset starts at 1.", viaRunner.text)
        val edit = WorkspaceTools.proposeEdit(root, """{"path":"note.txt","old":"beta","new":"BETA"}""")
        assertTrue(edit is WorkspacePlan.Ready)

        val huge = "y".repeat(WorkspaceTools.READ_BYTES + 1)
        file(root, "huge.txt", huge)
        val beyond = WorkspaceTools.read(root, """{"path":"huge.txt","offset_line":2}""")
        assertFalse(beyond.error)
        assertEquals(
            "This read stops at line 1. The file is ${WorkspaceTools.READ_BYTES + 1} bytes. " +
                "This read kept the first ${WorkspaceTools.READ_BYTES} bytes.",
            beyond.text,
        )
    }

    @Test
    fun searchFindsALinePastTheOldCharacterCap() {
        val root = folder("root")
        file(root, "deep.txt", "x".repeat(WorkspaceTools.READ_CAP) + "\nneedle")
        val hit = WorkspaceTools.search(root, """{"query":"needle"}""")
        assertFalse(hit.error)
        assertEquals("deep.txt:2: needle", hit.text)
    }

    @Test
    fun searchFindsALineAndSkipsBinary() {
        val root = folder("root")
        val notes = root.subdir("notes")
        file(notes, "a.txt", "before\nhello world")
        file(notes, "bin.dat", "hello\u0000world")
        val hit = WorkspaceTools.search(root, """{"query":"hello","path":"notes"}""")
        assertFalse(hit.error)
        assertEquals("notes/a.txt:2: hello world", hit.text)
        val none = WorkspaceTools.search(root, """{"query":"missing"}""")
        assertFalse(none.error)
        assertTrue(none.text.contains("No file in the workspace"))
    }

    @Test
    fun aSmallerContextReadsAShorterPageAndFewerSearchHits() {
        val root = folder("root")
        file(root, "long.txt", "x".repeat(30_000))
        val full = SpokeToolRunner.run(
            "read_file",
            """{"path":"long.txt"}""",
            ToolTurnContext(workspace = root, contextTokens = 32_768),
        )
        assertEquals(WorkspaceTools.READ_CAP, pageBody(full.text).length)
        val short = SpokeToolRunner.run(
            "read_file",
            """{"path":"long.txt"}""",
            ToolTurnContext(workspace = root, contextTokens = 8_192),
        )
        assertFalse(short.error)
        assertTrue(short.text.startsWith("[long.txt \u2014 Lines 1-1 of 1, 30000 bytes | truncated at 6000 chars]\n"))
        assertEquals(6_000, pageBody(short.text).length)

        file(root, "hits.txt", (1..20).joinToString("\n") { "needle $it" })
        val all = WorkspaceTools.search(root, """{"query":"needle"}""", ResultCaps.forWindow(32_768))
        assertEquals(WorkspaceTools.SEARCH_HITS, all.text.lineSequence().count { it.startsWith("hits.txt:") })
        val fewer = WorkspaceTools.search(root, """{"query":"needle"}""", ResultCaps.forWindow(8_192))
        assertEquals(4, fewer.text.lineSequence().count { it.startsWith("hits.txt:") })
        assertTrue(fewer.text.contains("16 more lines match."))
    }

    @Test
    fun searchStopsAfterTheFileCap() {
        val root = folder("root")
        repeat(WorkspaceTools.SEARCH_FILES + 1) { index ->
            file(root, "f%03d.txt".format(index), if (index == WorkspaceTools.SEARCH_FILES) "needle" else "no")
        }
        val ran = WorkspaceTools.search(root, """{"query":"needle"}""")
        assertFalse(ran.text.contains("f200.txt"))
        assertTrue(ran.text.contains("Stopped after ${WorkspaceTools.SEARCH_FILES} files."))
    }

    @Test
    fun aProposalDoesNotChangeTheFileUntilApply() {
        val root = folder("root")
        val plan = WorkspaceTools.proposeWrite(root, """{"path":"notes/today.txt","content":"hello"}""")
        assertTrue(plan is WorkspacePlan.Ready)
        assertNull(root.child("notes"))
        val ready = plan as WorkspacePlan.Ready
        assertEquals("Creates notes/today.txt. 1 line, 5 bytes.", ready.proposal.detail)
        val wrote = WorkspaceTools.apply(root, ready.proposal)
        assertFalse(wrote.error)
        assertEquals("Created notes/today.txt.", wrote.text)
        val notes = root.child("notes") as MemoryEntry
        assertEquals("hello", (notes.child("today.txt") as MemoryEntry).text)

        val replace = WorkspaceTools.proposeWrite(root, """{"path":"notes/today.txt","content":"next"}""")
        assertEquals("Replaces notes/today.txt. 1 line, 4 bytes.", (replace as WorkspacePlan.Ready).proposal.detail)
        assertEquals("hello", (notes.child("today.txt") as MemoryEntry).text)
        WorkspaceTools.apply(root, replace.proposal)
        assertEquals("next", (notes.child("today.txt") as MemoryEntry).text)
    }

    @Test
    fun editReplacesOnePassageAndRefusesTwo() {
        val root = folder("root")
        val note = file(root, "a.txt", "hello world")
        val plan = WorkspaceTools.proposeEdit(
            root,
            """{"path":"a.txt","old":"world","new":"there"}""",
        )
        assertEquals("hello world", note.text)
        val ready = plan as WorkspacePlan.Ready
        assertTrue(ready.proposal.preview.contains("world"))
        assertEquals("Updated a.txt.", WorkspaceTools.apply(root, ready.proposal).text)
        assertEquals("hello there", note.text)

        file(root, "twice.txt", "a a")
        val twice = WorkspaceTools.proposeEdit(root, """{"path":"twice.txt","old":"a","new":"b"}""")
        assertTrue(twice is WorkspacePlan.Failed)
        assertEquals(
            "old_string matched 2 times in twice.txt. Include more surrounding context lines to make it unique, or set replace_all=true.",
            (twice as WorkspacePlan.Failed).run.text,
        )
        assertEquals("a a", (root.child("twice.txt") as MemoryEntry).text)
        val all = WorkspaceTools.proposeEdit(
            root,
            """{"path":"twice.txt","old_string":"a","new_string":"b","replace_all":true}""",
        )
        assertEquals("Updated twice.txt.", WorkspaceTools.apply(root, (all as WorkspacePlan.Ready).proposal).text)
        assertEquals("b b", (root.child("twice.txt") as MemoryEntry).text)
        val missingPassage = WorkspaceTools.proposeEdit(
            root,
            """{"path":"twice.txt","old_string":"nope","new_string":"x"}""",
        )
        assertEquals(
            "old_string not found in twice.txt. Read the file first to verify exact whitespace and indentation.",
            (missingPassage as WorkspacePlan.Failed).run.text,
        )

        val aliased = WorkspaceTools.proposeEdit(
            root,
            """{"path":"a.txt","old_string":"there","new_string":"world"}""",
        )
        WorkspaceTools.apply(root, (aliased as WorkspacePlan.Ready).proposal)
        assertEquals("hello world", note.text)
        val short = WorkspaceTools.proposeEdit(
            root,
            """{"path":"a.txt","old_str":"world","new_str":"WORLD"}""",
        )
        WorkspaceTools.apply(root, (short as WorkspacePlan.Ready).proposal)
        assertEquals("hello WORLD", note.text)

        file(root, "priority.txt", "aaa bbb")
        val preferred = WorkspaceTools.proposeEdit(
            root,
            """{"path":"priority.txt","old":"aaa","old_string":"bbb","new":"AAA","new_string":"BBB"}""",
        )
        WorkspaceTools.apply(root, (preferred as WorkspacePlan.Ready).proposal)
        assertEquals("AAA bbb", (root.child("priority.txt") as MemoryEntry).text)
    }

    @Test
    fun editStripsAReadFileLinePrefix() {
        val root = folder("root")
        val note = file(root, "a.txt", "hello\nworld")
        val numbered = WorkspaceTools.proposeEdit(
            root,
            """{"path":"a.txt","old_string":"1|hello\n2|world","new_string":"done"}""",
        )
        val ready = numbered as WorkspacePlan.Ready
        assertTrue(ready.proposal.preview.contains("hello\nworld"))
        assertFalse(ready.proposal.preview.contains("1|hello"))
        assertEquals("Updated a.txt.", WorkspaceTools.apply(root, ready.proposal).text)
        assertEquals("done", note.text)

        file(root, "c.txt", "hello\nworld")
        val numberedNew = WorkspaceTools.proposeEdit(
            root,
            """{"path":"c.txt","old_string":"1|hello\n2|world","new_string":"3|done"}""",
        )
        val strippedNew = numberedNew as WorkspacePlan.Ready
        val edit = strippedNew.proposal as WorkspaceProposal.Edit
        assertEquals("done", edit.replacement)
        assertFalse(edit.preview.contains("3|done"))
        assertEquals("Updated c.txt.", WorkspaceTools.apply(root, edit).text)
        assertEquals("done", (root.child("c.txt") as MemoryEntry).text)

        file(root, "literal.txt", "1|hello")
        val literal = WorkspaceTools.proposeEdit(
            root,
            """{"path":"literal.txt","old":"1|hello","new":"2|bye"}""",
        )
        val kept = (literal as WorkspacePlan.Ready).proposal as WorkspaceProposal.Edit
        assertEquals("2|bye", kept.replacement)
        assertEquals("Updated literal.txt.", WorkspaceTools.apply(root, kept).text)
        assertEquals("2|bye", (root.child("literal.txt") as MemoryEntry).text)

        file(root, "b.txt", "hello\nworld")
        val mixed = WorkspaceTools.proposeEdit(
            root,
            """{"path":"b.txt","old":"1|hello\nworld","new":"no"}""",
        )
        assertTrue(mixed is WorkspacePlan.Failed)
        assertEquals("hello\nworld", (root.child("b.txt") as MemoryEntry).text)

        file(root, "gap.txt", "hello\n\nworld")
        val gapped = WorkspaceTools.proposeEdit(
            root,
            """{"path":"gap.txt","old":"1|hello\n\n2|world","new":"1|done\n\n2|next"}""",
        )
        val gapEdit = (gapped as WorkspacePlan.Ready).proposal as WorkspaceProposal.Edit
        assertEquals("hello\n\nworld", gapEdit.old)
        assertEquals("done\n\nnext", gapEdit.replacement)

        file(root, "colon.txt", "hello\nworld")
        val colon = WorkspaceTools.proposeEdit(
            root,
            """{"path":"colon.txt","old":"1: hello\n2: world","new":"joined"}""",
        )
        val colonEdit = (colon as WorkspacePlan.Ready).proposal as WorkspaceProposal.Edit
        assertEquals("hello\nworld", colonEdit.old)
        assertEquals("Updated colon.txt.", WorkspaceTools.apply(root, colonEdit).text)
        assertEquals("joined", (root.child("colon.txt") as MemoryEntry).text)

        file(root, "tab.txt", "hello\nworld")
        val tabbed = WorkspaceTools.proposeEdit(
            root,
            JSONObject()
                .put("path", "tab.txt")
                .put("old", "  1\thello\n2\tworld")
                .put("new", "kept\nplain")
                .toString(),
        )
        val tabEdit = (tabbed as WorkspacePlan.Ready).proposal as WorkspaceProposal.Edit
        assertEquals("hello\nworld", tabEdit.old)
        assertEquals("kept\nplain", tabEdit.replacement)

        file(root, "clock.txt", "hello")
        val clock = WorkspaceTools.proposeEdit(
            root,
            """{"path":"clock.txt","old":"1:hello","new":"no"}""",
        )
        assertTrue(clock is WorkspacePlan.Failed)

        file(root, "mixed-new.txt", "hello\nworld")
        val mixedNew = WorkspaceTools.proposeEdit(
            root,
            """{"path":"mixed-new.txt","old":"1|hello\n2|world","new":"3|done\nplain"}""",
        )
        val mixedEdit = (mixedNew as WorkspacePlan.Ready).proposal as WorkspaceProposal.Edit
        assertEquals("hello\nworld", mixedEdit.old)
        assertEquals("3|done\nplain", mixedEdit.replacement)
    }

    @Test
    fun editDropsACopiedReadHeaderBeforeMatching() {
        val root = folder("root")
        val notes = root.subdir("notes")
        val note = file(notes, "today.txt", "alpha\nbeta")
        val header = rangeHeader("notes/today.txt", 1, 2, 2, "alpha\nbeta".toByteArray(Charsets.UTF_8).size)
        val copied = WorkspaceTools.proposeEdit(
            root,
            JSONObject()
                .put("path", "notes/today.txt")
                .put("old_string", "$header\nalpha\nbeta")
                .put("new_string", "$header\ndone")
                .toString(),
        )
        val edit = (copied as WorkspacePlan.Ready).proposal as WorkspaceProposal.Edit
        assertEquals("alpha\nbeta", edit.old)
        assertEquals("done", edit.replacement)
        assertFalse(edit.preview.contains(header))
        assertEquals("Updated notes/today.txt.", WorkspaceTools.apply(root, edit).text)
        assertEquals("done", note.text)

        file(notes, "numbered.txt", "alpha\nbeta")
        val both = WorkspaceTools.proposeEdit(
            root,
            JSONObject()
                .put("path", "notes/numbered.txt")
                .put("old", "$header\n1|alpha\n2|beta")
                .put("new", "$header\n3|done")
                .toString(),
        )
        val stripped = (both as WorkspacePlan.Ready).proposal as WorkspaceProposal.Edit
        assertEquals("alpha\nbeta", stripped.old)
        assertEquals("done", stripped.replacement)
    }

    @Test
    fun readStopsOnAFullLineUnlessThePageWouldOtherwiseBeEmpty() {
        val root = folder("root")
        file(root, "page.txt", "12345\n67890\nabcde")
        val pageBytes = "12345\n67890\nabcde".toByteArray(Charsets.UTF_8).size
        val two = ResultCaps.Budget(textChars = 11, pageChars = 11, searchHits = 1, webSnippets = 1)
        val continueAt = " \u2014 call read_file with offset=2 to continue"
        assertEquals(
            rangeHeader("page.txt", 1, 1, 3, pageBytes, " | truncated at 11 chars$continueAt") + "\n1|12345",
            WorkspaceTools.read(root, """{"path":"page.txt"}""", two).text,
        )
        val exact = two.copy(textChars = 5)
        assertEquals(
            rangeHeader("page.txt", 1, 1, 3, pageBytes, " | truncated at 5 chars$continueAt") + "\n1|123",
            WorkspaceTools.read(root, """{"path":"page.txt"}""", exact).text,
        )
        val partial = two.copy(textChars = 3)
        assertEquals(
            rangeHeader("page.txt", 1, 1, 3, pageBytes, " | truncated at 3 chars$continueAt") + "\n1|1",
            WorkspaceTools.read(root, """{"path":"page.txt"}""", partial).text,
        )
    }

    @Test
    fun editSplicesALongFileAndKeepsThePassageCap() {
        val root = folder("root")
        val head = "a".repeat(WorkspaceTools.READ_CAP)
        val tail = "tail"
        val note = file(root, "long.txt", head + "NEEDLE" + tail)
        val plan = WorkspaceTools.proposeEdit(
            root,
            """{"path":"long.txt","old":"NEEDLE","new":"DONE"}""",
        )
        assertTrue(plan is WorkspacePlan.Ready)
        assertEquals("Updated long.txt.", WorkspaceTools.apply(root, (plan as WorkspacePlan.Ready).proposal).text)
        assertEquals(head + "DONE" + tail, note.text)

        val cleared = WorkspaceTools.proposeEdit(root, """{"path":"long.txt","old":"DONE","new":""}""")
        WorkspaceTools.apply(root, (cleared as WorkspacePlan.Ready).proposal)
        assertEquals(head + tail, note.text)

        val hugeOld = "q".repeat(WorkspaceTools.WRITE_CAP + 1)
        val overOld = WorkspaceTools.proposeEdit(root, """{"path":"long.txt","old":"$hugeOld","new":"a"}""")
        assertTrue(overOld is WorkspacePlan.Failed)
        assertEquals(
            "The passage is longer than ${WorkspaceTools.WRITE_CAP} characters.",
            (overOld as WorkspacePlan.Failed).run.text,
        )
        val hugeNew = "r".repeat(WorkspaceTools.WRITE_CAP + 1)
        val overNew = WorkspaceTools.proposeEdit(root, """{"path":"long.txt","old":"tail","new":"$hugeNew"}""")
        assertTrue(overNew is WorkspacePlan.Failed)
        assertEquals(head + tail, note.text)

        val huge = file(root, "huge.txt", "HEAD" + "z".repeat(WorkspaceTools.READ_BYTES))
        val refused = WorkspaceTools.proposeEdit(root, """{"path":"huge.txt","old":"HEAD","new":"NO"}""")
        assertTrue(refused is WorkspacePlan.Failed)
        assertEquals(
            "This file is longer than ${WorkspaceTools.READ_BYTES} bytes.",
            (refused as WorkspacePlan.Failed).run.text,
        )
        assertTrue(huge.text.startsWith("HEAD"))
    }

    @Test
    fun writeOverTheCapAndAPathThatLeavesAreRefused() {
        val root = folder("root")
        val huge = "y".repeat(WorkspaceTools.WRITE_CAP + 1)
        val over = WorkspaceTools.proposeWrite(root, """{"path":"a.txt","content":"$huge"}""")
        assertTrue(over is WorkspacePlan.Failed)
        assertNull(root.child("a.txt"))
        val escaped = WorkspaceTools.proposeWrite(root, """{"path":"../a.txt","content":"x"}""")
        assertTrue(escaped is WorkspacePlan.Failed)
        assertEquals(WorkspaceTools.LEAVES, (escaped as WorkspacePlan.Failed).run.text)
    }

    @Test
    fun theRunnerListsAndDoesNotWrite() {
        val root = folder("root")
        val notes = root.subdir("notes")
        file(notes, "a.txt", "hello")
        val context = ToolTurnContext(workspace = root)
        val listed = SpokeToolRunner.run("list_folder", """{"path":"notes"}""", context)
        assertEquals("a.txt", listed.text)
        val blocked = SpokeToolRunner.run(
            "write_file",
            """{"path":"notes/b.txt","content":"x"}""",
            context,
        )
        assertTrue(blocked.error)
        assertEquals(WorkspaceTools.NEEDS_CONFIRM, blocked.text)
        assertNull(notes.child("b.txt"))
        val missing = SpokeToolRunner.run("read_file", """{"path":"a.txt"}""")
        assertEquals("Error: ${WorkspaceTools.NO_FOLDER}", missing.text)
        val grepped = SpokeToolRunner.run("grep", """{"pattern":"hello","path":"notes"}""", context)
        assertEquals("notes/a.txt:1: hello", grepped.text)
    }

    @Test
    fun workspaceToolsAreOfferedOnlyWithAFolderAndTheirSwitches() {
        val switches = SpokeToolSettings(
            master = true,
            workspaceAccess = true,
            listFolder = true,
            readFile = true,
            searchFiles = true,
            writeFile = true,
            editFile = true,
            categoryWorkspace = true,
        )
        assertFalse(names(switches).contains("read_file"))
        assertTrue(switches.readFile)
        assertEquals(
            listOf(
                "clock",
                "calculator",
                "search_chat",
                "list_folder",
                "read_file",
                "search_files",
                "write_file",
                "edit_file",
            ),
            names(switches.copy(workspaceUri = "content://tree")),
        )
        assertEquals("notes/a.txt", ToolRoundText.summary("read_file", """{"path":"notes/a.txt"}"""))
        assertEquals("hello", ToolRoundText.summary("search_files", """{"query":"hello"}"""))
        assertEquals("hello", ToolRoundText.summary("grep", """{"pattern":"hello"}"""))
        assertFalse(SpokeTools.READ_FILE.defaultEnabled)
        assertTrue(SpokeTools.WRITE_FILE.infoBody().contains("stays on the phone"))
    }

    private fun names(settings: SpokeToolSettings): List<String> =
        SpokeTools.offered(settings, templateSupportsTools = true).map { it.functionName }

    @Test
    fun searchAcceptsAPatternAndAFileGlob() {
        val root = folder("root")
        val src = root.subdir("src")
        file(src, "Main.kt", "fun hello() {}")
        file(src, "notes.txt", "hello notes")
        val hit = WorkspaceTools.search(root, """{"pattern":"h.llo","include":"*.kt"}""")
        assertEquals("src/Main.kt:1: fun hello() {}", hit.text)
        val sensitive = WorkspaceTools.search(root, """{"pattern":"Hello","ignore_case":false}""")
        assertTrue(sensitive.text.contains("No file in the workspace"))
        (src.child("Main.kt") as MemoryEntry).text = "hello("
        val found = WorkspaceTools.search(root, """{"pattern":"hello(","include":"*.kt"}""")
        assertEquals("src/Main.kt:1: hello(", found.text)
        val aliased = WorkspaceTools.search(root, """{"query":"hello("}""")
        assertTrue(aliased.text.contains("src/Main.kt:1:"))
    }

    @Test
    fun listCanFilterByAGlob() {
        val root = folder("root")
        val src = root.subdir("src")
        file(src, "Main.kt", "a")
        file(src, "notes.txt", "b")
        file(root, "App.kt", "c")
        val listed = WorkspaceTools.list(root, """{"glob":"**/*.kt"}""")
        assertEquals("src/Main.kt\nApp.kt", listed.text)
        val here = WorkspaceTools.list(root, """{"pattern":"*.kt"}""")
        assertEquals("App.kt", here.text)
    }

    private fun rangeHeader(path: String, start: Int, end: Int, total: Int, bytes: Int, tail: String = ""): String =
        "[$path \u2014 Lines $start-$end of $total, $bytes bytes$tail]"

    private fun pageBody(text: String): String = text.substringAfter("\n")

    private fun folder(name: String): MemoryEntry = MemoryEntry(name, true)

    private fun MemoryEntry.subdir(name: String): MemoryEntry =
        MemoryEntry(name, true).also { add(it) }

    private fun file(parent: MemoryEntry, name: String, text: String): MemoryEntry {
        val file = MemoryEntry(name, false, text)
        parent.add(file)
        return file
    }
}

private class MemoryEntry(
    override val name: String,
    override val isDirectory: Boolean,
    var text: String = "",
) : WorkspaceEntry {
    private val kids = mutableListOf<MemoryEntry>()

    fun add(child: MemoryEntry) {
        kids.add(child)
    }

    override fun children(): List<WorkspaceEntry> = kids.toList()

    override fun child(name: String): WorkspaceEntry? = kids.firstOrNull { it.name == name }

    override fun byteLength(): Long = if (isDirectory) 0L else text.toByteArray(Charsets.UTF_8).size.toLong()

    override fun readBytes(maxBytes: Int): ByteArray {
        val all = text.toByteArray(Charsets.UTF_8)
        return if (all.size <= maxBytes) all else all.copyOf(maxBytes)
    }

    override fun writeText(text: String): Boolean {
        if (isDirectory) return false
        this.text = text
        return true
    }

    override fun addFile(name: String): WorkspaceEntry? {
        if (!isDirectory || child(name) != null) return null
        return MemoryEntry(name, false).also { kids.add(it) }
    }

    override fun addDirectory(name: String): WorkspaceEntry? {
        if (!isDirectory || child(name) != null) return null
        return MemoryEntry(name, true).also { kids.add(it) }
    }
}
