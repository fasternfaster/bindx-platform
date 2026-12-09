package org.bindx.chat.ui

import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.junit.Assert.assertEquals
import org.junit.Test

class EditPromptStateTest {
    private fun buildSampleTree(): ConversationTree {
        val tree = ConversationTree()
        val u1 = tree.addRootMessage("USER", "First prompt")
        val a1 = tree.appendChild(u1.id, "AI", "First reply")
        val u2 = tree.appendChild(a1.id, "USER", "Second prompt")
        tree.appendChild(u2.id, "AI", "Second reply")
        return tree
    }

    @Test
    fun visibleMessagesForEditReturnsAllWhenNull() {
        val tree = buildSampleTree()
        val messages = tree.getActiveDisplayThread()
        val visible = visibleMessagesForEdit(messages, editingNodeId = null)
        assertEquals(4, visible.size)
    }

    @Test
    fun visibleMessagesForEditHidesTargetAndSubsequentTurns() {
        val tree = buildSampleTree()
        val messages = tree.getActiveDisplayThread()
        val secondUserNodeId = messages[2].node.id

        val visible = visibleMessagesForEdit(messages, editingNodeId = secondUserNodeId)

        assertEquals(2, visible.size)
        assertEquals("First prompt", visible[0].node.text)
        assertEquals("First reply", visible[1].node.text)
    }

    @Test
    fun visibleMessagesForEditReturnsEmptyWhenEditingRootPrompt() {
        val tree = buildSampleTree()
        val messages = tree.getActiveDisplayThread()
        val rootUserNodeId = messages[0].node.id

        val visible = visibleMessagesForEdit(messages, editingNodeId = rootUserNodeId)

        assertEquals(0, visible.size)
    }

    @Test
    fun visibleMessagesForEditReturnsAllWhenNodeIdUnknown() {
        val tree = buildSampleTree()
        val messages = tree.getActiveDisplayThread()

        val visible = visibleMessagesForEdit(messages, editingNodeId = "missing-node")

        assertEquals(4, visible.size)
    }

    @Test
    fun branchMessagePreservesOriginalAttachmentsWhenModified() {
        val photo1 = AttachmentItem(id = "att-1", name = "photo1.jpg", mimeType = "image/jpeg")
        val photo2 = AttachmentItem(id = "att-2", name = "photo2.jpg", mimeType = "image/jpeg")
        val tree = ConversationTree()
        val u1 = tree.addRootMessage("USER", "Original prompt", attachments = listOf(photo1))
        tree.appendChild(u1.id, "AI", "Original reply")

        val branched = tree.branchMessage(
            nodeId = u1.id,
            newText = "Edited prompt",
            attachments = listOf(photo2),
        )

        assertEquals(listOf(photo1), tree.nodes[u1.id]?.attachments)
        assertEquals(listOf(photo2), branched.attachments)
        assertEquals("Edited prompt", branched.text)
    }
}
