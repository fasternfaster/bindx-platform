package org.bindx.runtime.ui.models

import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.bindx.runtime.engine.AccelerationPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMG-01.2.3: pure App→Hub + Important! dial resolution (JVM; no GPU / no Robolectric).
 * SharedPreferences wrappers are thin and covered by device E2E.
 */
class ModelTuningPrefsResolutionTest {
    @Test
    fun steps_requestWinsWhenNotImportant() {
        val r =
            ModelTuningPrefs.resolveIntDial(
                hubValue = 15,
                asked = 30,
                important = false,
                min = ModelTuningPrefs.DIFFUSION_STEPS_MIN,
                max = ModelTuningPrefs.DIFFUSION_STEPS_MAX,
            )
        assertEquals(30, r.value)
        assertFalse(r.importantOverride)
        assertFalse(r.clamped)
    }

    @Test
    fun steps_hubWinsWhenImportant() {
        val r =
            ModelTuningPrefs.resolveIntDial(
                hubValue = 15,
                asked = 30,
                important = true,
                min = ModelTuningPrefs.DIFFUSION_STEPS_MIN,
                max = ModelTuningPrefs.DIFFUSION_STEPS_MAX,
            )
        assertEquals(15, r.value)
        assertEquals(30, r.asked)
        assertTrue(r.important)
        assertTrue(r.importantOverride)
    }

    @Test
    fun steps_clampedToMax() {
        val r =
            ModelTuningPrefs.resolveIntDial(
                hubValue = 15,
                asked = 999,
                important = false,
                min = ModelTuningPrefs.DIFFUSION_STEPS_MIN,
                max = ModelTuningPrefs.DIFFUSION_STEPS_MAX,
            )
        assertEquals(ModelTuningPrefs.DIFFUSION_STEPS_MAX, r.value)
        assertTrue(r.clamped)
    }

    @Test
    fun cfg_unsetAskedFallsToHub() {
        val r =
            ModelTuningPrefs.resolveFloatDial(
                hubValue = 7.5f,
                asked = null,
                important = false,
                min = ModelTuningPrefs.DIFFUSION_CFG_MIN,
                max = ModelTuningPrefs.DIFFUSION_CFG_MAX,
            )
        assertEquals(7.5f, r.value, 0.001f)
        assertNull(r.asked)
    }

    @Test
    fun maxTokens_importantOverride() {
        val r =
            ModelTuningPrefs.resolveIntDial(
                hubValue = 2048,
                asked = 512,
                important = true,
                min = ModelTuningPrefs.MAX_TOKENS_MIN,
                max = ModelTuningPrefs.MAX_TOKENS_MAX,
            )
        assertEquals(2048, r.value)
        assertTrue(r.importantOverride)
    }

    @Test
    fun negativePrompt_importantOverridesAsked() {
        val r =
            ModelTuningPrefs.resolveStringDial(
                hubValue = "hub-neg",
                asked = "app-neg",
                important = true,
            )
        assertEquals("hub-neg", r.value)
        assertTrue(r.importantOverride)
    }

    @Test
    fun seed_requestWinsWhenNotImportant() {
        val r =
            ModelTuningPrefs.resolveLongDial(
                hubValue = 42L,
                asked = 12345L,
                important = false,
            )
        assertEquals(12345L, r.value)
        assertFalse(r.importantOverride)
    }

