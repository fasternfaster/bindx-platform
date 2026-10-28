package org.bindx.chat.data

import org.bindx.chat.viewmodel.InferenceCoordinator
import org.junit.Assert.assertEquals
import org.junit.Test

class StoredContextTokensTest {

    @Test
    fun `last finished reply supplies the engine total`() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "Describe these.")
        val ai = tree.appendChild(user.id, "AI", "Three photos.")
        tree.nodes[ai.id]!!.contextTokens = 1520

        assertEquals(1520, InferenceCoordinator.storedContextTokens(tree))
    }

    @Test
    fun `each branch restores its own total`() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "Describe these.")
        val first = tree.appendChild(user.id, "AI", "Reply one.")
        val second = tree.appendChild(user.id, "AI", "Reply two.")
        tree.nodes[first.id]!!.contextTokens = 900
        tree.nodes[second.id]!!.contextTokens = 1700

        tree.nodes[user.id]!!.activeChildIndex = 0
        assertEquals(900, InferenceCoordinator.storedContextTokens(tree))
        tree.nodes[user.id]!!.activeChildIndex = 1
        assertEquals(1700, InferenceCoordinator.storedContextTokens(tree))
    }

    @Test
    fun `a reply that published nothing reports unknown`() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "Hi")
        tree.appendChild(user.id, "AI", "Hello.")

        assertEquals(0, InferenceCoordinator.storedContextTokens(tree))
    }

    @Test
    fun `an anchor after the reply makes the stored total stale`() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What is the capital of France?")
        val ai = tree.appendChild(user.id, "AI", "Paris is the capital of France and its largest city.")
        tree.nodes[ai.id]!!.contextTokens = 400

        tree.compressContext()

        assertEquals(0, InferenceCoordinator.storedContextTokens(tree))
    }

    @Test
    fun `context total survives the session json`() {
        val node = MessageNode(sender = "AI", text = "ok", contextTokens = 1234)
        val back = MessageNode.fromJson(node.toJson())

        assertEquals(1234, back.contextTokens)
    }

    @Test
    fun `older session json without a total reads as unknown`() {
        val json = MessageNode(sender = "AI", text = "ok").toJson().apply { remove("contextTokens") }

        assertEquals(0, MessageNode.fromJson(json).contextTokens)
    }

    @Test
    fun `finish reason survives the session json and older sessions read as unknown`() {
        val capped = MessageNode(sender = "AI", text = "cut", finishReason = "LENGTH")
        assertEquals("LENGTH", MessageNode.fromJson(capped.toJson()).finishReason)
        val older = MessageNode(sender = "AI", text = "ok").toJson().apply { remove("finishReason") }
        assertEquals(null, MessageNode.fromJson(older).finishReason)
        assertEquals(null, MessageNode.fromJson(MessageNode(sender = "AI", text = "ok").toJson()).finishReason)
    }}
