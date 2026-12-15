package org.bindx.manager.ui

import java.io.File
import org.bindx.manager.ui.data.ModelCatalog
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.runtime.common.ui.DEFAULT_MOE_CACHE_MB
import org.bindx.runtime.common.ui.calculateCommonModelRam
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogMoeRamEstimateTest {
    private val assetText = File("src/main/assets/" + ModelCatalog.ASSET).readText()

    @Test
    fun qwen4InShippedCatalogUsesBoundedMoeRamEstimate() {
        val catalog = ModelCatalog.parse(assetText)
        val qwen4 = catalog.models.firstOrNull { it.id == "qwen4-35b-a3b-nvfp4" }
        assertNotNull("Expected qwen4-35b-a3b-nvfp4 in model_catalog.json", qwen4)
        qwen4!!

        assertTrue(qwen4.isMoeExpertStreamed())
        assertEquals(DEFAULT_MOE_CACHE_MB, qwen4.estimatedMoeCacheMb())

        val totalDiskBytes = qwen4.packageFiles.sumOf { it.sizeBytes }
        assertTrue("Expected ~44 GB package on disk", totalDiskBytes > 40_000_000_000L)

        val est = calculateCommonModelRam(
            weightBytes = totalDiskBytes,
            contextSize = qwen4.verifiedContext,
            totalRamBytes = 12L * 1024L * 1024L * 1024L,
            availRamBytes = 5L * 1024L * 1024L * 1024L,
            cacheOverheadMb = qwen4.cacheOverheadMb,
            moeCacheMb = qwen4.estimatedMoeCacheMb(),
        )
        assertTrue(
            "Qwen 4 should not report >100% of 12 GB RAM (got ${(est.ofTotal * 100).toInt()}%)",
            est.ofTotal < 0.55f,
        )
        assertFalse(est.isHighPressure)
    }

    @Test
    fun denseModelsInShippedCatalogAreNotMarkedAsMoe() {
        val catalog = ModelCatalog.parse(assetText)
        val denseIds = catalog.models.filterNot { it.id == "qwen4-35b-a3b-nvfp4" }
        assertTrue(denseIds.isNotEmpty())
        for (model in denseIds) {
            assertFalse(
                "Expected dense/non-MoE model ${model.id} not to be flagged as MoE",
                model.isMoeExpertStreamed(),
            )
            assertEquals(0, model.estimatedMoeCacheMb())
        }
    }

    @Test
    fun hubSearchLargeMoeNamingPatternsAreRecognized() {
        val moeSamples = listOf(
            CatalogModel("qwen3-30b-a3b", "Qwen3-30B-A3B", "TEXT_LLM", "LARGE", "18.0 GB", "", hfRepo = "Qwen/Qwen3-30B-A3B-GGUF"),
            CatalogModel("gemma-4-26b", "gemma-4-26B-A4B-it", "TEXT_LLM", "LARGE", "16.0 GB", "", hfRepo = "unsloth/gemma-4-26B-A4B-it-GGUF"),
            CatalogModel("mixtral", "Mixtral 8x7B Instruct", "TEXT_LLM", "LARGE", "26.0 GB", ""),
            CatalogModel("llama4", "Llama-4-Scout-17B-16E", "TEXT_LLM", "LARGE", "60.0 GB", ""),
            CatalogModel("deepseek-moe", "DeepSeek-MoE-16B", "TEXT_LLM", "LARGE", "10.0 GB", ""),
        )
        for (model in moeSamples) {
            assertTrue("Expected ${model.name} to be recognized as MoE", model.isMoeExpertStreamed())
        }

        val denseSamples = listOf(
            CatalogModel("gemma-4-e4b", "Gemma 4 E4B Instruct", "TEXT_LLM", "MEDIUM", "3.0 GB", "", hfRepo = "lmstudio-community/gemma-4-E4B-it-GGUF"),
            CatalogModel("llama-3.3-70b", "Llama 3.3 70B Instruct", "TEXT_LLM", "LARGE", "40.0 GB", ""),
            CatalogModel("qwen2.5-7b", "Qwen 2.5 7B Instruct", "TEXT_LLM", "MEDIUM", "4.7 GB", ""),
        )
        for (model in denseSamples) {
            assertFalse("Expected ${model.name} NOT to be recognized as MoE", model.isMoeExpertStreamed())
        }
    }
}
