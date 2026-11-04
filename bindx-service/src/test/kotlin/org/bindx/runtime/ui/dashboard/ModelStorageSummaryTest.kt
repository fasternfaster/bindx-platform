package org.bindx.runtime.ui.dashboard

import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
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
}
