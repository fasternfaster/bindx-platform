package org.bindx.runtime.cloud

import org.bindx.core.Modality
import org.bindx.runtime.common.WebApiModelIds
import org.bindx.runtime.data.db.LocalModelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudCatalogTest {
    @Test
    fun `on-device file keeps the shared name and the web api row takes its uri`() {
        val local = model("LFM3-1.7B-QAD-Q4_0", "file:///models/LFM3-1.7B-QAD-Q4_0.gguf")
        val cloud = model(
            "LFM3-1.7B-QAD-Q4_0",
            "webapi://endpoint-llama/LFM3-1.7B-QAD-Q4_0",
            cloud = true,
            provider = "llama native",
        )

        val merged = CloudCatalog.merge(listOf(local), listOf(cloud))

        assertEquals(2, merged.size)
        val onDevice = merged.first { !it.isCloud }
        val remote = merged.first { it.isCloud }
        assertEquals("LFM3-1.7B-QAD-Q4_0", onDevice.modelId)
        assertEquals("file:///models/LFM3-1.7B-QAD-Q4_0.gguf", onDevice.fileUriString)
        assertEquals("webapi://endpoint-llama/LFM3-1.7B-QAD-Q4_0", remote.modelId)
        assertEquals("llama native", remote.providerName)
        assertEquals("LFM3-1.7B-QAD-Q4_0", WebApiModelIds.providerModelId(remote.modelId))
    }

    @Test
    fun `a web api model with no on-device twin still uses its uri`() {
        val cloud = model("gpt-4o", "webapi://ep/gpt-4o", cloud = true, provider = "OpenAI")
        val placed = CloudCatalog.place(emptyList(), listOf(cloud))
        assertEquals("webapi://ep/gpt-4o", placed.single().modelId)
        assertEquals("gpt-4o", WebApiModelIds.providerModelId(placed.single().modelId))
    }

    @Test
    fun `two endpoints serving one name both stay in the catalog`() {
        val first = model("same", "webapi://ep-a/same", cloud = true, provider = "A")
        val second = model("same", "webapi://ep-b/same", cloud = true, provider = "B")
        val placed = CloudCatalog.place(emptyList(), listOf(first, second))
        assertEquals(listOf("webapi://ep-a/same", "webapi://ep-b/same"), placed.map { it.modelId })
        assertTrue(placed.all { WebApiModelIds.providerModelId(it.modelId) == "same" })
    }

    @Test
    fun `a cloud row whose catalog id is already taken is left out`() {
        val local = model("gpt-4o", "file:///models/gpt-4o.gguf")
        val nameless = model("gpt-4o", "not-a-uri", cloud = true, provider = "OpenAI")
        val duplicate = model(
            "webapi://ep/gpt-4o",
            "webapi://ep/gpt-4o",
            cloud = true,
            provider = "OpenAI",
        )
        val placed = CloudCatalog.place(listOf(local), listOf(nameless, duplicate, duplicate))
        assertEquals(listOf("webapi://ep/gpt-4o"), placed.map { it.modelId })
    }

    @Test
    fun `provider id and endpoint parse a namespaced catalog id`() {
        val uri = "webapi://649a31d2-b624-4499-a718-def0e8612ad0/LiquidAI/LFM3-1.7B-GGUF"
        assertEquals("LiquidAI/LFM3-1.7B-GGUF", WebApiModelIds.providerModelId(uri))
        assertEquals("649a31d2-b624-4499-a718-def0e8612ad0", WebApiModelIds.endpointId(uri))
        assertEquals("plain-id", WebApiModelIds.providerModelId("plain-id"))
        assertFalse(WebApiModelIds.isWebApiUri("file:///models/plain.gguf"))
    }

    private fun model(
        id: String,
        uri: String,
        cloud: Boolean = false,
        provider: String = "",
    ) = LocalModelEntity(
        modelId = id,
        displayName = id,
        modality = Modality.TEXT_LLM,
        tier = "SMALL",
        contextWindow = 8192,
        fileUriString = uri,
        sizeBytes = if (cloud) 0L else 1000L,
        isCloud = cloud,
        providerName = provider,
    )
}
