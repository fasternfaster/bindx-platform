package org.bindx.manager.ui

import org.bindx.manager.ui.components.catalogRepoAuthor
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogRepoAuthorTest {
    @Test
    fun aNamedAuthorWinsOverTheRepositoryOwner() {
        assertEquals("LiquidAI", catalogRepoAuthor(" LiquidAI ", "other/repo"))
    }

    @Test
    fun aBlankAuthorUsesTheRepositoryOwner() {
        assertEquals(
            "litert-community",
            catalogRepoAuthor("", "litert-community/gemma-4-E2B-it-litert-lm"),
        )
        assertEquals("Qwen", catalogRepoAuthor("  ", " /Qwen/Qwen2.5-0.5B-Instruct-GGUF/ "))
    }

    @Test
    fun aMissingOwnerStaysBlank() {
        assertEquals("", catalogRepoAuthor("", ""))
        assertEquals("", catalogRepoAuthor(" ", "gemma"))
    }
}
