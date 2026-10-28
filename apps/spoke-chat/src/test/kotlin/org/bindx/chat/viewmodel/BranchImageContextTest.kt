package org.bindx.chat.viewmodel

import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BranchImageContextTest {
    private fun photo(uri: String) = AttachmentItem(name = uri, mimeType = "image/jpeg", uriString = uri)

    private fun anchorAfter(tree: ConversationTree, parentId: String): MessageNode =
        tree.appendChild(parentId, "AI", "Summary so far.", route = "Context Memory Anchor")

    @Test
    fun `a follow-up with no photo of its own still carries the earlier photos`() {
        val tree = ConversationTree()
        val u1 = tree.addRootMessage("USER", "Describe these", attachments = listOf(photo("a"), photo("b"), photo("c")))
        val a1 = tree.appendChild(u1.id, "AI", "Three photos.")
        val u2 = tree.appendChild(a1.id, "USER", "What colour was the car?")
        val a2 = tree.appendChild(u2.id, "AI", "")

        assertEquals(emptyList<String>(), InferenceCoordinator.thisTurnImageUris(tree, a2.id))
        assertEquals(listOf("a", "b", "c"), InferenceCoordinator.branchImageUris(tree, a2.id))
    }

    @Test
    fun `earlier photos come first and the new photo last, in attach order`() {
        val tree = ConversationTree()
        val u1 = tree.addRootMessage("USER", "One", attachments = listOf(photo("a"), photo("b")))
        val a1 = tree.appendChild(u1.id, "AI", "ok")
        val u2 = tree.appendChild(a1.id, "USER", "Two", attachments = listOf(photo("c")))
        val a2 = tree.appendChild(u2.id, "AI", "")

        assertEquals(listOf("a", "b", "c"), InferenceCoordinator.branchImageUris(tree, a2.id))
        assertEquals(listOf("c"), InferenceCoordinator.thisTurnImageUris(tree, a2.id))
    }

    @Test
    fun `regenerating an earlier turn sees only the photos before it and its own`() {
        val tree = ConversationTree()
        val u1 = tree.addRootMessage("USER", "One", attachments = listOf(photo("a")))
        val a1 = tree.appendChild(u1.id, "AI", "first")
        val u2 = tree.appendChild(a1.id, "USER", "Two", attachments = listOf(photo("b")))
        val a2 = tree.appendChild(u2.id, "AI", "second")
        val u3 = tree.appendChild(a2.id, "USER", "Three", attachments = listOf(photo("c")))
        tree.appendChild(u3.id, "AI", "third")
        // Regenerate turn 2: a sibling reply to the same message.
        val a2b = tree.appendChild(u2.id, "AI", "")

        assertEquals(listOf("a", "b"), InferenceCoordinator.branchImageUris(tree, a2b.id))
    }

    @Test
    fun `a discarded branch never leaks its photos into the active one`() {
        val tree = ConversationTree()
        val u1 = tree.addRootMessage("USER", "One", attachments = listOf(photo("a")))
        val a1 = tree.appendChild(u1.id, "AI", "first")
        val oldU2 = tree.appendChild(a1.id, "USER", "Old question", attachments = listOf(photo("old")))
        val oldA2 = tree.appendChild(oldU2.id, "AI", "old answer")
        // The user edits turn 2 to a different message with another photo.
        val newU2 = tree.appendChild(a1.id, "USER", "New question", attachments = listOf(photo("new")))
        val newA2 = tree.appendChild(newU2.id, "AI", "")

        assertEquals(listOf("a", "new"), InferenceCoordinator.branchImageUris(tree, newA2.id))
        assertEquals(listOf("a", "old"), InferenceCoordinator.branchImageUris(tree, oldA2.id))
    }

    @Test
    fun `photos before the last context anchor are summarised and not sent again`() {
        val tree = ConversationTree()
        val u1 = tree.addRootMessage("USER", "One", attachments = listOf(photo("a")))
        val a1 = tree.appendChild(u1.id, "AI", "first")
        val anchor = anchorAfter(tree, a1.id)
        val u2 = tree.appendChild(anchor.id, "USER", "Two", attachments = listOf(photo("d")))
        val a2 = tree.appendChild(u2.id, "AI", "")

        assertEquals(listOf("d"), InferenceCoordinator.branchImageUris(tree, a2.id))
    }

    @Test
    fun `non-image attachments and text-only branches carry no photos`() {
        val tree = ConversationTree()
        val doc = AttachmentItem(name = "notes.txt", mimeType = "text/plain", uriString = "doc")
        val u1 = tree.addRootMessage("USER", "One", attachments = listOf(doc))
        val a1 = tree.appendChild(u1.id, "AI", "")

        assertEquals(emptyList<String>(), InferenceCoordinator.branchImageUris(tree, a1.id))
    }

    @Test
    fun `more photos than the model takes at once is an explicit error`() {
        assertNull(InferenceCoordinator.branchPictureLimitProblem(10))
        val problem = InferenceCoordinator.branchPictureLimitProblem(11)
        assertNotNull(problem)
        assertTrue(problem!!, problem.contains("11 pictures"))
    }

    @Test
    fun `a missing stored photo names which one`() {
        assertEquals(
            "Could not read picture 2 of 3 in this conversation. The file may have been deleted or moved.",
            InferenceCoordinator.unreadablePictureMessage(1, 3),
        )
        assertEquals("Could not read the attached image.", InferenceCoordinator.unreadablePictureMessage(0, 1))
    }

    @Test
    fun `the gauge starts a turn at the last finished reply on its own chain`() {
        val tree = ConversationTree()
        val u1 = tree.addRootMessage("USER", "One")
        val a1 = tree.appendChild(u1.id, "AI", "first")
        a1.contextTokens = 700
        val u2 = tree.appendChild(a1.id, "USER", "Two")
        val a2 = tree.appendChild(u2.id, "AI", "second")
        a2.contextTokens = 1949
        val u3 = tree.appendChild(a2.id, "USER", "Three")
        val a3 = tree.appendChild(u3.id, "AI", "")
        // Regenerating turn 2 starts from turn 1's total, not from the reply it replaces or its descendants.
        val a2b = tree.appendChild(u2.id, "AI", "")
        a2b.isGenerating = true
        a3.isGenerating = true

        assertEquals(700, InferenceCoordinator.contextBeforeTurn(tree, a2b.id))
        assertEquals(1949, InferenceCoordinator.contextBeforeTurn(tree, a3.id))
        assertEquals(0, InferenceCoordinator.contextBeforeTurn(tree, a1.id))
    }

    @Test
    fun `the gauge starts at zero after a context anchor`() {
        val tree = ConversationTree()
        val u1 = tree.addRootMessage("USER", "One")
        val a1 = tree.appendChild(u1.id, "AI", "first")
        a1.contextTokens = 700
        val anchor = anchorAfter(tree, a1.id)
        val u2 = tree.appendChild(anchor.id, "USER", "Two")
        val a2 = tree.appendChild(u2.id, "AI", "")

        assertEquals(0, InferenceCoordinator.contextBeforeTurn(tree, a2.id))
    }

    @Test
    fun `the context line carries the live value and the finish reason`() {
        val line = InferenceCoordinator.spokeContextTurnLine(
            nodeId = "n2",
            parentId = "n1",
            modality = "VISION",
            statsPresent = true,
            statsContextTokens = 2021,
            sawBeat = true,
            lastBeat = 2021,
            liveShown = 2021,
            finishReason = "LENGTH",
            enginePublished = true,
            nodeContextTokens = 2021,
            contextWindow = 16384,
            model = "Gemma 4 E2B",
            route = "r",
            hubRoute = "r",
        )
        assertTrue(line, line.contains("liveShown=2021 finish=LENGTH"))
    }
}