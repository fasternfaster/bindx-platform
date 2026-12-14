package org.bindx.runtime.ui.dashboard

import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.storage.DuplicateModelGroup
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelStorageSummaryTest {
    private fun model(
        id: String,
        sizeBytes: Long,
        uri: String = "file:///storage/emulated/0/Documents/LLM Models/$id.gguf",
    ) = LocalModelEntity(
        modelId = id,
        displayName = id,
        modality = Modality.TEXT_LLM,
        tier = "SMALL",
        contextWindow = 4096,
        fileUriString = uri,
        sizeBytes = sizeBytes,
    )

    @Test
    fun `formatTotalModelStorageSummary formats gigabytes and plural model count`() {
        val summary = formatTotalModelStorageSummary(4_800_000_000L, 5)
        assertEquals("Total Model Storage: 4.8 GB across 5 models", summary)
    }

    @Test
    fun `formatTotalModelStorageSummary formats megabytes and singular model count`() {
        val summary = formatTotalModelStorageSummary(705L * 1024L * 1024L, 1)
        assertEquals("Total Model Storage: 705 MB across 1 model", summary)
    }

    @Test
    fun `formatTotalModelStorageSummary handles empty catalog`() {
        val summary = formatTotalModelStorageSummary(0L, 0)
        assertEquals("Total Model Storage: 0 MB across 0 models", summary)
    }

    @Test
    fun `resolveTotalModelStorageBytes uses scanned total when larger due to sidecars and companions`() {
        val models = listOf(
            model("m1", 1_000_000_000L),
            model("m2", 2_000_000_000L),
        )
        // Scanned total includes mmproj and json sidecars (+250 MB)
        val total = resolveTotalModelStorageBytes(models, scannedTotalBytes = 3_250_000_000L)
        assertEquals(3_250_000_000L, total)
    }

    @Test
    fun `resolveTotalModelStorageBytes falls back to sum of model sizes when scanned total is unset`() {
        val models = listOf(
            model("m1", 1_500_000_000L),
            model("m2", 3_300_000_000L),
        )
        val total = resolveTotalModelStorageBytes(models, scannedTotalBytes = 0L)
        assertEquals(4_800_000_000L, total)
    }

    @Test
    fun `resolveTotalModelStorageBytes adds model cache bytes to model storage total`() {
        val models = listOf(
            model("m1", 1_500_000_000L),
            model("m2", 3_300_000_000L),
        )
        val total = resolveTotalModelStorageBytes(
            models = models,
            scannedTotalBytes = 5_000_000_000L,
            cacheTotalBytes = 10_360_000_000L,
        )
        assertEquals(15_360_000_000L, total)
    }

    @Test
    fun `formatFolderModelSummary includes folder model count and storage size`() {
        val folderUri = "file:///storage/emulated/0/Documents/LLM Models"
        val models = listOf(
            model("m1", 300L * 1024L * 1024L, "$folderUri/m1.gguf"),
            model("m2", 405L * 1024L * 1024L, "$folderUri/m2.gguf"),
            model("other", 900L * 1024L * 1024L, "file:///storage/emulated/0/Download/other.gguf"),
        )
        val summary = formatFolderModelSummary(models, folderUri)
        assertEquals("2 models found (705 MB) • Tap to browse", summary)
    }

    @Test
    fun `resolveFileBrowserDocumentId decodes SAF tree and file URIs with spaces`() {
        assertEquals(
            "primary:Documents/LLM Models",
            resolveFileBrowserDocumentId("content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models"),
        )
        assertEquals(
            "primary:Documents/LLM Models",
            resolveFileBrowserDocumentId("file:///storage/emulated/0/Documents/LLM%20Models"),
        )
        assertEquals(
            "primary:Documents/LLM Models",
            resolveFileBrowserDocumentId("file:///sdcard/Documents/LLM Models"),
        )
    }

    @Test
    fun `formatFolderModelSummary includes unindexed duplicate copy bytes inside folder`() {
        val folderUri = "file:///sdcard/Documents/LLM Models"
        val copyA = model("stable_diffusion_v2_1", 1_380_000_000L, "$folderUri/sd21-context-bin/text_encoder.bin")
        val copyB = model("stable_diffusion_v2_1", 420_000_000L, "$folderUri/sd21-onnx/text_encoder.bin")
        val dupGroup = DuplicateModelGroup(
            modelId = "stable_diffusion_v2_1",
            displayName = "Stable-Diffusion-v2.1",
            copies = listOf(copyA, copyB),
        )
        val summary = formatFolderModelSummary(listOf(copyA), folderUri, listOf(dupGroup))
        assertEquals("1 model found (1.8 GB) • Tap to browse", summary)
    }

    @Test
    fun `resolveDuplicatesToDelete returns unselected copies only after user chooses copy to keep`() {
        val copyA = model("stable_diffusion_v2_1", 1_380_000_000L, "file:///sdcard/Documents/LLM Models/sd21-a/text_encoder.bin")
        val copyB = model("stable_diffusion_v2_1", 420_000_000L, "file:///sdcard/Documents/LLM Models/sd21-b/text_encoder.bin")
        val group = DuplicateModelGroup(
            modelId = "stable_diffusion_v2_1",
            displayName = "Stable-Diffusion-v2.1",
            copies = listOf(copyA, copyB),
        )

        // Neither copy chosen yet -> nothing deleted
        assertEquals(emptyList<LocalModelEntity>(), resolveDuplicatesToDelete(listOf(group), emptyMap()))

        // User chooses copyA to keep -> copyB is returned for deletion
        assertEquals(
            listOf(copyB),
            resolveDuplicatesToDelete(listOf(group), mapOf("stable_diffusion_v2_1" to copyA.fileUriString)),
        )

        // User chooses copyB to keep -> copyA is returned for deletion
        assertEquals(
            listOf(copyA),
            resolveDuplicatesToDelete(listOf(group), mapOf("stable_diffusion_v2_1" to copyB.fileUriString)),
        )
    }
}
