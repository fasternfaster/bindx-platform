package org.bindx.runtime.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MmprojCatalogTest {

    @Test
    fun `paired projector uri is the sibling mmproj gguf`() {
        val models = ScannedModelAssembler.assemble(
            listOf(
                scanned("gemma-4-E2B-it-Q4_K_M.gguf", "file:///models/gemma-4-E2B-it-Q4_K_M.gguf"),
                scanned("mmproj-gemma-4-E2B-it-BF16.gguf", "file:///models/mmproj-gemma-4-E2B-it-BF16.gguf")
            )
        )
        assertEquals(1, models.size)
        assertEquals(
            "file:///models/mmproj-gemma-4-E2B-it-BF16.gguf",
            models[0].pairedProjectorUriString
        )
    }

    @Test
    fun `text gguf without a projector has a null projector uri`() {
        val models = ScannedModelAssembler.assemble(
            listOf(scanned("llama-3.2-1b.gguf", "file:///models/llama-3.2-1b.gguf"))
        )
        assertEquals(1, models.size)
        assertNull(models[0].pairedProjectorUriString)
    }

    private fun scanned(name: String, uri: String) = ScannedFile(
        name = name,
        length = 2_000_000_000L,
        uriString = uri,
        parentDirName = "models",
        dirKey = "/models",
        openStream = { null }
    )
}
