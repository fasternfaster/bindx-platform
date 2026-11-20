package org.bindx.chat.data

import org.bindx.chat.viewmodel.InferenceTurnText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactionSplitTest {

    @Test
    fun `n zero summarizes every message except the trailing user`() {
        val messages = listOf(
            message("old-user", "USER", "old-question"),
            message("old-ai", "AI", "old-answer"),
            message("anchor", "AI", "prior-anchor", CompactionSplit.ANCHOR_ROUTE),
            message("u", "USER", "new-question"),
            message("a", "AI", "new-answer"),
            message("tail", "USER", "unanswered-tail"),
        )
        val plan = CompactionSplit.plan(messages, preservedSteps = 0, savedPrompt = "  ")

        assertEquals(CompactionSplit.DEFAULT_PROMPT, plan.prompt)
        assertEquals(listOf("anchor", "u", "a"), plan.summarized.map { it.id })
        assertTrue(plan.preserved.isEmpty())
        assertEquals("tail", plan.trailingUnanswered?.id)
        assertTrue(plan.sendsToModel)
        assertTrue(plan.requestText.startsWith(CompactionSplit.DEFAULT_PROMPT))
        assertTrue(plan.requestText.contains("prior-anchor"))
        assertTrue(plan.requestText.contains("new-question"))
        assertTrue(plan.requestText.contains("new-answer"))
        assertFalse(plan.requestText.contains("old-question"))
        assertFalse(plan.requestText.contains("old-answer"))
        assertFalse(plan.requestText.contains("unanswered-tail"))
        assertFalse(plan.preserved.any { it.id == "tail" })
    }

    @Test
    fun `preserved steps past the thread keep the trailing user out`() {
        val messages = listOf(
            message("u1", "USER", "alpha-user"),
            message("a1", "AI", "alpha-assistant"),
            message("u2", "USER", "beta-user"),
            message("a2", "AI", "beta-assistant"),
            message("tail", "USER", "trailing-unanswered"),
        )
        val plan = CompactionSplit.plan(messages, preservedSteps = 100, savedPrompt = null)

        assertEquals(listOf("u1", "a1", "u2", "a2"), plan.preserved.map { it.id })
        assertTrue(plan.summarized.isEmpty())
        assertEquals("tail", plan.trailingUnanswered?.id)
        assertFalse(plan.preserved.any { it.id == "tail" })
        assertFalse(plan.sendsToModel)
        assertEquals(CompactionSplit.DEFAULT_PROMPT, plan.requestText)
        assertFalse(plan.requestText.contains("alpha-user"))
        assertFalse(plan.requestText.contains("beta-assistant"))
        assertFalse(plan.requestText.contains("trailing-unanswered"))
    }

    @Test
    fun `a blank prompt resolves to the default`() {
        val messages = listOf(
            message("u", "USER", "keep-the-port"),
            message("a", "AI", "port-443"),
        )
        val blank = CompactionSplit.plan(messages, preservedSteps = 0, savedPrompt = "")
        val spaces = CompactionSplit.plan(messages, preservedSteps = 0, savedPrompt = " \n\t ")
        val saved = CompactionSplit.plan(messages, preservedSteps = 0, savedPrompt = "Keep the port number.")

        assertEquals(CompactionSplit.DEFAULT_PROMPT, blank.prompt)
        assertEquals(CompactionSplit.DEFAULT_PROMPT, spaces.prompt)
        assertTrue(blank.requestText.startsWith(CompactionSplit.DEFAULT_PROMPT))
        assertTrue(blank.requestText.contains("keep-the-port"))
        assertTrue(blank.requestText.contains("port-443"))
        assertEquals("Keep the port number.", saved.prompt)
        assertTrue(saved.requestText.startsWith("Keep the port number."))
        assertFalse(saved.requestText.contains(CompactionSplit.DEFAULT_PROMPT))
    }

    @Test
    fun `an anchor is not a preserved step`() {
        val messages = listOf(
            message("before", "USER", "before-anchor"),
            message("anchor", "AI", "anchor-memory", CompactionSplit.ANCHOR_ROUTE),
            message("u", "USER", "keep-me"),
            message("a", "AI", "keep-reply"),
        )
        val plan = CompactionSplit.plan(messages, preservedSteps = 32, savedPrompt = null)

        assertEquals(listOf("u", "a"), plan.preserved.map { it.id })
        assertEquals(listOf("anchor"), plan.summarized.map { it.id })
        assertNull(plan.trailingUnanswered)
        assertFalse(plan.preserved.any { it.route == CompactionSplit.ANCHOR_ROUTE })
        assertTrue(plan.sendsToModel)
        assertTrue(plan.requestText.contains("anchor-memory"))
        assertFalse(plan.requestText.contains("keep-me"))
        assertFalse(plan.requestText.contains("keep-reply"))
        assertFalse(plan.requestText.contains("before-anchor"))
        assertFalse(plan.summarized.any { it.id == "before" })
    }

    @Test
    fun `blank and non integer steps do not parse`() {
        assertNull(CompactionSplit.parsePreserved(""))
        assertNull(CompactionSplit.parsePreserved("   "))
        assertNull(CompactionSplit.parsePreserved("nope"))
        assertNull(CompactionSplit.parsePreserved("8a"))
        assertEquals(0, CompactionSplit.parsePreserved("0"))
        assertEquals(0, CompactionSplit.parsePreserved("-4"))
        assertEquals(8, CompactionSplit.parsePreserved("08"))
        assertEquals(12, CompactionSplit.parsePreserved(" 12 "))
        assertEquals(32, CompactionSplit.parsePreserved("32"))
        assertEquals(32, CompactionSplit.parsePreserved("33"))
        assertEquals(32, CompactionSplit.parsePreserved("100"))
        assertEquals(0, CompactionSplit.clampPreserved(-1))
        assertEquals(32, CompactionSplit.clampPreserved(40))
    }

    @Test
    fun `insert keeps preserved messages and the trailing user under the anchor`() {
        val tree = ConversationTree()
        val u1 = tree.addRootMessage("USER", "first-question")
        val a1 = tree.appendChild(u1.id, "AI", "first-answer")
        val u2 = tree.appendChild(a1.id, "USER", "second-question")
        val a2 = tree.appendChild(u2.id, "AI", "second-answer")
        val tail = tree.appendChild(a2.id, "USER", "unanswered-follow-up")
        val messages = tree.getActiveDisplayThread().map { item ->
            CompactionMessage(item.node.id, item.node.sender, item.node.text, item.node.route)
        }
        val plan = CompactionSplit.plan(messages, preservedSteps = 2, savedPrompt = null)

        assertEquals(listOf(u1.id, a1.id), plan.summarized.map { it.id })
        assertEquals(listOf(u2.id, a2.id), plan.preserved.map { it.id })
        assertEquals(tail.id, plan.trailingUnanswered?.id)
        assertFalse(plan.requestText.contains("second-question"))
        assertFalse(plan.requestText.contains("second-answer"))
        assertFalse(plan.requestText.contains("unanswered-follow-up"))
        assertTrue(plan.requestText.contains("first-question"))
        assertTrue(plan.requestText.contains("first-answer"))

        val anchor = tree.insertCompactionAnchor("Summary from the model.", plan.moveUnderId)
        assertEquals("Summary from the model.", anchor?.text)
        assertEquals(CompactionSplit.ANCHOR_ROUTE, anchor?.route)
        val active = tree.getActiveDisplayThread()
        assertEquals(
            listOf(u1.id, a1.id, anchor!!.id, u2.id, a2.id, tail.id),
            active.map { it.node.id },
        )
        assertEquals(anchor.id, tree.nodes[u2.id]?.parentId)
        assertEquals(a2.id, tree.nodes[tail.id]?.parentId)
        assertEquals("unanswered-follow-up", tree.nodes[tail.id]?.text)

        val reply = tree.appendChild(tail.id, "AI", "")
        val prompt = InferenceTurnText.buildFullContextPrompt(tree, reply.id, tail.text, "")
        assertTrue(prompt.contains("Summary from the model."))
        assertTrue(prompt.contains("second-question"))
        assertTrue(prompt.contains("second-answer"))
        assertTrue(prompt.contains("unanswered-follow-up"))
        assertFalse(prompt.contains("first-question"))
        assertFalse(prompt.contains("first-answer"))
    }
}

private fun message(
    id: String,
    sender: String,
    text: String,
    route: String? = null,
) = CompactionMessage(id = id, sender = sender, text = text, route = route)
