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

    @Test
    fun flattenTreeIndentsOnlyAtBranchesAndCountsDescendants() {
        val tree = ConversationTree(title = "Linear")
        val u1 = tree.addRootMessage("USER", "Turn 1")
        val a1 = tree.appendChild(u1.id, "AI", "Reply 1")
        val u2 = tree.appendChild(a1.id, "USER", "Turn 2")
        val a2 = tree.appendChild(u2.id, "AI", "Reply 2")

        val linearRows = tree.flattenTree()
        assertEquals(listOf(0, 0, 0, 0), linearRows.map { it.branchDepth })
        assertEquals(listOf(3, 2, 1, 0), linearRows.map { it.descendantCount })

        val a1Alt = tree.branchMessage(a1.id, "Reply 1b")
        val u3 = tree.appendChild(a1Alt.id, "USER", "Turn 2b")
        val a3 = tree.appendChild(u3.id, "AI", "Reply 2b")
        val a3Alt = tree.branchMessage(a3.id, "Reply 2b alt")

        val rowsById = tree.flattenTree().associateBy { it.node.id }
        assertEquals(0, rowsById.getValue(u1.id).branchDepth)
        assertEquals(1, rowsById.getValue(a1.id).branchDepth)
        assertEquals(1, rowsById.getValue(u2.id).branchDepth)
        assertEquals(1, rowsById.getValue(a2.id).branchDepth)
        assertEquals(1, rowsById.getValue(a1Alt.id).branchDepth)
        assertEquals(1, rowsById.getValue(u3.id).branchDepth)
        assertEquals(2, rowsById.getValue(a3.id).branchDepth)
        assertEquals(2, rowsById.getValue(a3Alt.id).branchDepth)

        assertEquals(7, rowsById.getValue(u1.id).descendantCount)
        assertEquals(2, rowsById.getValue(a1.id).descendantCount)
        assertEquals(3, rowsById.getValue(a1Alt.id).descendantCount)

        val root2 = tree.addRootMessage("USER", "Second root")
        val afterSecondRoot = tree.flattenTree().associateBy { it.node.id }
        assertEquals(0, afterSecondRoot.getValue(root2.id).branchDepth)
    }

    @Test
    fun flattenTreeRespectsCollapsedNodesAndPreservesNestedCollapse() {
        val tree = ConversationTree(title = "Collapse")
        val u1 = tree.addRootMessage("USER", "Root")
        val a1 = tree.appendChild(u1.id, "AI", "Reply")
        val u2 = tree.appendChild(a1.id, "USER", "Follow-up")
        val a2 = tree.appendChild(u2.id, "AI", "Deep reply")

        val collapsedA1 = tree.flattenTree(setOf(a1.id))
        assertEquals(listOf(u1.id, a1.id), collapsedA1.map { it.node.id })
        assertEquals(2, collapsedA1.last().descendantCount)

        val collapsedBoth = tree.flattenTree(setOf(u1.id, u2.id))
        assertEquals(listOf(u1.id), collapsedBoth.map { it.node.id })
        assertEquals(3, collapsedBoth.first().descendantCount)

        val expandU1KeepU2Collapsed = tree.flattenTree(setOf(u2.id))
        assertEquals(listOf(u1.id, a1.id, u2.id), expandU1KeepU2Collapsed.map { it.node.id })
        assertEquals(1, expandU1KeepU2Collapsed.last().descendantCount)
        assertFalse(expandU1KeepU2Collapsed.any { it.node.id == a2.id })
    }

    @Test
    fun unpinBranchClearsPinnedStateAndIsIdempotent() {
        val tree = ConversationTree(title = "Pin")
        val u1 = tree.addRootMessage("USER", "Root")
        assertTrue(tree.togglePinBranch(u1.id))
        assertEquals(1, tree.pinnedNodes().size)

        assertTrue(tree.unpinBranch(u1.id))
        assertFalse(tree.nodes[u1.id]!!.pinned)
        assertTrue(tree.pinnedNodes().isEmpty())

        assertFalse(tree.unpinBranch(u1.id))
        assertFalse(tree.unpinBranch("non-existent"))
    }
}
