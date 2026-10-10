package org.bindx.chat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
}
