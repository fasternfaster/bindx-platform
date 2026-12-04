package org.bindx.runtime.cloud

import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudCatalogReconcileTest {

    private fun cloudModel(
        id: String,
        displayName: String = id,
        isAvailable: Boolean = true,
        classificationError: String? = null,
    ) = LocalModelEntity(
        modelId = "webapi://ep1/$id",
        displayName = displayName,
        modality = Modality.TEXT_LLM,
        tier = "LARGE",
        contextWindow = 128000,
        fileUriString = "webapi://ep1/$id",
        sizeBytes = 0L,
        isAvailable = isAvailable,
        isCloud = true,
        providerName = "Provider",
        classificationError = classificationError,
    )

    @Test
    fun `reconcile clears stale cloud rows when authoritative list is empty`() {
        val existing = listOf(cloudModel("gpt-4o"), cloudModel("claude-3-7"))
        val reconciled = CloudCatalog.reconcile(existing, CloudFetchResult.Success(emptyList()))
        assertTrue(reconciled.isEmpty())
    }

    @Test
    fun `reconcile clears stale cloud rows when gateway is uninstalled`() {
        val existing = listOf(cloudModel("gpt-4o"))
        val reconciled = CloudCatalog.reconcile(existing, CloudFetchResult.GatewayUninstalled)
        assertTrue(reconciled.isEmpty())
    }

    @Test
    fun `reconcile marks existing cloud rows unavailable when gateway is temporarily unreachable`() {
        val existing = listOf(cloudModel("gpt-4o", isAvailable = true, classificationError = null))
        val reconciled = CloudCatalog.reconcile(
            existing,
            CloudFetchResult.Unavailable("BindX Manager gateway unavailable"),
        )
        assertEquals(1, reconciled.size)
        assertFalse(reconciled[0].isAvailable)
        assertEquals("BindX Manager gateway unavailable", reconciled[0].classificationError)
    }

    @Test
    fun `reconcile removes deleted models and keeps remaining ones`() {
        val existing = listOf(cloudModel("gpt-4o"), cloudModel("gpt-4o-mini"))
        val subset = listOf(cloudModel("gpt-4o-mini"))
        val reconciled = CloudCatalog.reconcile(existing, CloudFetchResult.Success(subset))
        assertEquals(1, reconciled.size)
        assertEquals("webapi://ep1/gpt-4o-mini", reconciled[0].modelId)
    }

    @Test
    fun `shouldClearWebApiResidency clears when active model is removed or unavailable`() {
        val available = cloudModel("gpt-4o", isAvailable = true, classificationError = null)
        val unavailable = cloudModel("gpt-4o", isAvailable = false, classificationError = "Gateway down")

        assertFalse(CloudCatalog.shouldClearWebApiResidency("webapi://ep1/gpt-4o", listOf(available)))
        assertTrue(CloudCatalog.shouldClearWebApiResidency("webapi://ep1/gpt-4o", emptyList()))
        assertTrue(CloudCatalog.shouldClearWebApiResidency("webapi://ep1/gpt-4o", listOf(unavailable)))
        assertFalse(CloudCatalog.shouldClearWebApiResidency(null, emptyList()))
    }
}
