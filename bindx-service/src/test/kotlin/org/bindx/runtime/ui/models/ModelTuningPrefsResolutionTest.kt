package org.bindx.runtime.ui.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ENG-05.2.3: pure App→Hub + Important! dial resolution (JVM; no GPU / no Robolectric).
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
}
