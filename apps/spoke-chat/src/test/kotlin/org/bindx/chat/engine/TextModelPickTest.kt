package org.bindx.chat.engine

import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextModelPickTest {
    @Test
    fun catalogIdWinsOverAnEarlierRowWithTheSameName() {
        val installed = model(id = "LFM3-1.7B", name = "LFM3-1.7B")
        val web = model(id = "webapi://ep/LFM3-1.7B", name = "LFM3-1.7B", cloud = true)
        val rows = listOf(installed, web)

        assertEquals(web.id, TextModelPick.resolve(rows, web.id)?.id)
        assertEquals(installed.id, TextModelPick.resolve(rows, installed.id)?.id)
        assertTrue(TextModelPick.rowSelected(web, web.id, rows))
        assertFalse(TextModelPick.rowSelected(installed, web.id, rows))
    }

    @Test
    fun aDisplayNameStillResolvesWhenNoCatalogIdMatches() {
        val only = model(id = "qwen", name = "Qwen")
        assertEquals("qwen", TextModelPick.resolve(listOf(only), "Qwen")?.id)
        assertTrue(TextModelPick.rowSelected(only, "Qwen", listOf(only)))
    }

    @Test
    fun aSharedDisplayNameKeepsTheFirstRowUntilAnIdIsSaved() {
        val installed = model(id = "file-lfm", name = "LFM3")
        val web = model(id = "webapi://ep/LFM3", name = "LFM3", cloud = true)
        val rows = listOf(installed, web)

        assertEquals(installed.id, TextModelPick.resolve(rows, "LFM3")?.id)
        assertTrue(TextModelPick.rowSelected(installed, "LFM3", rows))
        assertTrue(TextModelPick.rowSelected(web, "LFM3", rows))
    }

    @Test
    fun aBlankKeySelectsNothing() {
        val row = model(id = "qwen", name = "Qwen")
        assertNull(TextModelPick.resolve(listOf(row), null))
        assertNull(TextModelPick.resolve(listOf(row), "  "))
        assertFalse(TextModelPick.rowSelected(row, null, listOf(row)))
    }

    private fun model(id: String, name: String, cloud: Boolean = false) = ModelOption(
        id = id,
        name = name,
        modality = Modality.TEXT_LLM,
        tier = "NANO",
        sizeText = "",
        isCloud = cloud,
    )
}
