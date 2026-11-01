package org.bindx.runtime.service

import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextModelSelectionTest {
    private fun model(id: String) = LocalModelEntity(modelId = id, displayName = id, modality = Modality.TEXT_LLM, tier = "SMALL", contextWindow = 0, fileUriString = "file:///m/$id.gguf", sizeBytes = 1)

    private val models = listOf(model("qwen"), model("gemma"))

    @Test
    fun exactIdIsSelected() {
        val r = TextModelSelection.select(models, "gemma")
        assertEquals("gemma", r.model?.modelId)
        assertNull(r.error)
    }

    @Test
    fun missingIdIsRefusedInsteadOfUsingFirstModel() {
        val r = TextModelSelection.select(models, "deleted-model")
        assertNull(r.model)
        assertEquals("Model 'deleted-model' is not installed.", r.error)
    }

    @Test
    fun noIdUsesFirstInstalledModel() {
        assertEquals("qwen", TextModelSelection.select(models, null).model?.modelId)
        assertEquals("qwen", TextModelSelection.select(models, " ").model?.modelId)
        assertNull(TextModelSelection.select(emptyList(), null).model)
    }
}
