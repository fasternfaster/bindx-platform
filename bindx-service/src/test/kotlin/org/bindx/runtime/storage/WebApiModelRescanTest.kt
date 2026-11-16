package org.bindx.runtime.storage

import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebApiModelRescanTest {

    @Test
    fun `web api model entity preserves isCloud and format API`() {
        val model = LocalModelEntity(
            modelId = "gpt-4o",
            displayName = "GPT-4o",
            modality = Modality.TEXT_LLM,
            tier = "LARGE",
            contextWindow = 128000,
            fileUriString = "webapi://ep-openai/gpt-4o",
            sizeBytes = 0L,
            isAvailable = true,
            isCloud = true,
            providerName = "OpenAI",
        )

        assertTrue(model.isCloud)
        assertEquals("OpenAI", model.providerName)
        assertEquals("webapi://ep-openai/gpt-4o", model.fileUriString)
        assertEquals(0L, model.sizeBytes)
        assertEquals(128000, model.contextWindow)
    }

    @Test
    fun `filtering non-cloud models retains cloud models across rescan simulation`() {
        val cloudModel = LocalModelEntity(
            modelId = "gpt-4o",
            displayName = "GPT-4o",
            modality = Modality.TEXT_LLM,
            tier = "LARGE",
            contextWindow = 128000,
            fileUriString = "webapi://ep-openai/gpt-4o",
            sizeBytes = 0L,
            isAvailable = true,
            isCloud = true,
            providerName = "OpenAI",
        )
        val newDiscovered = listOf(
            LocalModelEntity(
                modelId = "new-local",
                displayName = "New Local",
                modality = Modality.TEXT_LLM,
                tier = "SMALL",
                contextWindow = 4096,
                fileUriString = "file:///models/new.gguf",
                sizeBytes = 2000L,
                isAvailable = true,
                isCloud = false,
            ),
        )

        val committed = org.bindx.runtime.cloud.CloudCatalog.merge(newDiscovered, listOf(cloudModel))

        assertEquals(2, committed.size)
        assertTrue(committed.any { it.modelId == "webapi://ep-openai/gpt-4o" && it.isCloud })
        assertTrue(committed.any { it.modelId == "new-local" && !it.isCloud })
        assertFalse(committed.any { it.modelId == "old-local" })
    }
}
