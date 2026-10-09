package org.bindx.chat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTreeCompressTest {

    @Test
    fun `compress keeps the prior root and the switcher returns to it`() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What is the capital of France?")
        val ai = tree.appendChild(user.id, "AI", longAnswer("Paris is the capital."))
        val beforeTokens = tree.calculateActiveTokens()

        tree.compressContext()

        assertEquals(2, tree.rootIds.size)
        assertEquals(user.id, tree.rootIds[0])
        assertEquals(1, tree.activeRootIndex)
        assertEquals("What is the capital of France?", tree.nodes[user.id]?.text)
        assertEquals(listOf(ai.id), tree.nodes[user.id]?.childrenIds)
        assertTrue(tree.nodes[ai.id]!!.text.startsWith("Paris is the capital."))

        val anchorId = tree.rootIds[1]
        val anchor = tree.nodes[anchorId]!!
        assertEquals("Context Memory Anchor", anchor.route)
        assertEquals("AI", anchor.sender)
        assertTrue(anchor.text.contains("What is the capital of France?"))
        assertTrue(anchor.parentId == null)

        val active = tree.getActiveDisplayThread()
        assertEquals(listOf(anchorId), active.map { it.node.id })
        assertEquals(2, active[0].branchIndex)
        assertEquals(2, active[0].branchTotal)
        assertEquals(null, active[0].parentId)
        assertTrue(tree.calculateActiveTokens() < beforeTokens)

        // `<` on a 2/2 root uses the same index the chat row passes: branchIndex - 2.
        tree.selectBranch(active[0].parentId, active[0].branchIndex - 2)
        val restored = tree.getActiveDisplayThread()
        assertEquals(listOf(user.id, ai.id), restored.map { it.node.id })
        assertEquals(1, restored[0].branchIndex)
        assertEquals(2, restored[0].branchTotal)
        assertEquals(beforeTokens, tree.calculateActiveTokens())

        tree.selectBranch(restored[0].parentId, restored[0].branchIndex)
        val reply = tree.appendChild(tree.findLastNode()!!.id, "AI", "Continuing from the anchor.")
        tree.selectBranch(null, 0)
        assertEquals(listOf(user.id, ai.id), tree.getActiveDisplayThread().map { it.node.id })
        tree.selectBranch(null, 1)
        assertEquals(reply.id, tree.getActiveDisplayThread().last().node.id)
    }

    @Test
    fun `trailing user turn is copied under the anchor and stays on the old root`() {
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
        assertEquals(2, active.size)
        assertEquals("Context Memory Anchor", active[0].node.route)
        assertEquals("And Spain?", active[1].node.text)
        assertEquals("USER", active[1].node.sender)
        assertNotEquals(trailing.id, active[1].node.id)
        assertEquals(active[0].node.id, active[1].node.parentId)
        assertEquals("notes.txt", active[1].node.attachments.single().name)
        assertEquals(listOf(active[1].node.id), tree.nodes[active[0].node.id]?.childrenIds)

        assertEquals(ai.id, tree.nodes[trailing.id]?.parentId)
        assertEquals(listOf(trailing.id), tree.nodes[ai.id]?.childrenIds)
        assertEquals("And Spain?", tree.nodes[trailing.id]?.text)
        assertEquals(listOf(ai.id), tree.nodes[user.id]?.childrenIds)

        tree.selectBranch(null, 0)
        assertEquals(listOf(user.id, ai.id, trailing.id), tree.getActiveDisplayThread().map { it.node.id })
    }

    @Test
    fun `anchor is inserted after the active root`() {
        val tree = ConversationTree()
        val rootA = tree.addRootMessage("USER", "Question A")
        tree.appendChild(rootA.id, "AI", longAnswer("Answer A."))
        val rootB = tree.branchMessage(rootA.id, "Question B")
        tree.appendChild(rootB.id, "AI", longAnswer("Answer B."))
        tree.selectBranch(null, 0)

        tree.compressContext()

        assertEquals(3, tree.rootIds.size)
        assertEquals(rootA.id, tree.rootIds[0])
        assertEquals(rootB.id, tree.rootIds[2])
        assertEquals(1, tree.activeRootIndex)
        assertEquals("Context Memory Anchor", tree.nodes[tree.rootIds[1]]?.route)
        assertTrue(tree.nodes[tree.rootIds[1]]!!.text.contains("Question A"))
        tree.selectBranch(null, 0)
        assertEquals(rootA.id, tree.getActiveDisplayThread().first().node.id)
        tree.selectBranch(null, 2)
        assertEquals(rootB.id, tree.getActiveDisplayThread().first().node.id)
    }

    @Test
    fun `a second compress keeps the first anchor branch`() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What is the capital of France?")
        tree.appendChild(user.id, "AI", longAnswer("Paris is the capital."))
        tree.compressContext()
        val firstAnchorId = tree.rootIds[1]
        val follow = tree.appendChild(firstAnchorId, "USER", "What about its river?")
        tree.appendChild(follow.id, "AI", longAnswer("The Seine runs through it."))

        tree.compressContext()

        assertEquals(3, tree.rootIds.size)
        assertEquals(user.id, tree.rootIds[0])
        assertEquals(firstAnchorId, tree.rootIds[1])
        assertEquals(2, tree.activeRootIndex)
        assertEquals("Context Memory Anchor", tree.nodes[tree.rootIds[2]]?.route)
        assertTrue(tree.nodes[tree.rootIds[2]]!!.text.contains("What about its river?"))
        assertEquals(listOf(follow.id), tree.nodes[firstAnchorId]?.childrenIds)

        tree.selectBranch(null, 1)
        assertEquals(firstAnchorId, tree.getActiveDisplayThread().first().node.id)
        assertEquals(follow.id, tree.getActiveDisplayThread()[1].node.id)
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
