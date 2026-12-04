package org.bindx.chat.viewmodel.coordinators

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.nio.file.Files
import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogCacheTest {

    private fun contextWithFilesDir(dir: File): Context = object : ContextWrapper(null) {
        override fun getFilesDir(): File = dir
    }

    @Test
    fun saveAndLoadHydratesCloudAsCheckingAndClearsLocalResidency() {
        val tempDir = Files.createTempDirectory("catalog_cache_test").toFile()
        try {
            val context = contextWithFilesDir(tempDir)

            val localModel = ModelOption(
                id = "gemma-4-e4b",
                name = "Gemma 4 E4B",
                modality = Modality.TEXT_LLM,
                tier = "MEDIUM",
                sizeText = "2.5 GB",
                isCloud = false,
                note = "Active in RAM • Zero Latency",
                sizeBytes = 2_500_000_000L,
                contextWindow = 8192,
                format = "LITERT",
                modalitiesCsv = "TEXT_LLM,VISION",
                isAvailable = true,
                canCallTools = true,
                canThink = true,
                loadedContextWindow = 8192,
                growContext = true,
            )
            val cloudModel = ModelOption(
                id = "webapi://openai/gpt-4o",
                name = "GPT-4o",
                modality = Modality.TEXT_LLM,
                tier = "HIGH",
                sizeText = "",
                isCloud = true,
                note = "☁️ OpenAI",
                contextWindow = 128000,
                format = "API",
                modalitiesCsv = "TEXT_LLM,VISION",
                isAvailable = true,
                classificationError = null,
                providerName = "OpenAI",
                canCallTools = true,
                canThink = false,
            )

            CatalogCache.save(context, listOf(localModel, cloudModel))
            val loaded = CatalogCache.load(context)

            assertEquals(2, loaded.size)

            val loadedLocal = loaded[0]
            assertEquals("gemma-4-e4b", loadedLocal.id)
            assertTrue(loadedLocal.isAvailable)
            assertNull(loadedLocal.classificationError)
            assertEquals(0, loadedLocal.loadedContextWindow)
            assertEquals("100% On-Device • Private & Offline", loadedLocal.note)
            assertEquals(true, loadedLocal.canCallTools)
            assertEquals(true, loadedLocal.canThink)
            assertTrue(loadedLocal.growContext)

            val loadedCloud = loaded[1]
            assertEquals("webapi://openai/gpt-4o", loadedCloud.id)
            assertTrue(loadedCloud.isCloud)
            assertFalse("Cached cloud model must hydrate as unavailable until ping completes", loadedCloud.isAvailable)
            assertEquals(CatalogCache.CLOUD_CHECKING_ERROR, loadedCloud.classificationError)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun missingOrCorruptCacheReturnsEmptyList() {
        val tempDir = Files.createTempDirectory("catalog_cache_corrupt").toFile()
        try {
            val context = contextWithFilesDir(tempDir)

            assertTrue(CatalogCache.load(context).isEmpty())

            java.io.File(tempDir, "catalog_cache.json").writeText("{not valid json")
            assertTrue(CatalogCache.load(context).isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun clearRemovesPersistedCatalogCache() {
        val tempDir = Files.createTempDirectory("catalog_cache_clear").toFile()
        try {
            val context = contextWithFilesDir(tempDir)
            val model = ModelOption(
                id = "webapi://openai/gpt-4o",
                name = "GPT-4o",
                modality = Modality.TEXT_LLM,
                tier = "HIGH",
                sizeText = "",
                isCloud = true,
            )
            CatalogCache.save(context, listOf(model))
            assertEquals(1, CatalogCache.load(context).size)

            CatalogCache.clear(context)
            assertTrue(CatalogCache.load(context).isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
