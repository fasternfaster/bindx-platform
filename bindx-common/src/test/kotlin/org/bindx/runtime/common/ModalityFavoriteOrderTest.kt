package org.bindx.runtime.common

import org.bindx.runtime.common.ui.favoriteModalitiesShown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModalityFavoriteOrderTest {
    private data class Row(val id: String, val source: String, val providerName: String = "", val available: Boolean = true)

    private fun order(rows: List<Row>, modality: String, book: FavoriteBook): List<String> = ModalityFavorites.orderFavoritesFirst(
        rows = rows,
        modality = modality,
        favorites = book,
        id = { it.id },
        source = { it.source },
        providerName = { it.providerName },
        available = { it.available },
    ).map { it.id }

    @Test
    fun localFavoriteThenProviderFavoritesThenTheExistingOrder() {
        val rows = listOf(
            Row("qwen", ModalityFavorites.LOCAL_SOURCE),
            Row("gemma", ModalityFavorites.LOCAL_SOURCE),
            Row("webapi://zeta/big", "zeta", "Zeta"),
            Row("webapi://alpha/small", "alpha", "Alpha"),
            Row("piper", ModalityFavorites.LOCAL_SOURCE),
        )
        val book = FavoriteBook()
            .set("TEXT_LLM", ModalityFavorites.LOCAL_SOURCE, "gemma")
            .set("TEXT_LLM", "zeta", "webapi://zeta/big")
            .set("TEXT_LLM", "alpha", "webapi://alpha/small")
        assertEquals(
            listOf("gemma", "webapi://alpha/small", "webapi://zeta/big", "qwen", "piper"),
            order(rows, "TEXT_LLM", book),
        )
    }

    @Test
    fun providerNamesSortIgnoringCase() {
        val rows = listOf(
            Row("webapi://m/z", "m", "zeta"),
            Row("webapi://a/a", "a", "Alpha"),
            Row("webapi://b/b", "b", "beta"),
        )
        val book = FavoriteBook()
            .set("TTS", "m", "webapi://m/z")
            .set("TTS", "a", "webapi://a/a")
            .set("TTS", "b", "webapi://b/b")
        assertEquals(
            listOf("webapi://a/a", "webapi://b/b", "webapi://m/z"),
            order(rows, "TTS", book),
        )
    }

    @Test
    fun localSlotDoesNotReplaceAProviderAndProvidersStaySeparate() {
        val book = FavoriteBook()
            .set("TEXT_LLM", ModalityFavorites.LOCAL_SOURCE, "local-a")
            .set("TEXT_LLM", "alpha", "api-a")
            .set("TEXT_LLM", "zeta", "api-z")
            .set("TEXT_LLM", ModalityFavorites.LOCAL_SOURCE, "local-b")
        assertEquals("local-b", book.modelId("TEXT_LLM", ModalityFavorites.LOCAL_SOURCE))
        assertEquals("api-a", book.modelId("TEXT_LLM", "alpha"))
        assertEquals("api-z", book.modelId("TEXT_LLM", "zeta"))
        assertEquals("local-b", book.modelId("TEXT", ModalityFavorites.LOCAL_SOURCE))
    }

    @Test
    fun settingASlotReplacesOnlyThatModalityAndSource() {
        val book = FavoriteBook()
            .set("TEXT_LLM", ModalityFavorites.LOCAL_SOURCE, "omni")
            .set("VISION", ModalityFavorites.LOCAL_SOURCE, "omni")
            .set("TEXT_LLM", "alpha", "api-a")
            .set("TEXT_LLM", ModalityFavorites.LOCAL_SOURCE, "qwen")
        assertEquals("qwen", book.modelId("TEXT_LLM", ModalityFavorites.LOCAL_SOURCE))
        assertEquals("omni", book.modelId("VISION", ModalityFavorites.LOCAL_SOURCE))
        assertEquals("api-a", book.modelId("TEXT_LLM", "alpha"))
        assertEquals(listOf("VISION"), book.modalitiesFor("omni", ModalityFavorites.LOCAL_SOURCE))
    }

    @Test
    fun clearingOneModalityLeavesTheOthers() {
        val book = FavoriteBook()
            .set("TEXT_LLM", ModalityFavorites.LOCAL_SOURCE, "omni")
            .set("VISION", ModalityFavorites.LOCAL_SOURCE, "omni")
            .set("STT", ModalityFavorites.LOCAL_SOURCE, "omni")
            .set("TTS", "alpha", "api-a")
            .clear("STT", ModalityFavorites.LOCAL_SOURCE)
            .clear("VISION", "alpha")
        assertEquals(listOf("TEXT_LLM", "VISION"), book.modalitiesFor("omni", ModalityFavorites.LOCAL_SOURCE))
        assertNull(book.modelId("STT", ModalityFavorites.LOCAL_SOURCE))
        assertEquals("api-a", book.modelId("TTS", "alpha"))
        assertEquals(book, book.clear("MISSING", ModalityFavorites.LOCAL_SOURCE))
    }

    @Test
    fun unavailableAndMissingFavoritesAreAbsent() {
        val rows = listOf(
            Row("qwen", ModalityFavorites.LOCAL_SOURCE),
            Row("webapi://down/old", "down", "Down", available = false),
            Row("webapi://up/live", "up", "Up"),
            Row("disabled", ModalityFavorites.LOCAL_SOURCE, available = false),
        )
        val book = FavoriteBook()
            .set("TEXT_LLM", ModalityFavorites.LOCAL_SOURCE, "not-installed")
            .set("TEXT_LLM", "down", "webapi://down/old")
            .set("TEXT_LLM", "up", "webapi://up/live")
            .set("VISION", ModalityFavorites.LOCAL_SOURCE, "disabled")
        assertEquals(
            listOf("webapi://up/live", "qwen", "disabled"),
            order(rows, "TEXT_LLM", book),
        )
        assertFalse(order(rows, "TEXT_LLM", book).contains("webapi://down/old"))
        assertFalse(order(rows, "VISION", book).contains("disabled"))
        assertEquals(listOf("qwen", "webapi://up/live"), order(rows, "VISION", book).filter { it != "webapi://down/old" })
    }

    @Test
    fun bookRoundTripsAndIgnoresAModalityTheModelDoesNotHave() {
        val book = FavoriteBook()
            .set("TEXT", ModalityFavorites.LOCAL_SOURCE, "gemma")
            .set("not-a-modality", "alpha", "api")
            .set("TTS", "alpha", "webapi://alpha/voice")
        assertEquals(book, ModalityFavorites.decode(ModalityFavorites.encode(book)))
        assertNull(book.modelId("not-a-modality", "alpha"))
        assertEquals(
            listOf("TEXT_LLM"),
            favoriteModalitiesShown("TEXT_LLM,VISION,TTS", "TEXT_LLM", "TEXT_LLM"),
        )
        assertEquals(
            listOf("TEXT_LLM", "STT", "TTS"),
            favoriteModalitiesShown(listOf("TEXT_LLM", "STT", "TTS", "VISION"), "TEXT_LLM", "TEXT_LLM,STT,TTS"),
        )
        assertTrue(ModalityFavorites.pickable(isCloud = false, isAvailable = true, error = null))
        assertFalse(ModalityFavorites.pickable(isCloud = false, isAvailable = false, error = null))
        assertFalse(ModalityFavorites.pickable(isCloud = true, isAvailable = false, error = "offline"))
        assertFalse(ModalityFavorites.pickable(isCloud = true, isAvailable = true, error = "Connection timeout"))
        assertTrue(ModalityFavorites.pickable(isCloud = true, isAvailable = true, error = null))
        assertEquals("prov-1", ModalityFavorites.sourceKey("webapi://prov-1/gpt", isCloud = true))
        assertEquals(ModalityFavorites.LOCAL_SOURCE, ModalityFavorites.sourceKey("qwen.gguf", isCloud = false))
        assertEquals("api", ModalityFavorites.sourceKey("gpt-4o", isCloud = true))
    }
}
