package org.bindx.chat.tools

import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasToolsTest {
    @Test
    fun multipleEditsInOneTurnCommitAsSingleVersionIncrement() {
        val session = CanvasSession("chat-1")
        session.beginTurn()

        val initialHtml = """
            <!doctype html>
            <html>
            <body>
              <h1>Hello</h1>
              <canvas id="stage"></canvas>
            </body>
            </html>
        """.trimIndent()

        val writeRun = SpokeToolRunner.run(
            name = SpokeTools.CANVAS_WRITE.functionName,
            arguments = JSONObject().put("content", initialHtml).put("label", "Initial demo").toString(),
            context = ToolTurnContext(canvas = session),
        )
        assertFalse(writeRun.error)
        assertTrue(writeRun.text.contains("Created index.html draft"))
        // Not committed until turn ends
        assertEquals(0, session.revisions().size)

        val edit1 = SpokeToolRunner.run(
            name = SpokeTools.CANVAS_EDIT.functionName,
            arguments = JSONObject()
                .put("old_text", "<h1>Hello</h1>")
                .put("new_text", "<h1>Neon</h1>")
                .toString(),
            context = ToolTurnContext(canvas = session),
        )
        assertFalse(edit1.error)

        val edit2 = SpokeToolRunner.run(
            name = SpokeTools.CANVAS_EDIT.functionName,
            arguments = JSONObject()
                .put("old_text", "<canvas id=\"stage\"></canvas>")
                .put("new_text", "<canvas id=\"stage\" width=\"400\" height=\"400\"></canvas>")
                .toString(),
            context = ToolTurnContext(canvas = session),
        )
        assertFalse(edit2.error)
        assertEquals(0, session.revisions().size)

        val v1 = session.commitTurn(messageId = "msg-1")
        assertNotNull(v1)
        assertEquals(1, v1!!.version)
        assertEquals("Initial demo", v1.label)
        assertEquals("msg-1", v1.messageId)
        assertTrue(v1.html.contains("<h1>Neon</h1>"))
        assertTrue(v1.html.contains("width=\"400\""))
        assertEquals(1, session.revisions().size)
    }

    @Test
    fun followUpTurnCommitsSingleVersionWithUnifiedDiff() {
        val session = CanvasSession("chat-2")
        session.beginTurn()
        session.writeDraft("line1\nline2\nline3\nline4")
        val v1 = session.commitTurn("msg-1")!!
        assertEquals(1, v1.version)

        session.beginTurn()
        val e1 = session.editDraft("line2", "line2-updated", replaceAll = false)
        assertTrue(e1 is CanvasEditOutcome.Applied)
        val e2 = session.editDraft("line4", "line4-updated", replaceAll = false)
        assertTrue(e2 is CanvasEditOutcome.Applied)

        val v2 = session.commitTurn("msg-2")!!
        assertEquals(2, v2.version)
        assertEquals(2, v2.linesAdded)
        assertEquals(2, v2.linesRemoved)
        assertTrue(v2.diffFromPrev.contains("-line2"))
        assertTrue(v2.diffFromPrev.contains("+line2-updated"))
        assertTrue(v2.diffFromPrev.contains("-line4"))
        assertTrue(v2.diffFromPrev.contains("+line4-updated"))
    }

    @Test
    fun sessionSnapshotSupportsMultipleVariationsAndResetToEarlierVersion() {
        val session = CanvasSession("chat-3")
        session.beginTurn()
        session.writeDraft("<style>body{background:black}</style>")
        val v1 = session.commitTurn("msg-1")!!
        assertEquals(1, v1.version)

        // Turn 2 produces two variations branching from v1
        session.beginTurn()
        val ctx = ToolTurnContext(canvas = session, activeMessageId = "msg-2")

        val editA = SpokeToolRunner.run(
            SpokeTools.CANVAS_EDIT.functionName,
            JSONObject().put("old_text", "black").put("new_text", "magenta").toString(),
            ctx,
        )
        assertFalse(editA.error)

        val snap = session.snapshot(label = "Neon", resetToVersion = 1, messageId = "msg-2")
        assertTrue(snap is CanvasSnapshotOutcome.Committed)
        val committed = snap as CanvasSnapshotOutcome.Committed
        assertEquals(2, committed.revision.version)
        assertEquals(1, committed.resetToVersion)

        // Working draft should now be back to v1 ("black"), not "magenta"
        val editB = SpokeToolRunner.run(
            SpokeTools.CANVAS_EDIT.functionName,
            JSONObject().put("old_text", "black").put("new_text", "lavender").toString(),
            ctx,
        )
        assertFalse(editB.error)

        val v3 = session.commitTurn("msg-2")!!
        assertEquals(3, v3.version)
        assertTrue(session.revision(1)!!.html.contains("black"))
        assertTrue(session.revision(2)!!.html.contains("magenta"))
        assertEquals("Neon", session.revision(2)!!.label)
        assertTrue(session.revision(3)!!.html.contains("lavender"))
        assertEquals(listOf(2, 3), session.committedVersionsInLastTurn())
    }

    @Test
    fun editErrorsAreClearAndReplaceAllWorks() {
        val session = CanvasSession("chat-4")
        session.beginTurn()
        session.writeDraft("<div>foo</div>\n<div>foo</div>")

        val missing = CanvasTools.edit(
            session,
            JSONObject().put("old_text", "bar").put("new_text", "baz").toString(),
        )
        assertTrue(missing.error)
        assertTrue(missing.text.contains("old_string was not found"))

        val ambiguous = CanvasTools.edit(
            session,
            JSONObject().put("old_text", "foo").put("new_text", "qux").toString(),
        )
        assertTrue(ambiguous.error)
        assertTrue(ambiguous.text.contains("matched 2 places"))

        val replaced = CanvasTools.edit(
            session,
            JSONObject().put("old_text", "foo").put("new_text", "qux").put("replace_all", true).toString(),
        )
        assertFalse(replaced.error)
        assertEquals("<div>qux</div>\n<div>qux</div>", session.currentHtml())
    }

    @Test
    fun readPagingSearchSeedAndStorageRoundTrip() {
        val dir: File = Files.createTempDirectory("canvas-test").toFile()
        try {
            val storage = CanvasStorage(dir)
            val session = storage.sessionFor("chat-5")
            val seeded = session.seedFromCodeBlock(
                html = "alpha\nbeta\ngamma\ndelta\nepsilon",
                messageId = "msg-seed",
            )
            assertEquals(1, seeded.version)
            storage.save(session)

            val readPage = CanvasTools.read(
                session,
                JSONObject().put("offset", 2).put("limit", 2).toString(),
            )
            assertFalse(readPage.error)
            assertTrue(readPage.text.contains("[index.html — lines 2-3 of 5]"))
            assertTrue(readPage.text.contains("2|beta\n3|gamma"))
            assertTrue(readPage.text.contains("offset=4"))

            val contextLine = session.activeContextLine()
            assertNotNull(contextLine)
            assertTrue(contextLine!!.contains("Active canvas (v1"))
            assertTrue(contextLine.contains("5 lines"))

            // Reload from disk via a fresh CanvasStorage
            val reloaded = CanvasStorage(dir).sessionFor("chat-5")
            assertEquals(1, reloaded.revisions().size)
            assertEquals(seeded.html, reloaded.latestRevision()?.html)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun smokeCheckResultAppendsToWriteAndEditOutput() {
        val session = CanvasSession("chat-6")
        session.beginTurn()
        val checker = CanvasSmokeChecker { html ->
            if (html.contains("broken()")) {
                CanvasSmokeResult("Check FAILED: ReferenceError: broken is not defined.", hasErrors = true)
            } else {
                CanvasSmokeResult("Check: OK (0 errors).", hasErrors = false)
            }
        }
        val bad = CanvasTools.write(
            session,
            JSONObject().put("content", "<script>broken()</script>").toString(),
            smokeCheck = checker,
        )
        assertFalse(bad.error)
        assertTrue(bad.text.contains("Check FAILED: ReferenceError"))

        val fixed = CanvasTools.edit(
            session,
            JSONObject().put("old_text", "broken()").put("new_text", "console.log('ok')").toString(),
            smokeCheck = checker,
        )
        assertFalse(fixed.error)
        assertTrue(fixed.text.contains("Check: OK (0 errors)."))
    }

    @Test
    fun spokeToolsOffersCanvasToolsRespectingApiScope() {
        val off = SpokeToolSettings(master = true, canvas = false)
        assertTrue(
            SpokeTools.offered(off, templateSupportsTools = true, localModel = false)
                .none { it.functionName.startsWith("canvas_") },
        )

        val onAll = SpokeTools.withCanvasMode(SpokeToolSettings(master = true), ApiScopeToggle.ON)
        val localNames = SpokeTools.offered(onAll, templateSupportsTools = true, localModel = true)
            .map { it.functionName }
        assertEquals(listOf("canvas_write", "canvas_edit", "canvas_read"), localNames.filter { it.startsWith("canvas_") })
        assertTrue(ToolTokenEstimator.canvasToolCost().tokens < 300)

        val apiOnly = SpokeTools.withCanvasMode(SpokeToolSettings(master = true), ApiScopeToggle.API)
        assertTrue(
            SpokeTools.offered(apiOnly, templateSupportsTools = true, localModel = true)
                .none { it.functionName.startsWith("canvas_") },
        )
        assertTrue(
            SpokeTools.offered(apiOnly, templateSupportsTools = true, localModel = false)
                .any { it.functionName == "canvas_write" },
        )
        assertNull(SpokeTools.byFunction("canvas_unknown"))
    }

    @Test
    fun editingFirstPromptCreatesIsolatedBranchWithNoCanvasFromFirstBranch() {
        val session = CanvasSession("chat-branch-1")
        // Branch 1, Turn 1 creates v1
        session.beginTurn(branchMessageIds = setOf("user-1a", "ai-1a"))
        session.writeDraft("<h1>Branch 1</h1>")
        val v1 = session.commitTurn("ai-1a")!!
        assertEquals(1, v1.version)

        // User edits first prompt -> Branch 2, Turn 1 has ancestor set {"user-1b", "ai-1b"}
        session.beginTurn(branchMessageIds = setOf("user-1b", "ai-1b"))
        assertNull(session.currentHtml())
        assertNull(session.activeContextLine())
        val readEmpty = CanvasTools.read(session, "{}")
        assertTrue(readEmpty.text.contains("canvas is empty"))

        // Branch 2 writes its own fresh canvas; parentVersion must be 0 and diff empty
        session.writeDraft("<h1>Branch 2</h1>")
        val v2 = session.commitTurn("ai-1b")!!
        assertEquals(0, v2.parentVersion)
        assertEquals("", v2.diffFromPrev)

        assertEquals(listOf(v1), session.revisionsForBranch(setOf("user-1a", "ai-1a")))
        assertEquals(listOf(v2), session.revisionsForBranch(setOf("user-1b", "ai-1b")))
    }

    @Test
    fun promptNoteInstructsLoadToolsWhenCanvasWriteIsDeferred() {
        val deferredEmpty = CanvasTools.promptNote(session = null, writeDeferred = true)
        assertTrue(deferredEmpty.contains("""load_tools(query="canvas")"""))
        assertFalse(deferredEmpty.contains("canvas_write"))

        val eagerEmpty = CanvasTools.promptNote(session = null, writeDeferred = false)
        assertFalse(eagerEmpty.contains("load_tools"))
        assertTrue(eagerEmpty.contains("canvas_write"))

        val session = CanvasSession("chat-note-1")
        session.beginTurn()
        session.writeDraft("<h1>Hi</h1>")
        session.commitTurn("msg-1")
        val deferredActive = CanvasTools.promptNote(session = session, writeDeferred = true)
        assertTrue(deferredActive.contains("Active canvas (v1)"))
        assertFalse(deferredActive.contains("load_tools"))
    }

    @Test
    fun branchingMidConversationForksFromBranchAncestorOnly() {
        val session = CanvasSession("chat-branch-mid")
        // Shared trunk: Turn 1 -> v1, Turn 2 -> v2
        session.beginTurn(setOf("u1", "a1"))
        session.writeDraft("line1\ncolor: red;")
        val v1 = session.commitTurn("a1")!!

        session.beginTurn(setOf("u1", "a1", "u2", "a2"))
        session.editDraft("color: red;", "color: blue;", replaceAll = false)
        val v2 = session.commitTurn("a2")!!

        // Branch A Turn 3 -> v3a (changes blue -> green)
        session.beginTurn(setOf("u1", "a1", "u2", "a2", "u3a", "a3a"))
        session.editDraft("color: blue;", "color: green;", replaceAll = false)
        val v3a = session.commitTurn("a3a")!!
        assertEquals(v2.version, v3a.parentVersion)

        // Branch B Turn 3 (forked after Turn 2) -> must see v2 ("blue"), NOT v3a ("green")
        session.beginTurn(setOf("u1", "a1", "u2", "a2", "u3b", "a3b"))
        assertTrue(session.currentHtml()!!.contains("color: blue;"))
        assertFalse(session.currentHtml()!!.contains("color: green;"))
        assertTrue(session.activeContextLine()!!.contains("Active canvas (v2)"))

        session.editDraft("color: blue;", "color: purple;", replaceAll = false)
        val v3b = session.commitTurn("a3b")!!
        assertEquals(v2.version, v3b.parentVersion)
        assertTrue(v3b.diffFromPrev.contains("-color: blue;"))
        assertTrue(v3b.diffFromPrev.contains("+color: purple;"))
        assertFalse(v3b.diffFromPrev.contains("green"))

        assertEquals(listOf(v1, v2, v3a), session.revisionsForBranch(setOf("u1", "a1", "u2", "a2", "u3a", "a3a")))
        assertEquals(listOf(v1, v2, v3b), session.revisionsForBranch(setOf("u1", "a1", "u2", "a2", "u3b", "a3b")))
    }

    @Test
    fun separateStorageInstancesReloadUpdatedFileInsteadOfReturningStaleEmptyCache() {
        val dir: File = Files.createTempDirectory("canvas-sync-test").toFile()
        try {
            val viewModelStorage = CanvasStorage(dir)
            // ViewModel caches empty session on initial chat load
            assertTrue(viewModelStorage.sessionFor("chat-sync").revisions().isEmpty())

            // InferenceCoordinator writes v1 via a separate CanvasStorage instance
            val coordinatorStorage = CanvasStorage(dir)
            val turnSession = coordinatorStorage.sessionFor("chat-sync")
            turnSession.beginTurn(setOf("u1", "a1"))
            turnSession.writeDraft("<h1>Live</h1>")
            turnSession.commitTurn("a1")
            coordinatorStorage.save(turnSession)

            // ViewModel's CanvasStorage must detect the updated file and reload v1
            val refreshed = viewModelStorage.sessionFor("chat-sync").revisionsForBranch(setOf("u1", "a1"))
            assertEquals(1, refreshed.size)
            assertEquals("<h1>Live</h1>", refreshed.first().html)
        } finally {
            dir.deleteRecursively()
        }
    }
}
