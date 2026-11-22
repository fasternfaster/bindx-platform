package org.bindx.chat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTreeManagementTest {
    @Test
    fun activateNodeSwitchesActiveBranchPathToTarget() {
        val tree = ConversationTree(title = "Branching")
        val u1 = tree.addRootMessage("USER", "Hello")
        val a1 = tree.appendChild(u1.id, "AI", "First answer")
        val a2 = tree.branchMessage(a1.id, "Second answer")
        assertEquals(a2.id, tree.getActiveDisplayThread().last().node.id)

        assertTrue(tree.activateNode(a1.id))
        assertEquals(listOf(u1.id, a1.id), tree.getActiveDisplayThread().map { it.node.id })
    }

    @Test
    fun renamePinPruneDeleteAndJsonRoundtrip() {
        val tree = ConversationTree(title = "Tree")
        val u1 = tree.addRootMessage("USER", "Root")
        val a1 = tree.appendChild(u1.id, "AI", "Reply")
        val u2 = tree.appendChild(a1.id, "USER", "Follow-up")
        val a2 = tree.appendChild(u2.id, "AI", "Deep reply")

        assertTrue(tree.renameBranch(a1.id, "Main Idea"))
        assertTrue(tree.togglePinBranch(a1.id))
        assertEquals(1, tree.pinnedNodes().size)

        val restored = ConversationTree.fromJson(tree.toJson())
        assertNotNull(restored)
        assertEquals("Main Idea", restored!!.nodes[a1.id]?.branchName)
        assertTrue(restored.nodes[a1.id]?.pinned == true)

        assertEquals(2, restored.pruneChildren(a1.id))
        assertNull(restored.nodes[u2.id])
        assertNull(restored.nodes[a2.id])
        assertTrue(restored.nodes[a1.id]!!.childrenIds.isEmpty())

        assertEquals(1, restored.deleteBranch(a1.id))
        assertFalse(restored.nodes.containsKey(a1.id))
        assertEquals(1, restored.flattenTree().size)
    }
}
