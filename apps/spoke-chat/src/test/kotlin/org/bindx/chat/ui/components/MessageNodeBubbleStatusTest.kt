package org.bindx.chat.ui.components

import org.bindx.chat.data.MessageNode
import org.bindx.core.InferenceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageNodeBubbleStatusTest {
    @Test
    fun updateBubbleStatusTracksConcretePhasesAndClearsOnGenerating() {
        val node = MessageNode(sender = "AI", text = "")
        assertNull(node.bubbleStatusLabel)

        assertTrue(node.updateBubbleStatus(InferenceStatus.LOADING_WEIGHTS))
        assertEquals("Loading model weights...", node.bubbleStatusLabel)

        assertFalse(node.updateBubbleStatus(InferenceStatus.WORKER_ALIVE))
        assertEquals("Loading model weights...", node.bubbleStatusLabel)

        assertTrue(node.updateBubbleStatus(InferenceStatus.COMPILING_SHADERS))
        assertEquals("Compiling shaders...", node.bubbleStatusLabel)

        assertTrue(node.updateBubbleStatus(InferenceStatus.WARMING_UP))
        assertEquals("Warming up engine...", node.bubbleStatusLabel)

        assertTrue(node.updateBubbleStatus(InferenceStatus.GENERATING))
        assertNull(node.bubbleStatusLabel)

        node.updateBubbleStatus(InferenceStatus.LOADING_WEIGHTS)
        node.beginBubbleLoad(1_000L)
        assertNull(node.bubbleStatusLabel)
    }

    @Test
    fun aWebApiTurnSaysItIsReadingThePrompt() {
        val node = MessageNode(sender = "AI", text = "", isCloudTurn = true)
        assertTrue(node.updateBubbleStatus(InferenceStatus.WARMING_UP))
        assertEquals("Reading prompt...", node.bubbleStatusLabel)
        assertFalse(node.updateBubbleStatus(InferenceStatus.WORKER_ALIVE))
        assertEquals("Reading prompt...", node.bubbleStatusLabel)
        assertTrue(node.updateBubbleStatus(InferenceStatus.WORKER_ALIVE, "120/480"))
        assertEquals("Reading prompt... 120/480", node.bubbleStatusLabel)
        assertFalse(node.updateBubbleStatus(InferenceStatus.WORKER_ALIVE, "120/480"))
        assertTrue(node.updateBubbleStatus(InferenceStatus.GENERATING))
        assertNull(node.bubbleStatusLabel)
        assertFalse(node.updateBubbleStatus(InferenceStatus.WORKER_ALIVE, "200/480"))
        assertNull(node.bubbleStatusLabel)
    }

    @Test
    fun aLocalTurnShowsPromptReadProgressWhenReported() {
        val node = MessageNode(sender = "AI", text = "", isCloudTurn = false)
        assertTrue(node.updateBubbleStatus(InferenceStatus.WARMING_UP, "0/325"))
        assertEquals("Reading prompt... 0/325", node.bubbleStatusLabel)
        assertTrue(node.updateBubbleStatus(InferenceStatus.WORKER_ALIVE, "128/325"))
        assertEquals("Reading prompt... 128/325", node.bubbleStatusLabel)
        assertTrue(node.updateBubbleStatus(InferenceStatus.GENERATING))
        assertNull(node.bubbleStatusLabel)
        assertFalse(node.updateBubbleStatus(InferenceStatus.WORKER_ALIVE, "256/325"))
        assertNull(node.bubbleStatusLabel)
    }
}
