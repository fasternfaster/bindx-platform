package org.bindx.runtime.service

import org.bindx.core.Modality
import org.bindx.core.ModelConstraint
import org.bindx.core.ModelMatch
import org.bindx.core.ModelTier
import org.bindx.runtime.data.db.LocalModelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ModelAssignmentResolverTest {

    private fun model(
        id: String,
        family: String = "gemma4",
        tier: String = ModelTier.MEDIUM,
        contextWindow: Int = 8192,
        sizeBytes: Long = 2_000_000_000L,
        modality: String = Modality.TEXT_LLM,
    ) = LocalModelEntity(
        modelId = id,
        displayName = id,
        modality = modality,
        tier = tier,
        contextWindow = contextWindow,
        fileUriString = "file:///models/$id.gguf",
        sizeBytes = sizeBytes,
        family = family,
    )

    @Test
    fun `EXACT match follows priority order of testedModelIds`() {
        val models = listOf(
            model("qwen2.5-0.5b", family = "qwen2", tier = ModelTier.NANO),
            model("gemma-4-E2B-it", family = "gemma4", tier = ModelTier.MEDIUM),
        )
        val constraint = ModelConstraint(
            modality = Modality.TEXT_LLM,
            testedModelIds = listOf("missing-model", "gemma-4-E2B-it", "qwen2.5-0.5b"),
        )

        val result = ModelAssignmentResolver.resolve(models, constraint)
        assertNull(result.error)
        assertEquals(ModelMatch.EXACT, result.assigned?.match)
        assertEquals("gemma-4-E2B-it", result.assigned?.modelId)
        assertEquals("gemma4", result.assigned?.family)
    }

    @Test
    fun `FILTER match checks family, minTier, minContext, and maxSizeBytes`() {
        val models = listOf(
            model("too-small", family = "gemma4", tier = ModelTier.NANO, contextWindow = 4096),
            model("too-big", family = "gemma4", tier = ModelTier.LARGE, contextWindow = 16384, sizeBytes = 6_000_000_000L),
            model("right-fit", family = "gemma4", tier = ModelTier.MEDIUM, contextWindow = 8192, sizeBytes = 2_500_000_000L),
        )
        val constraint = ModelConstraint(
            modality = Modality.TEXT_LLM,
            family = "gemma4",
            minTier = ModelTier.MEDIUM,
            minContext = 8192,
            maxSizeBytes = 3_000_000_000L,
        )

        val result = ModelAssignmentResolver.resolve(models, constraint)
        assertNull(result.error)
        assertEquals(ModelMatch.FILTER, result.assigned?.match)
        assertEquals("right-fit", result.assigned?.modelId)
    }

    @Test
    fun `FALLBACK returns first favorite-ordered model by default when constraints are unmet`() {
        val models = listOf(
            model("fav-nano", family = "qwen2", tier = ModelTier.NANO, contextWindow = 2048),
            model("other-small", family = "lfm3", tier = ModelTier.SMALL, contextWindow = 4096),
        )
        val constraint = ModelConstraint(
            modality = Modality.TEXT_LLM,
            minTier = ModelTier.LARGE,
            minContext = 32768,
        )

        val result = ModelAssignmentResolver.resolve(models, constraint)
        assertNull(result.error)
        assertEquals(ModelMatch.FALLBACK, result.assigned?.match)
        assertEquals("fav-nano", result.assigned?.modelId)
    }

    @Test
    fun `allowFallback false refuses when no model satisfies constraints`() {
        val models = listOf(
            model("fav-nano", family = "qwen2", tier = ModelTier.NANO, contextWindow = 2048),
        )
        val constraint = ModelConstraint(
            modality = Modality.TEXT_LLM,
            minTier = ModelTier.LARGE,
            allowFallback = false,
        )

        val result = ModelAssignmentResolver.resolve(models, constraint)
        assertNull(result.entity)
        assertNull(result.assigned)
        assertNotNull(result.error)
    }
}
