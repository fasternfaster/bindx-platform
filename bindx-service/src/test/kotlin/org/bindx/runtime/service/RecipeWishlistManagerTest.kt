package org.bindx.runtime.service

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.bindx.core.AiRecipe
import org.bindx.core.AiRecipeGroup
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.data.db.RecipeWishlistDao
import org.bindx.runtime.data.db.RecipeWishlistEntity
import org.bindx.runtime.data.db.WishlistStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeWishlistManagerTest {

    private fun model(
        id: String,
        modality: String = Modality.TEXT_LLM,
        modalitiesCsv: String = "",
        tier: String = ModelTier.MEDIUM,
        family: String = "gemma4",
    ) = LocalModelEntity(
        modelId = id,
        displayName = id,
        modality = modality,
        modalitiesCsv = modalitiesCsv,
        tier = tier,
        contextWindow = 8192,
        fileUriString = "file:///models/$id.gguf",
        sizeBytes = 1_500_000_000L,
        family = family,
    )

    @Test
    fun `evaluateRegistration records UNMET groups and first-start MET discovery groups`() {
        val recipe = AiRecipe(
            callingAppName = "Offline Notes",
            groups = listOf(
                AiRecipeGroup(
                    groupId = "summary",
                    requiredModality = Modality.TEXT_LLM,
                    minTier = ModelTier.MEDIUM,
                    testedModelIds = listOf("gemma-4-E2B-it"),
                    purpose = "Summarize notes",
                ),
                AiRecipeGroup(
                    groupId = "stt",
                    requiredModality = Modality.STT,
                    purpose = "Transcribe voice",
                ),
            ),
        )
        val installed = listOf(model("gemma-4-E2B-it"))

        val output = RecipeWishlistManager.evaluateRegistration(
            packageName = "org.bindx.notes",
            recipe = recipe,
            existingRows = emptyList(),
            availableModels = installed,
        )

        assertTrue(output.resolution.groups[0].satisfied)
        assertFalse(output.resolution.groups[1].satisfied)
        assertEquals(2, output.upserts.size)
        assertEquals(WishlistStatus.MET, output.upserts[0].status)
        assertEquals(WishlistStatus.UNMET, output.upserts[1].status)
    }

    @Test
    fun `evaluateRegistration preserves DISMISSED status`() {
        val recipe = AiRecipe(
            callingAppName = "Offline Notes",
            groups = listOf(AiRecipeGroup(groupId = "stt", requiredModality = Modality.STT)),
        )
        val existing = listOf(
            RecipeWishlistEntity(
                packageName = "org.bindx.notes",
                callingAppName = "Offline Notes",
                groupId = "stt",
                requiredModality = Modality.STT,
                status = WishlistStatus.DISMISSED,
            ),
        )

        val output = RecipeWishlistManager.evaluateRegistration(
            packageName = "org.bindx.notes",
            recipe = recipe,
            existingRows = existing,
            availableModels = emptyList(),
        )

        assertEquals(WishlistStatus.DISMISSED, output.upserts.single().status)
    }

    @Test
    fun `reconcileWithIndexedModels deletes UNMET and WISHLISTED rows when matching model arrives`() = runTest {
        val dao = mockk<RecipeWishlistDao>(relaxed = true)
        coEvery { dao.getAll() } returns listOf(
            RecipeWishlistEntity(
                packageName = "org.bindx.notes",
                callingAppName = "Offline Notes",
                groupId = "stt",
                requiredModality = Modality.STT,
                status = WishlistStatus.UNMET,
            ),
            RecipeWishlistEntity(
                packageName = "org.bindx.notes",
                callingAppName = "Offline Notes",
                groupId = "image",
                requiredModality = Modality.TEXT_TO_IMAGE,
                status = WishlistStatus.WISHLISTED,
            ),
        )

        RecipeWishlistManager.reconcileWithIndexedModels(
            dao = dao,
            indexedModels = listOf(model("sherpa-en", modality = Modality.STT, tier = ModelTier.NANO)),
        )

        coVerify(exactly = 1) { dao.delete("org.bindx.notes", "stt") }
        coVerify(exactly = 0) { dao.delete("org.bindx.notes", "image") }
    }

    @Test
    fun `registerRecipe deletes stale synthetic referrer rows for matching modalities`() = runTest {
        val dao = mockk<RecipeWishlistDao>(relaxed = true)
        coEvery { dao.getAll() } returns listOf(
            RecipeWishlistEntity(
                packageName = "org.bindx.chat",
                callingAppName = "Spoke Chat",
                groupId = "g0",
                requiredModality = Modality.TEXT_LLM,
                status = WishlistStatus.UNMET,
            ),
            RecipeWishlistEntity(
                packageName = "org.bindx.chat",
                callingAppName = "Spoke Chat",
                groupId = "g2",
                requiredModality = Modality.TTS,
                status = WishlistStatus.DISMISSED,
            ),
        )

        val recipe = AiRecipe(
            callingAppName = "Spoke Chat",
            groups = listOf(
                AiRecipeGroup(groupId = "chat", requiredModality = Modality.TEXT_LLM, testedModelIds = listOf("gemma-4-E2B-it")),
                AiRecipeGroup(groupId = "voice_tts", requiredModality = Modality.TTS, testedModelIds = listOf("phonon-31m-en")),
            ),
        )

        RecipeWishlistManager.registerRecipe(dao = dao, packageName = "org.bindx.chat", recipe = recipe, availableModels = emptyList())

        coVerify(exactly = 1) { dao.delete("org.bindx.chat", "g0") }
        coVerify(exactly = 1) { dao.delete("org.bindx.chat", "g2") }
        coVerify(exactly = 1) {
            dao.upsertAll(
                match { rows ->
                    rows.size == 2 &&
                        rows.any { it.groupId == "chat" && it.status == WishlistStatus.UNMET } &&
                        rows.any { it.groupId == "voice_tts" && it.status == WishlistStatus.DISMISSED }
                },
            )
        }
    }

    @Test
    fun `registerRecipe ignores synthetic referrer rows when named modality rows already exist`() = runTest {
        val dao = mockk<RecipeWishlistDao>(relaxed = true)
        coEvery { dao.getAll() } returns listOf(
            RecipeWishlistEntity(
                packageName = "org.bindx.chat",
                callingAppName = "Spoke Chat",
                groupId = "chat",
                requiredModality = Modality.TEXT_LLM,
                status = WishlistStatus.UNMET,
            ),
            RecipeWishlistEntity(
                packageName = "org.bindx.chat",
                callingAppName = "Spoke Chat",
                groupId = "voice_tts",
                requiredModality = Modality.TTS,
                status = WishlistStatus.UNMET,
            ),
        )

        val secondReferrer = AiRecipe(
            callingAppName = "Spoke Chat",
            groups = listOf(
                AiRecipeGroup(groupId = "g0", requiredModality = Modality.TEXT_LLM),
                AiRecipeGroup(groupId = "g1", requiredModality = Modality.TTS),
            ),
        )

        RecipeWishlistManager.registerRecipe(
            dao = dao,
            packageName = "org.bindx.chat",
            recipe = secondReferrer,
            availableModels = emptyList(),
        )

        coVerify(exactly = 0) { dao.upsertAll(any()) }
    }

    @Test
    fun `buildManagerFulfillPayload consolidates duplicate modality and tier entries`() {
        val payload = RecipeWishlistManager.buildManagerFulfillPayload(
            listOf(
                RecipeWishlistEntity(
                    packageName = "org.bindx.chat",
                    callingAppName = "Spoke Chat",
                    groupId = "chat",
                    requiredModality = Modality.TEXT_LLM,
                    minTier = ModelTier.SMALL,
                    testedModelIdsCsv = "gemma-4-E2B-it",
                    purpose = "Offline chat",
                ),
                RecipeWishlistEntity(
                    packageName = "wishlist:user",
                    callingAppName = "Saved Wishlist",
                    groupId = "user:TEXT_LLM:lfm3-1.7b",
                    requiredModality = Modality.TEXT_LLM,
                    minTier = ModelTier.SMALL,
                    testedModelIdsCsv = "LFM3-1.7B",
                ),
            ),
        )

        val root = org.json.JSONObject(payload)
        val groups = root.getJSONArray("groups")
        org.junit.Assert.assertEquals(1, groups.length())
        val tested = groups.getJSONObject(0).getJSONArray("testedModelIds")
        org.junit.Assert.assertEquals(2, tested.length())
    }

    @Test
    fun `reconcileWithIndexedModels deletes UNMET SMALL VISION row when MEDIUM multimodal model is indexed`() = runTest {
        val dao = mockk<RecipeWishlistDao>(relaxed = true)
        coEvery { dao.getAll() } returns listOf(
            RecipeWishlistEntity(
                packageName = "org.bindx.manager",
                callingAppName = "BindX Manager",
                groupId = "consent_vision",
                requiredModality = Modality.VISION,
                minTier = ModelTier.SMALL,
                status = WishlistStatus.UNMET,
            ),
        )

        RecipeWishlistManager.reconcileWithIndexedModels(
            dao = dao,
            indexedModels = listOf(
                model(
                    id = "gemma-4-E2B-it",
                    modality = Modality.TEXT_LLM,
                    modalitiesCsv = "TEXT_LLM,VISION",
                    tier = ModelTier.MEDIUM,
                ),
            ),
        )

        coVerify(exactly = 1) { dao.delete("org.bindx.manager", "consent_vision") }
    }

    @Test
    fun `dismissAll marks app recipe rows DISMISSED and deletes user wishlist rows`() = runTest {
        val dao = mockk<RecipeWishlistDao>(relaxed = true)
        val items = listOf(
            RecipeWishlistEntity(
                packageName = "org.bindx.chat",
                callingAppName = "Spoke Chat",
                groupId = "voice_tts",
                requiredModality = Modality.TTS,
                status = WishlistStatus.UNMET,
            ),
            RecipeWishlistEntity(
                packageName = "org.bindx.chat",
                callingAppName = "Spoke Chat",
                groupId = "chat",
                requiredModality = Modality.TEXT_LLM,
                status = WishlistStatus.MET,
            ),
            RecipeWishlistEntity(
                packageName = RecipeWishlistManager.USER_WISHLIST_PACKAGE,
                callingAppName = RecipeWishlistManager.USER_WISHLIST_NAME,
                groupId = "user:TTS:piper-en-us-sam",
                requiredModality = Modality.TTS,
                status = WishlistStatus.WISHLISTED,
            ),
        )

        RecipeWishlistManager.dismissAll(dao = dao, items = items, nowMs = 12345L)

        coVerify(exactly = 1) { dao.updateStatus("org.bindx.chat", "voice_tts", WishlistStatus.DISMISSED, 12345L) }
        coVerify(exactly = 1) { dao.updateStatus("org.bindx.chat", "chat", WishlistStatus.DISMISSED, 12345L) }
        coVerify(exactly = 1) { dao.delete(RecipeWishlistManager.USER_WISHLIST_PACKAGE, "user:TTS:piper-en-us-sam") }
    }
}
