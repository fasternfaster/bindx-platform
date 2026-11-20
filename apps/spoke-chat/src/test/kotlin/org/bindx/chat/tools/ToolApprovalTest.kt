package org.bindx.chat.tools

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolApprovalTest {
    @Test
    fun eachToolHasTheApprovalTierForItsEffect() {
        assertEquals(ApprovalPolicy.AUTO_WITH_UNDO, SpokeTools.REMEMBER.approval)
        assertEquals(ApprovalPolicy.AUTO_WITH_UNDO, SpokeTools.FORGET.approval)
        assertEquals(ApprovalPolicy.DYNAMIC_NETWORK, SpokeTools.WEB_REQUEST.approval)
        assertEquals(ApprovalPolicy.DYNAMIC_NETWORK, SpokeTools.OPEN_PAGE.approval)
        assertEquals(ApprovalPolicy.ALWAYS_ASK, SpokeTools.WRITE_FILE.approval)
        assertEquals(ApprovalPolicy.ALWAYS_ASK, SpokeTools.EDIT_FILE.approval)
        val auto = listOf(
            SpokeTools.CLOCK,
            SpokeTools.CALCULATOR,
            SpokeTools.SEARCH_CHAT,
            SpokeTools.RECALL_ALL,
            SpokeTools.RECALL_ITEM,
            SpokeTools.ASK_PICTURE,
            SpokeTools.GENERATE_IMAGE,
            SpokeTools.LIST_FOLDER,
            SpokeTools.READ_FILE,
            SpokeTools.SEARCH_FILES,
            SpokeTools.RUN_PYTHON,
            SpokeTools.RUN_JAVASCRIPT,
            SpokeTools.WEB_SEARCH,
            SpokeTools.ASK_USER,
            SpokeTools.READ_CLIPBOARD,
            SpokeTools.WRITE_CLIPBOARD,
            SpokeTools.GET_LOCATION,
        )
        auto.forEach { assertEquals(it.functionName, ApprovalPolicy.AUTO, it.approval) }
    }

    @Test
    fun descriptionsMatchTheApprovalMechanics() {
        assertEquals(
            "Runs one MicroPython script (UTC clock; stdlib has math, json, re, collections, heapq, struct, hashlib, time; no datetime, random, or network). Read a copied file with inputs[path] or open(path). Pass workspace paths in files. A missing name lists the keys in inputs. Set outputs[path] to text. The result names each created output. Print with print.",
            SpokeTools.RUN_PYTHON.modelDescription,
        )
        assertEquals(
            "Runs one JavaScript program (UTC clock). Read a copied file with inputs[path] or open(path). Pass workspace paths in files. A missing name lists the keys in inputs. Set outputs[path] to text. The result names each created output. Print with console.log. No network and no host filesystem.",
            SpokeTools.RUN_JAVASCRIPT.modelDescription,
        )
        assertEquals(
            "Saves a long-term personal fact about the user under a short label. name is the label; text is the fact. Saving an existing name replaces that fact.",
            SpokeTools.REMEMBER.modelDescription,
        )
        assertTrue(
            SpokeTools.WEB_REQUEST.userDescription.startsWith(
                "GET calls with no body run when Web request is on. Calls that send data, use another method, or follow a file or memory read ask before sending.",
            ),
        )
        assertFalse(SpokeTools.RUN_PYTHON.modelDescription.contains("Call this"))
        assertTrue(SpokeTools.RUN_PYTHON.parametersJson.contains("open(path)"))
        assertTrue(SpokeTools.RUN_PYTHON.modelDescription.contains("inputs[path]"))
        assertFalse(SpokeTools.RUN_PYTHON.modelDescription.contains("no open()"))
    }

    @Test
    fun aPlainGetDoesNotAskUntilTheTurnReadsLocalData() {
        val get = """{"url":"https://example.com/a"}"""
        assertFalse(ToolApproval.webRequestNeedsApproval(get, tainted = false, trustedHosts = emptySet()))
        assertTrue(ToolApproval.webRequestNeedsApproval(get, tainted = true, trustedHosts = emptySet()))
        assertFalse(ToolApproval.webRequestNeedsApproval(get, tainted = true, trustedHosts = setOf("example.com")))
        assertTrue(ToolApproval.taints("read_file"))
        assertTrue(ToolApproval.taints("search_chat"))
        assertTrue(ToolApproval.taints("recall_all"))
        assertFalse(ToolApproval.taints("web_search"))
    }

    @Test
    fun sendingDataOrAnotherMethodAsksUnlessTheHostIsTrusted() {
        val post = """{"method":"post","url":"https://Example.com/a","body":"hi"}"""
        assertTrue(ToolApproval.webRequestNeedsApproval(post, tainted = false, trustedHosts = emptySet()))
        assertFalse(ToolApproval.webRequestNeedsApproval(post, tainted = false, trustedHosts = setOf("example.com")))
        val headers = """{"url":"https://example.com/a","headers":{"X-Trace":"1"}}"""
        assertTrue(ToolApproval.webRequestNeedsApproval(headers, tainted = false, trustedHosts = emptySet()))
        val head = """{"method":"HEAD","url":"https://example.com/a"}"""
        assertFalse(ToolApproval.webRequestNeedsApproval(head, tainted = false, trustedHosts = emptySet()))
    }

    @Test
    fun openPageAsksAfterASensitiveReadWhenTheAddressCanCarryData() {
        val plain = """{"url":"https://example.com/notes"}"""
        val query = """{"url":"https://example.com/notes?q=secret"}"""
        assertFalse(
            ToolApproval.openPageNeedsApproval(plain, tainted = false, trustedHosts = emptySet(), visitedHosts = emptySet()),
        )
        assertFalse(
            ToolApproval.openPageNeedsApproval(query, tainted = false, trustedHosts = emptySet(), visitedHosts = emptySet()),
        )
        assertTrue(
            ToolApproval.openPageNeedsApproval(plain, tainted = true, trustedHosts = emptySet(), visitedHosts = emptySet()),
        )
        assertFalse(
            ToolApproval.openPageNeedsApproval(plain, tainted = true, trustedHosts = emptySet(), visitedHosts = setOf("example.com")),
        )
        assertTrue(
            ToolApproval.openPageNeedsApproval(query, tainted = true, trustedHosts = emptySet(), visitedHosts = setOf("example.com")),
        )
        assertFalse(
            ToolApproval.openPageNeedsApproval(query, tainted = true, trustedHosts = setOf("example.com"), visitedHosts = emptySet()),
        )
        val prompt = ToolApproval.networkPrompt("open_page", query, tainted = true)
        assertEquals("example.com", prompt?.host)
        assertTrue(prompt?.highlightQuery == true)
        assertFalse(ToolApproval.networkPrompt("open_page", plain, tainted = true)?.highlightQuery == true)
    }

    @Test
    fun aVisitIsRecordedOnlyAfterTheCallLeavesThePhone() {
        val trust = ChatToolTrust()
        val args = """{"url":"https://Example.com/a"}"""
        ToolApproval.noteVisit(trust, args, ToolRun(WebAddress.CHAT_REFUSAL, error = true))
        assertTrue(trust.visitedHosts.isEmpty())
        ToolApproval.noteVisit(trust, args, ToolRun("Title\n\nPage", error = false))
        assertEquals(setOf("example.com"), trust.visitedHosts)
        trust.clear()
        assertTrue(trust.visitedHosts.isEmpty())
    }

    @Test
    fun aDenialIsStructuredAndARepeatUsesTheSamePayload() {
        assertEquals(
            """{"status":"denied_by_user","instruction":"The user declined this action. Do not retry this tool call. Acknowledge the cancellation and continue."}""",
            ToolApproval.denied("  "),
        )
        val feedback = ToolApproval.denied("don't \"retry\"")
        val parsed = JSONObject(feedback)
        assertEquals("denied_by_user", parsed.getString("status"))
        assertEquals("don't \"retry\"", parsed.getString("user_feedback"))
        assertTrue(parsed.getString("instruction").contains("user_feedback"))
        assertEquals("Denied", ToolRoundText.statusMark("write_file", feedback, false))

        val security = TurnSecurityState()
        val first = """{"path":"a.txt","content":"hi"}"""
        val reordered = """{"content":"hi","path":"a.txt"}"""
        assertEquals(ToolApproval.signature("write_file", first), ToolApproval.signature("write_file", reordered))
        security.rememberDenial(ToolApproval.signature("write_file", first), feedback)
        assertEquals(feedback, security.denialOf(ToolApproval.signature("write_file", reordered)))
        assertNull(security.denialOf(ToolApproval.signature("write_file", """{"path":"b.txt","content":"hi"}""")))
        assertEquals(1, security.deniedCalls.size)
    }

    @Test
    fun rememberAndForgetKeepASnapshotTheChipCanRestore() {
        val dir = kotlin.io.path.createTempDirectory("spoke-approval").toFile()
        val facts = RememberedFacts(File(dir, "facts.txt"))
        val saved = facts.save("cat", "Miso", "2026-11-16")
        val savedChip = MemoryUndo.chip(saved.memoryUndo)
        assertEquals("Saved memory: cat — ", savedChip?.lead)
        assertEquals("Undo", savedChip?.action)
        assertTrue(savedChip?.canUndo == true)

        val updated = facts.save("Cat", "Kitten", "2026-11-17")
        assertEquals("Updated.", updated.text)
        val restored = MemoryUndo.restore(facts, updated.memoryUndo)
        assertEquals("Miso", facts.readRows().single().fact)
        assertEquals("2026-11-16", facts.readRows().single().savedOn)
        assertEquals("Restored", MemoryUndo.chip(restored!!)?.action)
        assertNull(MemoryUndo.restore(facts, restored))

        val forgotten = facts.forget("cat")
        assertEquals("Deleted memory: cat — ", MemoryUndo.chip(forgotten.memoryUndo)?.lead)
        MemoryUndo.restore(facts, forgotten.memoryUndo)
        assertEquals("Miso", facts.readRows().single().fact)

        val created = facts.save("dog", "Rex", "2026-11-17")
        MemoryUndo.restore(facts, created.memoryUndo)
        assertEquals("cat", facts.readRows().single().name)
        assertEquals("", facts.save("cat", "Miso", "2026-11-16").let { facts.save("cat", "miso", "2026-11-18").memoryUndo })
    }
}
