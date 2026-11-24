package org.bindx.manager.ui.components

import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.bindx.manager.ui.model.CatalogModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeFulfillmentMatcherTest {

    private fun catalogModel(
        id: String,
        modality: String = Modality.TEXT_LLM,
        tier: String = ModelTier.MEDIUM,
        targetSoc: String? = null,
    ) = CatalogModel(
        id = id,
        name = id,
        modalityCode = modality,
        tier = tier,
        sizeText = "1.2 GB",
        description = id,
        targetSoc = targetSoc,
    )

    @Test
    fun `matchGroups prioritizes testedModelIds, tags installed vs discoverable, and filters SoC`() {
        val catalog = listOf(
            catalogModel("gemma-4-E2B-it", modality = Modality.TEXT_LLM, tier = ModelTier.MEDIUM),
            catalogModel("qwen3.5-2b", modality = Modality.TEXT_LLM, tier = ModelTier.SMALL),
            catalogModel("sdxs-sm8750", modality = Modality.TEXT_TO_IMAGE, tier = ModelTier.MEDIUM, targetSoc = "SM8750"),
            catalogModel("sdxs-sm8650", modality = Modality.TEXT_TO_IMAGE, tier = ModelTier.MEDIUM, targetSoc = "SM8650"),
        )
        val groups = listOf(
            WishlistGroupRequest(
                packageName = "org.bindx.chat",
                callingAppName = "Spoke Chat",
                groupId = "chat",
                requiredModality = Modality.TEXT_LLM,
                minTier = ModelTier.SMALL,
                testedModelIds = listOf("qwen3.5-2b", "gemma-4-E2B-it"),
                purpose = "Chat",
            ),
            WishlistGroupRequest(
                packageName = "org.bindx.chat",
                callingAppName = "Spoke Chat",
                groupId = "img",
                requiredModality = Modality.TEXT_TO_IMAGE,
                purpose = "Images",
            ),
        )

        val matched = RecipeFulfillmentMatcher.matchGroups(
            groups = groups,
            catalog = catalog,
            installedModelIds = setOf("gemma-4-E2B-it"),
            deviceSoc = "SM8750",
        )

        assertEquals(2, matched.size)
        val chatCandidates = matched[0].candidates
        assertEquals(listOf("qwen3.5-2b", "gemma-4-E2B-it"), chatCandidates.map { it.model.id })
        assertTrue(chatCandidates[0].isTestedPriority)
        assertFalse(chatCandidates[0].isInstalled)
        assertTrue(chatCandidates[1].isInstalled)

        val imgCandidates = matched[1].candidates
        assertEquals(listOf("sdxs-sm8750"), imgCandidates.map { it.model.id })
    }

    @Test
    fun `parseWishlistPayload consolidates duplicate modality and tier groups`() {
        val json = """
            {
              "callingAppName": "Spoke Chat",
              "groups": [
                {"groupId":"chat","requiredModality":"TEXT_LLM","minTier":"SMALL","testedModelIds":["gemma-4-E2B-it"],"purpose":"Chat"},
                {"groupId":"g0","requiredModality":"TEXT_LLM","minTier":"SMALL","testedModelIds":["LFM3-1.7B"],"purpose":""},
                {"groupId":"voice_tts","requiredModality":"TTS","minTier":"NANO","testedModelIds":["phonon-31m-en"],"purpose":"Speech"}
              ]
            }
        """.trimIndent()

        val parsed = RecipeFulfillmentMatcher.parseWishlistPayload(json)
        assertEquals(2, parsed.size)
        assertEquals(listOf("gemma-4-E2B-it", "LFM3-1.7B"), parsed[0].testedModelIds)
        assertEquals("Chat", parsed[0].purpose)
        assertEquals("TTS", parsed[1].requiredModality)
    }
}
