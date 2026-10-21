package org.bindx.chat.data

import org.bindx.core.InferenceRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTreeBranchTest {

    @Test
    fun `branchMessage on root preserves target attachments by default`() {
        val tree = ConversationTree()
        val attachment = AttachmentItem(
            name = "photo.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 1024L,
            uriString = "file:///data/user/0/org.bindx.chat/files/attachments/photo.jpg",
            sourceKind = "gallery",
            sourceLabel = "Gallery",
        )
        val root = tree.addRootMessage(
            sender = "USER",
            text = "Describe this image",
            attachments = listOf(attachment),
        )

        // Branch root without specifying attachments
        val branchedRoot = tree.branchMessage(
            nodeId = root.id,
            newText = "What colors are in this photo?",
        )

        assertEquals("USER", branchedRoot.sender)
        assertEquals("What colors are in this photo?", branchedRoot.text)
        assertNotEquals(root.id, branchedRoot.id)
        assertEquals(1, branchedRoot.attachments.size)
        assertEquals("photo.jpg", branchedRoot.attachments[0].name)
        assertEquals(attachment.uriString, branchedRoot.attachments[0].uriString)
        assertEquals(2, tree.rootIds.size)
        assertEquals(1, tree.activeRootIndex)
    }

    @Test
    fun `branchMessage on child preserves target attachments by default`() {
        val tree = ConversationTree()
        val root = tree.addRootMessage(
            sender = "USER",
            text = "Hello",
        )
        val aiReply = tree.appendChild(root.id, "AI", "Hi! Send a picture.")

        val attachment = AttachmentItem(
            name = "camera_snap.png",
            mimeType = "image/png",
            sizeBytes = 2048L,
            uriString = "file:///data/user/0/org.bindx.chat/files/attachments/camera_snap.png",
            sourceKind = "camera",
            sourceLabel = "Camera",
        )
        val userWithPhoto = tree.appendChild(
            parentId = aiReply.id,
            sender = "USER",
            text = "Here is my photo",
            attachments = listOf(attachment),
        )

        // Branch child without specifying attachments
        val branchedUser = tree.branchMessage(
            nodeId = userWithPhoto.id,
            newText = "Is there any animal in this picture?",
        )

        assertEquals(aiReply.id, branchedUser.parentId)
        assertEquals("Is there any animal in this picture?", branchedUser.text)
        assertEquals(1, branchedUser.attachments.size)
        assertEquals("camera_snap.png", branchedUser.attachments[0].name)
        assertEquals(attachment.uriString, branchedUser.attachments[0].uriString)

        // Verify activeChildIndex switched to the new branch
        assertEquals(2, aiReply.childrenIds.size)
        assertEquals(1, aiReply.activeChildIndex)
    }

    @Test
    fun `branchMessage allows explicitly overriding attachments`() {
        val tree = ConversationTree()
        val oldAttachment = AttachmentItem(
            name = "old.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 500L,
            uriString = "file:///attachments/old.jpg",
        )
        val root = tree.addRootMessage(
            sender = "USER",
            text = "Old prompt",
            attachments = listOf(oldAttachment),
        )

        val newAttachment = AttachmentItem(
            name = "new.png",
            mimeType = "image/png",
            sizeBytes = 1200L,
            uriString = "file:///attachments/new.png",
        )
        val branchedRoot = tree.branchMessage(
            nodeId = root.id,
            newText = "New prompt",
            attachments = listOf(newAttachment),
        )

        assertEquals(1, branchedRoot.attachments.size)
        assertEquals("new.png", branchedRoot.attachments[0].name)
    }

    @Test
    fun `branchMessage allows explicitly clearing attachments with emptyList`() {
        val tree = ConversationTree()
        val oldAttachment = AttachmentItem(
            name = "old.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 500L,
            uriString = "file:///attachments/old.jpg",
        )
        val root = tree.addRootMessage(
            sender = "USER",
            text = "Old prompt",
            attachments = listOf(oldAttachment),
        )

        val branchedRoot = tree.branchMessage(
            nodeId = root.id,
            newText = "New prompt without image",
            attachments = emptyList(),
        )

        assertTrue(branchedRoot.attachments.isEmpty())
    }

    @Test
    fun `retry response creates sibling branch and allows bidirectional navigation`() {
        val tree = ConversationTree()
        val root = tree.addRootMessage(sender = "USER", text = "Tell me a joke")
        val aiFirst = tree.appendChild(root.id, "AI", "Why did the chicken cross the road?")

        var thread = tree.getActiveDisplayThread()
        assertEquals(2, thread.size)
        assertEquals(1, thread[1].branchIndex)
        assertEquals(1, thread[1].branchTotal)

        // Simulate retry: append new AI child to root
        val aiRetry = tree.appendChild(root.id, "AI", "To get to the other side!")
        assertEquals(2, root.childrenIds.size)
        assertEquals(1, root.activeChildIndex)

        thread = tree.getActiveDisplayThread()
        assertEquals(2, thread.size)
        assertEquals(aiRetry.id, thread[1].node.id)
        assertEquals("To get to the other side!", thread[1].node.text)
        assertEquals(2, thread[1].branchIndex)
        assertEquals(2, thread[1].branchTotal)

        // Navigate back to branch 0 (first joke)
        tree.selectBranch(root.id, 0)
        thread = tree.getActiveDisplayThread()
        assertEquals(2, thread.size)
        assertEquals(aiFirst.id, thread[1].node.id)
        assertEquals("Why did the chicken cross the road?", thread[1].node.text)
        assertEquals(1, thread[1].branchIndex)
        assertEquals(2, thread[1].branchTotal)

        // Navigate forward to branch 1 (second joke)
        tree.selectBranch(root.id, 1)
        thread = tree.getActiveDisplayThread()
        assertEquals(2, thread.size)
        assertEquals(aiRetry.id, thread[1].node.id)
        assertEquals("To get to the other side!", thread[1].node.text)
        assertEquals(2, thread[1].branchIndex)
        assertEquals(2, thread[1].branchTotal)
    }

    @Test
    fun `user display metrics follow the active reply`() {
        val bare = ConversationTree()
        val only = bare.addRootMessage(sender = "USER", text = "hi")
        only.promptTokens = 4
        only.prefillMs = 12L
        val bareThread = bare.getActiveDisplayThread()
        assertEquals(4, bareThread[0].node.promptTokens)
        assertEquals(12L, bareThread[0].node.prefillMs)

        val tree = ConversationTree()
        val user = tree.addRootMessage(sender = "USER", text = "explain reflection")
        user.promptTokens = 99
        user.prefillMs = 999L
        val first = tree.appendChild(user.id, "AI", "first")
        first.promptTokens = 20
        first.prefillMs = 169L
        val second = tree.appendChild(user.id, "AI", "second")
        second.promptTokens = 18
        second.prefillMs = 138L

        tree.selectBranch(user.id, 1)
        var thread = tree.getActiveDisplayThread()
        assertEquals(18, thread[0].node.promptTokens)
        assertEquals(138L, thread[0].node.prefillMs)
        assertEquals(99, user.promptTokens)
        assertEquals(999L, user.prefillMs)

        tree.selectBranch(user.id, 0)
        thread = tree.getActiveDisplayThread()
        assertEquals(20, thread[0].node.promptTokens)
        assertEquals(169L, thread[0].node.prefillMs)

        val generating = tree.appendChild(user.id, "AI", "")
        generating.isGenerating = true
        thread = tree.getActiveDisplayThread()
        assertEquals(generating.id, thread[1].node.id)
        assertEquals(0, thread[0].node.promptTokens)
        assertEquals(0L, thread[0].node.prefillMs)
    }

    @Test
    fun `trunk request omits lineage and a branch request repeats parent and branch`() {
        val tree = ConversationTree(sessionId = "chat-file")
        val trunk = lineageRequest(tree)
        assertEquals("chat-file", trunk.sessionId)
        assertNull(trunk.parentSessionId)
        assertNull(trunk.branchId)

        val user = tree.addRootMessage(sender = "USER", text = "hello")
        tree.recordBranch(user.id)
        assertEquals("chat-file", tree.sessionId)
        assertEquals("chat-file", tree.parentSessionId)
        assertEquals(user.id, tree.branchId)
        assertNotEquals("chat-file", tree.auditSessionId)

        val branched = lineageRequest(tree)
        val laterTurn = lineageRequest(tree)
        assertEquals(tree.auditSessionId, branched.sessionId)
        assertEquals("chat-file", branched.parentSessionId)
        assertEquals(user.id, branched.branchId)
        assertEquals(branched.sessionId, laterTurn.sessionId)
        assertEquals(branched.parentSessionId, laterTurn.parentSessionId)
        assertEquals(branched.branchId, laterTurn.branchId)

        val restored = ConversationTree.fromJson(tree.toJson())
        assertEquals(tree.auditSessionId, restored!!.auditSessionId)
        assertEquals(tree.parentSessionId, restored.parentSessionId)
        assertEquals(tree.branchId, restored.branchId)

        val other = ConversationTree.fromJson(ConversationTree(sessionId = "other-chat").toJson())
        assertEquals("other-chat", other!!.sessionId)
        assertEquals("other-chat", other.auditSessionId)
        assertNull(other.parentSessionId)
        assertNull(other.branchId)

        val legacy = """{"sessionId":"legacy","title":"Conversation","createdAt":1,"activeRootIndex":0,"rootIds":[],"nodes":[]}"""
        val loaded = ConversationTree.fromJson(legacy)
        assertEquals("legacy", loaded!!.auditSessionId)
        assertNull(loaded.parentSessionId)
        assertNull(loaded.branchId)
    }

    private fun lineageRequest(tree: ConversationTree) = InferenceRequest(
        requestId = "turn",
        prompt = "hello",
        sessionId = tree.auditSessionId,
        parentSessionId = tree.parentSessionId,
        branchId = tree.branchId,
    )
}
