package org.bindx.chat.data

import org.bindx.chat.viewmodel.InferenceCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextImageSanitizationTest {
    @Test
    fun `calculateActiveTokens does not explode on large base64 image strings`() {
        val tree = ConversationTree()
        val userNode = tree.addRootMessage("USER", "Draw an astronaut on Mars")

        // Simulate 460KB base64 string
        val dummyBase64 = "iVBORw0KGgoAAAANSUhEUgAA".repeat(15000)
        val imageMarkdown = "![astronaut](data:image/png;base64,$dummyBase64)"
        tree.appendChild(userNode.id, "AI", imageMarkdown)

        val totalTokens = tree.calculateActiveTokens()
        // If raw base64 chars were counted (360k / 4), this would be ~90,000 tokens!
        // With sanitization, it should be well under 50 tokens.
        assertTrue("Tokens should be small (< 50) but was $totalTokens", totalTokens < 50)
    }

    @Test
    fun `sanitizeContextText replaces base64 image markdown with compact descriptor`() {
        val prompt = "A futuristic cyber city"
        val dummyBase64 = "AAAA".repeat(1000)
        val rawAssistantTurn = "Here is your render:\n\n![$prompt](data:image/png;base64,$dummyBase64)\n\nHope you like it!"

        val sanitized = InferenceCoordinator.sanitizeContextText(rawAssistantTurn)
        assertFalse("Sanitized text should not contain data:image/", sanitized.contains("data:image/"))
        assertTrue(
            "Sanitized text should contain generated image descriptor",
            sanitized.contains("[Generated Image: \"A futuristic cyber city\"]"),
        )
        assertTrue("Sanitized text should preserve surround text", sanitized.contains("Here is your render:"))
        assertTrue("Sanitized text should preserve surround text", sanitized.contains("Hope you like it!"))
    }

    @Test
    fun `strips leading slash from historical user image turns`() {
        assertEquals("a cat", InferenceCoordinator.sanitizeContextText("/image a cat"))
        assertEquals("a tree", InferenceCoordinator.sanitizeContextText("/draw a tree"))
        assertEquals("what color is the cat?", InferenceCoordinator.sanitizeContextText("what color is the cat?"))
    }
}
