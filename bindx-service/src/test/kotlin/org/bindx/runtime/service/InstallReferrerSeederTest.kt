package org.bindx.runtime.service

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.bindx.core.AiRecipe
import org.bindx.core.AiRecipeGroup
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.bindx.runtime.data.db.AuthorizedAppDao
import org.bindx.runtime.data.db.PENDING_APPROVAL_CERT_HASH
import org.bindx.runtime.data.db.RecipeWishlistDao
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallReferrerSeederTest {

    @Test
    fun `seedFromReferrer validates and seeds RecipeWishlistDao`() = runTest {
        val dao = mockk<RecipeWishlistDao>(relaxed = true)
        coEvery { dao.getAll() } returns emptyList()

        val recipe = AiRecipe(
            callingAppName = "Spoke Chat",
            groups = listOf(
                AiRecipeGroup(
                    groupId = "chat",
                    requiredModality = Modality.TEXT_LLM,
                    minTier = ModelTier.SMALL,
                    testedModelIds = listOf("gemma-4-E2B-it"),
                    purpose = "On-device chat",
                ),
            ),
        )

        val ok = InstallReferrerSeeder.seedFromReferrer(
            dao = dao,
            rawReferrer = recipe.toReferrerQuery(),
            availableModels = emptyList(),
        )

        assertTrue(ok)
        coVerify(exactly = 1) { dao.upsertAll(match { it.size == 1 && it[0].requiredModality == Modality.TEXT_LLM }) }
    }

    @Test
    fun `seedFromReferrer rejects unknown modalities and arbitrary URLs`() = runTest {
        val dao = mockk<RecipeWishlistDao>(relaxed = true)

        val rejected = InstallReferrerSeeder.seedFromReferrer(
            dao = dao,
            rawReferrer = "app=Bad&g=EVIL_MOD|NANO|https://evil.example/a.gguf|bad",
            availableModels = emptyList(),
        )

        assertFalse(rejected)
        coVerify(exactly = 0) { dao.upsertAll(any()) }
    }

    @Test
    fun `seedFromReferrer creates pending-approval AuthorizedApp when authorizedAppDao provided`() = runTest {
        val dao = mockk<RecipeWishlistDao>(relaxed = true)
        val appDao = mockk<AuthorizedAppDao>(relaxed = true)
        coEvery { dao.getAll() } returns emptyList()

        val recipe = AiRecipe(
            callingAppName = "Spoke Chat",
            groups = listOf(
                AiRecipeGroup(
                    groupId = "chat",
                    requiredModality = Modality.TEXT_LLM,
                    minTier = ModelTier.SMALL,
                ),
            ),
        )

        val ok = InstallReferrerSeeder.seedFromReferrer(
            dao = dao,
            rawReferrer = recipe.toReferrerQuery(),
            availableModels = emptyList(),
            authorizedAppDao = appDao,
        )

        assertTrue(ok)
        coVerify(exactly = 1) {
            appDao.insertOrUpdate(
                match {
                    it.packageName == "referrer:Spoke Chat" &&
                        it.certHash == PENDING_APPROVAL_CERT_HASH &&
                        it.isBlocked &&
                        it.allowedModalities == Modality.TEXT_LLM
                },
            )
        }
    }
}
