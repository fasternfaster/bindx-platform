package org.bindx.runtime.common.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTableCardTest {
    @Test
    fun emptyHeaderReturnsEmptyWidths() {
        assertTrue(computeTableColumnWidthsDp(emptyList(), emptyList(), 400f).isEmpty())
    }

    @Test
    fun columnsExpandWhenRotatingFromPortraitToLandscape() {
        val header = listOf("Model", "Speed", "Notes")
        val rows = listOf(
            listOf("Qwen3", "24 tok/s", "Fastest on Snapdragon 8 Elite"),
            listOf("Gemma4", "18 tok/s", "Balanced reasoning and multimodal support"),
        )
        val portrait = computeTableColumnWidthsDp(header, rows, availableWidthDp = 340f)
        val landscape = computeTableColumnWidthsDp(header, rows, availableWidthDp = 780f)

        assertEquals(3, portrait.size)
        assertEquals(3, landscape.size)
        assertEquals(340f, portrait.sum(), 0.01f)
        assertEquals(780f, landscape.sum(), 0.01f)
        for (i in header.indices) {
            assertTrue("Column $i should expand in landscape", landscape[i] > portrait[i])
        }
        assertTrue("Longer Notes column should be wider than Speed", landscape[2] > landscape[1])
    }

    @Test
    fun narrowViewportWithManyColumnsKeepsMinWidthAndGrowsMonotonically() {
        val header = listOf("A", "B", "C", "D", "E")
        val rows = listOf(listOf("1", "2", "3", "4", "5"))
        val narrow = computeTableColumnWidthsDp(header, rows, availableWidthDp = 340f)
        val wide = computeTableColumnWidthsDp(header, rows, availableWidthDp = 820f)

        assertTrue(narrow.all { it == 104f })
        assertEquals(820f, wide.sum(), 0.01f)
        for (i in header.indices) {
            assertTrue(wide[i] >= narrow[i])
        }
    }
}
