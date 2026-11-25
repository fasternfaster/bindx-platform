package org.bindx.manager.cloud

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointLivenessCheckerTest {

    @Test
    fun unconfiguredApiKeyFailsImmediatelyWithoutNetwork() = runBlocking {
        val repo = mockk<WebApiRepository>(relaxed = true)
        val vault = mockk<KeyStoreVault>(relaxed = true)

        every { repo.getEndpointApiKey("unsloth-ep") } returns null
        every { vault.getApiKey("unsloth") } returns null
        every { vault.getApiKey("unsloth-ep") } returns null

        val endpoint = WebApiEndpoint(
            id = "unsloth-ep",
            name = "unsloth",
            baseUrl = "http://127.0.0.1:8000/v1",
            protocol = ApiProtocol.OPENAI_CHAT,
            modelsPath = "/v1/models",
            hasApiKey = true,
        )

        val checker = EndpointLivenessChecker(repo, vault)
        val liveness = checker.checkLiveness(endpoint)

        assertFalse("Endpoint requiring API key without key configured must be inaccessible", liveness.isAccessible)
        assertEquals("API key for \"unsloth\" is not configured in Model Manager.", liveness.error)
        assertTrue(liveness.availableModelIds.isEmpty())
    }

    @Test
    fun cachedLivenessHonorsCacheAndInvalidate() = runBlocking {
        val repo = mockk<WebApiRepository>(relaxed = true)
        val vault = mockk<KeyStoreVault>(relaxed = true)

        val endpoint = WebApiEndpoint(
            id = "ep-test",
            name = "TestProvider",
            baseUrl = "http://127.0.0.1:8000/v1",
            protocol = ApiProtocol.OPENAI_CHAT,
            hasApiKey = true,
        )

        every { repo.getEndpointApiKey("ep-test") } returns null

        val checker = EndpointLivenessChecker(repo, vault)
        val liveness1 = checker.getOrCheckLiveness(endpoint)
        assertFalse(liveness1.isAccessible)

        // Seed manual cached status
        val accessibleStatus = EndpointLiveness(
            isAccessible = true,
            availableModelIds = setOf("model-a", "model-b"),
            error = null,
        )
        checker.setCachedLiveness("ep-test", accessibleStatus)

        val liveness2 = checker.getOrCheckLiveness(endpoint)
        assertTrue("Cached status must be returned", liveness2.isAccessible)
        assertTrue(liveness2.availableModelIds.contains("model-a"))

        // Invalidate cache
        checker.invalidate("ep-test")
        val liveness3 = checker.getOrCheckLiveness(endpoint)
        assertFalse("After invalidation, fresh check runs", liveness3.isAccessible)

        // getCachedLiveness reflects current cache
        assertEquals(liveness3, checker.getCachedLiveness("ep-test"))
    }

    @Test
    fun notifyCloudModelsChangedTargetsOnlyRuntime() {
        val repo = mockk<WebApiRepository>(relaxed = true)
        val vault = mockk<KeyStoreVault>(relaxed = true)
        val context = mockk<android.content.Context>(relaxed = true)

        val checker = EndpointLivenessChecker(repo, vault, context = context)
        checker.notifyCloudModelsChanged()

        io.mockk.verify(exactly = 1) { context.sendBroadcast(any()) }
    }
}
