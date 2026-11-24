package org.bindx.manager.cloud

import org.bindx.core.ModelTier
import org.junit.Assert.assertEquals
import org.junit.Test

class ApiModelTierResolverTest {

    @Test
    fun `infers NANO for sub-1B models`() {
        assertEquals(ModelTier.NANO, ApiModelTierResolver.inferTierFromModelId("qwen2.5-0.5b-instruct"))
        assertEquals(ModelTier.NANO, ApiModelTierResolver.inferTierFromModelId("phonon-31m-en"))
    }

    @Test
    fun `infers SMALL for 1B to 2_5B models`() {
        assertEquals(ModelTier.SMALL, ApiModelTierResolver.inferTierFromModelId("LiquidAI/LFM3-1.7B"))
        assertEquals(ModelTier.SMALL, ApiModelTierResolver.inferTierFromModelId("gemma-4-E2B-it"))
    }

    @Test
    fun `infers MEDIUM for 2_5B to 6B models`() {
        assertEquals(ModelTier.MEDIUM, ApiModelTierResolver.inferTierFromModelId("gemma-4-E4B-it"))
        assertEquals(ModelTier.MEDIUM, ApiModelTierResolver.inferTierFromModelId("phi-3.5-mini-3.8b"))
    }

    @Test
    fun `infers LARGE for 7B and above`() {
        assertEquals(ModelTier.LARGE, ApiModelTierResolver.inferTierFromModelId("meta-llama/Llama-3.1-8B-Instruct"))
        assertEquals(ModelTier.LARGE, ApiModelTierResolver.inferTierFromModelId("qwen2.5-72b-instruct"))
    }

    @Test
    fun `hfParamCount overrides model id heuristics`() {
        assertEquals(
            ModelTier.MEDIUM,
            ApiModelTierResolver.inferTierFromModelId("custom-local-endpoint", hfParamCount = 4_000_000_000L),
        )
    }

    @Test
    fun `unknown model returns blank instead of hardcoding LARGE`() {
        assertEquals("", ApiModelTierResolver.inferTierFromModelId("my-custom-endpoint"))
    }
}