    @Test
    fun visionMaxEdge_defaultWhenUnset() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.contains(any()) } returns false
        every { prefs.getBoolean(any(), any()) } returns false

        val edge = ModelTuningPrefs.resolveVisionMaxEdge(prefs, "model-1", defaultEdge = 1024)
        assertEquals(1024, edge)
    }

    @Test
    fun visionMaxEdge_appWinsWhenNotImportant() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.contains(ModelTuningPrefs.visionMaxEdgeKey("model-1")) } returns true
        every { prefs.getInt(ModelTuningPrefs.visionMaxEdgeKey("model-1"), any()) } returns 512
        every { prefs.getBoolean(ModelTuningPrefs.visionMaxEdgeImportantKey("model-1"), false) } returns false

        val edge = ModelTuningPrefs.resolveVisionMaxEdge(prefs, "model-1", appOverride = 2048)
        assertEquals(2048, edge)
    }

    @Test
    fun visionMaxEdge_hubWinsWhenImportant() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.contains(ModelTuningPrefs.visionMaxEdgeKey("model-1")) } returns true
        every { prefs.getInt(ModelTuningPrefs.visionMaxEdgeKey("model-1"), any()) } returns 512
        every { prefs.getBoolean(ModelTuningPrefs.visionMaxEdgeImportantKey("model-1"), false) } returns true

        val edge = ModelTuningPrefs.resolveVisionMaxEdge(prefs, "model-1", appOverride = 2048)
        assertEquals(512, edge)
    }

    @Test
    fun diffusionDefaults_singleStepModelUsesSteps1AndCfg1() {
        assertEquals(1, ModelTuningPrefs.defaultStepsForModel("sdxs_512_dreamshaper"))
        assertEquals(1.0f, ModelTuningPrefs.defaultCfgForModel("sdxs_512_dreamshaper"), 0.001f)
        assertEquals(1, ModelTuningPrefs.defaultStepsForModel("sd_turbo"))
        assertEquals(1.0f, ModelTuningPrefs.defaultCfgForModel("sd_turbo"), 0.001f)
        assertEquals(4, ModelTuningPrefs.defaultStepsForModel("dreamshaper8_lcm"))
        assertEquals(1.0f, ModelTuningPrefs.defaultCfgForModel("dreamshaper8_lcm"), 0.001f)
    }

    @Test
    fun diffusionDefaults_standardModelUsesSteps15AndCfg7_5() {
        assertEquals(15, ModelTuningPrefs.defaultStepsForModel("stable_diffusion_v2_1"))
        assertEquals(7.5f, ModelTuningPrefs.defaultCfgForModel("stable_diffusion_v2_1"), 0.001f)
        assertEquals(15, ModelTuningPrefs.defaultStepsForModel(null))
        assertEquals(7.5f, ModelTuningPrefs.defaultCfgForModel(null), 0.001f)
    }

    @Test
    fun maxThoughtTokens_appWinsWhenNotImportantAndUsesTheContextBudget() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.contains(ModelTuningPrefs.maxThoughtTokensKey("model-1")) } returns false
        every { prefs.getBoolean(ModelTuningPrefs.maxThoughtTokensImportantKey("model-1"), false) } returns false

        val def = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", null, 32_768)
        assertEquals(4_096, def.value)
        assertFalse(def.clamped)

        val valid = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", 128, 32_768)
        assertEquals(128, valid.value)
        assertEquals(128, valid.asked)
        assertFalse(valid.clamped)

        val off = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", 0, 32_768)
        assertEquals(0, off.value)
        assertFalse(off.clamped)

        val unlimited = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", -1, 32_768)
        assertEquals(-1, unlimited.value)
        assertFalse(unlimited.clamped)

        val clamped = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", 100_000, 8_192)
        assertEquals(ThinkingBudget.effective(ThinkingTier.CUSTOM, 8_192, 0, 100_000), clamped.value)
        assertEquals(100_000, clamped.asked)
        assertTrue(clamped.clamped)

        val neg = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", -10, 32_768)
        assertEquals(0, neg.value)
        assertTrue(neg.clamped)
    }

    @Test
    fun maxThoughtTokens_hubWinsWhenImportant() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.contains(ModelTuningPrefs.maxThoughtTokensKey("model-1")) } returns true
        every { prefs.getInt(ModelTuningPrefs.maxThoughtTokensKey("model-1"), any()) } returns 256
        every { prefs.getBoolean(ModelTuningPrefs.maxThoughtTokensImportantKey("model-1"), false) } returns true

        val r = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", 1024, 2048)
        assertEquals(256, r.value)
        assertEquals(1024, r.asked)
        assertTrue(r.important)
        assertTrue(r.importantOverride)
    }

    @Test
    fun maxThoughtTokens_appThoughtTierOverridesHubWhenNotImportant() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.contains(ModelTuningPrefs.thoughtTierKey("model-1")) } returns true
        every { prefs.getString(ModelTuningPrefs.thoughtTierKey("model-1"), null) } returns "off"
        every { prefs.getBoolean(ModelTuningPrefs.maxThoughtTokensImportantKey("model-1"), false) } returns false

        // Request with "high" tier
        val high = ModelTuningPrefs.resolveMaxThoughtTokens(
            prefs = prefs,
            modelId = "model-1",
            requestThoughtTokens = null,
            contextTokens = 32_768,
            requestThoughtTier = "high",
        )
        assertEquals(ThinkingBudget.effective(ThinkingTier.HIGH, 32_768, 0), high.value)
        assertFalse(high.important)
        assertFalse(high.importantOverride)

        // Request with "off" tier when Hub is high
        every { prefs.getString(ModelTuningPrefs.thoughtTierKey("model-1"), null) } returns "high"
        val off = ModelTuningPrefs.resolveMaxThoughtTokens(
            prefs = prefs,
            modelId = "model-1",
            requestThoughtTokens = null,
            contextTokens = 32_768,
            requestThoughtTier = "off",
        )
        assertEquals(0, off.value)
        assertFalse(off.important)

        // Important! blocks app thought tier override
        every { prefs.getBoolean(ModelTuningPrefs.maxThoughtTokensImportantKey("model-1"), false) } returns true
        val blocked = ModelTuningPrefs.resolveMaxThoughtTokens(
            prefs = prefs,
            modelId = "model-1",
            requestThoughtTokens = null,
            contextTokens = 32_768,
            requestThoughtTier = "off",
        )
        assertEquals(ThinkingBudget.effective(ThinkingTier.HIGH, 32_768, 0), blocked.value)
        assertTrue(blocked.important)
        assertTrue(blocked.importantOverride)
    }

    @Test
    fun mtpDraft_unsetFollowsAccelerator() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.contains(any()) } returns false

        assertFalse(ModelTuningPrefs.resolveMtpDraft(prefs, "gemma", AccelerationPreference.PREFER_GPU))
        assertTrue(ModelTuningPrefs.resolveMtpDraft(prefs, "gemma", AccelerationPreference.CPU_ONLY))
        assertTrue(ModelTuningPrefs.resolveMtpDraft(prefs, "gemma", AccelerationPreference.AUTO))
        assertFalse(ModelTuningPrefs.resolveMtpDraft(prefs, null, AccelerationPreference.PREFER_GPU))
    }

    @Test
    fun mtpDraft_savedValueWinsOverAccelerator() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        val key = ModelTuningPrefs.mtpDraftKey("gemma")
        every { prefs.contains(key) } returns true
        every { prefs.getBoolean(key, any()) } returns false
        assertFalse(ModelTuningPrefs.resolveMtpDraft(prefs, "gemma", AccelerationPreference.CPU_ONLY))

        every { prefs.getBoolean(key, any()) } returns true
        assertTrue(ModelTuningPrefs.resolveMtpDraft(prefs, "gemma", AccelerationPreference.PREFER_GPU))
    }

    @Test
    fun dflashDraft_defaultsOffAcrossAllAcceleratorsUnlessExplicitlyEnabled() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.contains(any()) } returns false
        val dflashUri = "file:///models/Nanbeige4.3-3B-dflash2.Q8_0.gguf"
        val mtpUri = "file:///models/mtp-gemma-4-E2B-it-Q4_0.gguf"

        assertFalse(ModelTuningPrefs.mtpDraftDefault(AccelerationPreference.CPU_ONLY, dflashUri))
        assertFalse(ModelTuningPrefs.mtpDraftDefault(AccelerationPreference.AUTO, dflashUri))
        assertFalse(ModelTuningPrefs.mtpDraftDefault(AccelerationPreference.PREFER_GPU, dflashUri))
        assertTrue(ModelTuningPrefs.mtpDraftDefault(AccelerationPreference.PREFER_NPU, dflashUri))
        assertFalse(ModelTuningPrefs.resolveMtpDraft(prefs, "nanbeige", AccelerationPreference.CPU_ONLY, dflashUri))
        assertFalse(ModelTuningPrefs.resolveMtpDraft(prefs, "nanbeige", AccelerationPreference.AUTO, dflashUri))

        assertTrue(ModelTuningPrefs.resolveMtpDraft(prefs, "gemma", AccelerationPreference.CPU_ONLY, mtpUri))
        assertTrue(ModelTuningPrefs.resolveMtpDraft(prefs, "gemma", AccelerationPreference.AUTO, mtpUri))

        val key = ModelTuningPrefs.mtpDraftKey("nanbeige")
        every { prefs.contains(key) } returns true
        every { prefs.getBoolean(key, any()) } returns true
        assertTrue(ModelTuningPrefs.resolveMtpDraft(prefs, "nanbeige", AccelerationPreference.CPU_ONLY, dflashUri))
    }

    @Test
    fun cloudMaxTokensPreserves64kWhileLocalClampsTo32k() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        val cloudId = "webapi://ep/gemini-2.5-flash"
        every { prefs.contains(ModelTuningPrefs.maxTokensKey(cloudId)) } returns true
        every { prefs.getInt(ModelTuningPrefs.maxTokensKey(cloudId), any()) } returns 65536
        every { prefs.getBoolean(ModelTuningPrefs.maxTokensImportantKey(cloudId), false) } returns false

        val cloudResolved = ModelTuningPrefs.resolveMaxTokens(prefs, cloudId, null)
        assertEquals(65536, cloudResolved.value)

        val localId = "local-gemma"
        every { prefs.contains(ModelTuningPrefs.maxTokensKey(localId)) } returns true
        every { prefs.getInt(ModelTuningPrefs.maxTokensKey(localId), any()) } returns 65536
        every { prefs.getBoolean(ModelTuningPrefs.maxTokensImportantKey(localId), false) } returns false

        val localResolved = ModelTuningPrefs.resolveMaxTokens(prefs, localId, null)
        assertEquals(ModelTuningPrefs.MAX_TOKENS_MAX, localResolved.value)
    }

    @Test
    fun thinkingTierRoundTripsXhigh() {
        assertEquals("xhigh", ThinkingTier.XHIGH.stored())
        assertEquals(ThinkingTier.XHIGH, ThinkingTier.fromStored("xhigh"))
    }
}
