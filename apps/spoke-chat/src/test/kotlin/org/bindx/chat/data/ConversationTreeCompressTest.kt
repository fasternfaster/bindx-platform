package org.bindx.chat.data

import org.bindx.chat.viewmodel.InferenceCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTreeCompressTest {

    @Test
    fun `compress keeps the earlier turns on the same thread and drops the gauge`() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What is the capital of France?")
        val ai = tree.appendChild(user.id, "AI", longAnswer("Paris is the capital."))
        val beforeTokens = tree.calculateActiveTokens()

        tree.compressContext()

        assertEquals(listOf(user.id), tree.rootIds)
        assertEquals(0, tree.activeRootIndex)
        val active = tree.getActiveDisplayThread()
        assertEquals(3, active.size)
        assertEquals(user.id, active[0].node.id)
        assertEquals(ai.id, active[1].node.id)
        assertEquals("Context Memory Anchor", active[2].node.route)
        assertEquals(ai.id, active[2].node.parentId)
        assertTrue(active[2].node.text.contains("What is the capital of France?"))
        assertEquals(1, active[0].branchTotal)
        assertTrue(tree.calculateActiveTokens() < beforeTokens)

        val reply = tree.appendChild(active[2].node.id, "AI", "Continuing from the anchor.")
        assertEquals(reply.id, tree.getActiveDisplayThread().last().node.id)
        assertEquals(user.id, tree.getActiveDisplayThread().first().node.id)
    }

    @Test
    fun `trailing user turn stays after the anchor on the same thread`() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What is the capital of France?")
        val ai = tree.appendChild(user.id, "AI", "Paris.")
        val attachment = AttachmentItem(
            name = "notes.txt",
            mimeType = "text/plain",
            uriString = "file:///notes.txt",
        )
        val trailing = tree.appendChild(
            parentId = ai.id,
            sender = "USER",
            text = "And Spain?",
            attachments = listOf(attachment),
        )

        tree.compressContext()

        val active = tree.getActiveDisplayThread()
        assertEquals(listOf(user.id, ai.id, active[2].node.id, trailing.id), active.map { it.node.id })
        assertEquals("Context Memory Anchor", active[2].node.route)
        assertEquals(active[2].node.id, tree.nodes[trailing.id]?.parentId)
        assertEquals("And Spain?", tree.nodes[trailing.id]?.text)
        assertEquals("notes.txt", tree.nodes[trailing.id]?.attachments?.single()?.name)
        assertEquals(listOf(active[2].node.id), tree.nodes[ai.id]?.childrenIds)
    }

    @Test
    fun `compress leaves the other root alone`() {
        val tree = ConversationTree()
        val rootA = tree.addRootMessage("USER", "Question A")
        tree.appendChild(rootA.id, "AI", longAnswer("Answer A."))
        val rootB = tree.branchMessage(rootA.id, "Question B")
        tree.appendChild(rootB.id, "AI", longAnswer("Answer B."))
        tree.selectBranch(null, 0)

        tree.compressContext()

        assertEquals(listOf(rootA.id, rootB.id), tree.rootIds)
        assertEquals(0, tree.activeRootIndex)
        val active = tree.getActiveDisplayThread()
        assertEquals(rootA.id, active.first().node.id)
        assertEquals("Context Memory Anchor", active.last().node.route)
        assertTrue(active.last().node.text.contains("Question A"))
        tree.selectBranch(null, 1)
        assertEquals(rootB.id, tree.getActiveDisplayThread().first().node.id)
        assertFalse(tree.getActiveDisplayThread().any { it.node.route == "Context Memory Anchor" })
    }

    @Test
    fun `a second compress keeps the earlier turns visible`() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What is the capital of France?")
        tree.appendChild(user.id, "AI", longAnswer("Paris is the capital."))
        tree.compressContext()
        val firstAnchorId = tree.getActiveDisplayThread().last().node.id
        val follow = tree.appendChild(firstAnchorId, "USER", "What about its river?")
        tree.appendChild(follow.id, "AI", longAnswer("The Seine runs through it."))

        tree.compressContext()

        val active = tree.getActiveDisplayThread()
        assertEquals(1, tree.rootIds.size)
        assertEquals(user.id, active.first().node.id)
        assertEquals(firstAnchorId, active[2].node.id)
        assertEquals("Context Memory Anchor", active.last().node.route)
        assertTrue(active.last().node.text.contains("What about its river?"))
        assertTrue(active.map { it.node.id }.contains(follow.id))
    }

    @Test
    fun `prompt uses the anchor and omits the history above it`() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What is the capital of France?")
        tree.appendChild(user.id, "AI", longAnswer("Paris is the capital."))
        tree.compressContext()
        val anchor = tree.findLastNode()!!
        val nextUser = tree.appendChild(anchor.id, "USER", "And the river?")
        val reply = tree.appendChild(nextUser.id, "AI", "")

        val prompt = InferenceCoordinator.buildFullContextPrompt(tree, reply.id, "And the river?", "")

        assertTrue(prompt.contains("Context Memory Anchor"))
        assertTrue(prompt.contains("And the river?"))
        assertFalse(prompt.contains("Paragraph 11"))
        assertFalse(prompt.contains("User: What is the capital of France?"))

        val suffix = InferenceCoordinator.contextSuffixForCount(tree, "")
        assertTrue(suffix.contains("Context Memory Anchor"))
        assertTrue(suffix.contains("And the river?"))
        assertFalse(suffix.contains("Paragraph 11"))
        assertFalse(suffix.contains("User: What is the capital of France?"))
    }

    @Test
    fun `an older anchor root folds back onto the previous thread`() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What is the capital of France?")
        val ai = tree.appendChild(user.id, "AI", "Paris.")
        val anchor = MessageNode(sender = "AI", text = "Remember Paris.", route = "Context Memory Anchor")
        tree.nodes[anchor.id] = anchor
        tree.rootIds.add(anchor.id)
        tree.activeRootIndex = 1

        assertTrue(tree.foldAnchorRootsIntoThread())

        assertEquals(listOf(user.id), tree.rootIds)
        assertEquals(0, tree.activeRootIndex)
        val active = tree.getActiveDisplayThread()
        assertEquals(listOf(user.id, ai.id, anchor.id), active.map { it.node.id })
        assertEquals(ai.id, tree.nodes[anchor.id]?.parentId)
    }

    @Test
    fun `a single message is left unchanged`() {
        val tree = ConversationTree()
        val only = tree.addRootMessage("USER", "Hello")
        tree.compressContext()
        assertEquals(listOf(only.id), tree.rootIds)
        assertEquals(0, tree.activeRootIndex)
        assertEquals(1, tree.nodes.size)
    }

    private fun longAnswer(lead: String): String = buildString {
        append(lead)
        append("\n\n")
        repeat(12) { index ->
            append("Paragraph $index explains extra history that should stay off the anchor. ")
            append("The following clause only adds length so the gauge can drop.\n\n")
        }
    }
}
