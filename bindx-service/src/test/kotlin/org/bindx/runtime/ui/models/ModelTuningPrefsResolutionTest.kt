package org.bindx.runtime.ui.models

import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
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
    fun maxThoughtTokens_appWinsWhenNotImportantAndClampsToMaxResponse() {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.contains(ModelTuningPrefs.maxThoughtTokensKey("model-1")) } returns false
        every { prefs.getBoolean(ModelTuningPrefs.maxThoughtTokensImportantKey("model-1"), false) } returns false

        // Unset app request falls back to hub default (-1)
        val def = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", null, 2048)
        assertEquals(-1, def.value)
        assertFalse(def.clamped)

        // App asks 128 (within 2048)
        val valid = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", 128, 2048)
        assertEquals(128, valid.value)
        assertEquals(128, valid.asked)
        assertFalse(valid.clamped)

        // App asks 0 (off)
        val off = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", 0, 2048)
        assertEquals(0, off.value)
        assertFalse(off.clamped)

        // App asks -1 (unlimited)
        val unlimited = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", -1, 2048)
        assertEquals(-1, unlimited.value)
        assertFalse(unlimited.clamped)

        // App asks 4096 (exceeds maxResponseTokens 2048) -> clamped to 2048
        val clamped = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", 4096, 2048)
        assertEquals(2048, clamped.value)
        assertEquals(4096, clamped.asked)
        assertTrue(clamped.clamped)

        // App asks negative number other than -1 (e.g. -10) -> clamped to 0
        val neg = ModelTuningPrefs.resolveMaxThoughtTokens(prefs, "model-1", -10, 2048)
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
}

