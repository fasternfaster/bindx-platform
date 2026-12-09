package org.bindx.chat.ui.components

import org.bindx.chat.tools.MemoryUndo
import org.bindx.chat.tools.RememberedFact
import org.bindx.chat.tools.ToolRound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkingTurnPromotionsTest {
    @Test
    fun `promotedGeneratedImages promotes generate_image URIs only when collapsed`() {
        val rounds = listOf(
            ToolRound(
                id = "r1",
                name = "generate_image",
                arguments = """{"prompt":"a red fox"}""",
                result = "Generated",
                error = false,
                preface = "",
                imageUri = "file:///tmp/fox.png",
            ),
            ToolRound(
                id = "r2",
                name = "generate_image",
                arguments = """{"prompt":"failed"}""",
                result = "Error",
                error = true,
                preface = "",
                imageUri = "file:///tmp/fail.png",
            ),
            ToolRound(
                id = "r3",
                name = "web_search",
                arguments = """{"query":"fox"}""",
                result = "Results",
                error = false,
                preface = "",
                imageUri = "file:///tmp/search.png",
            ),
        )

        val promoted = promotedGeneratedImages(
            rounds = rounds,
            collapseWork = true,
            workOpen = false,
            answerText = "Here is your fox.",
            nodeGeneratedImageUri = null,
        )
        assertEquals(1, promoted.size)
        assertEquals("file:///tmp/fox.png", promoted[0].uri)

        assertTrue(
            promotedGeneratedImages(
                rounds = rounds,
                collapseWork = true,
                workOpen = true,
                answerText = "Here is your fox.",
                nodeGeneratedImageUri = null,
            ).isEmpty(),
        )
        assertTrue(
            promotedGeneratedImages(
                rounds = rounds,
                collapseWork = false,
                workOpen = false,
                answerText = "Here is your fox.",
                nodeGeneratedImageUri = null,
            ).isEmpty(),
        )
        assertTrue(
            promotedGeneratedImages(
                rounds = rounds,
                collapseWork = true,
                workOpen = false,
                answerText = "See ![fox](file:///tmp/fox.png)",
                nodeGeneratedImageUri = null,
            ).isEmpty(),
        )
        assertTrue(
            promotedGeneratedImages(
                rounds = rounds,
                collapseWork = true,
                workOpen = false,
                answerText = "Here is your fox.",
                nodeGeneratedImageUri = "file:///tmp/fox.png",
            ).isEmpty(),
        )
    }

    @Test
    fun `promotedMemoryWrittenCards surfaces saved and updated memories and ignores deleted or error`() {
        val createdUndo = MemoryUndo.created("favorite_color")
        val updatedUndo = MemoryUndo.replaced("city", RememberedFact("city", "Austin", "2026-12-01"))
        val deletedUndo = MemoryUndo.deleted(RememberedFact("old_key", "val", "2026-12-01"))

        val rounds = listOf(
            ToolRound(
                id = "m1",
                name = "remember",
                arguments = """{"name":"favorite_color","text":"cobalt blue"}""",
                result = "Saved.",
                error = false,
                preface = "",
                memoryUndo = createdUndo,
            ),
            ToolRound(
                id = "m2",
                name = "remember",
                arguments = """{"name":"city","text":"Seattle"}""",
                result = "Updated.",
                error = false,
                preface = "",
                memoryUndo = updatedUndo,
            ),
            ToolRound(
                id = "m3",
                name = "forget",
                arguments = """{"name":"old_key"}""",
                result = "Forgot.",
                error = false,
                preface = "",
                memoryUndo = deletedUndo,
            ),
            ToolRound(
                id = "m4",
                name = "remember",
                arguments = """{"name":"bad","text":"x"}""",
                result = "Error",
                error = true,
                preface = "",
                memoryUndo = createdUndo,
            ),
        )

        val cards = promotedMemoryWrittenCards(rounds)
        assertEquals(2, cards.size)
        assertEquals("favorite_color", cards[0].name)
        assertEquals("cobalt blue", cards[0].fact)
        assertFalse(cards[0].isUpdate)
        assertTrue(cards[0].chip.canUndo)

        assertEquals("city", cards[1].name)
        assertEquals("Seattle", cards[1].fact)
        assertTrue(cards[1].isUpdate)
        assertTrue(cards[1].chip.canUndo)
    }
}
