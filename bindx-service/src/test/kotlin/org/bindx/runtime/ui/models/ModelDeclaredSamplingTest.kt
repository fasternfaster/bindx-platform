package org.bindx.runtime.ui.models

import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sprint 23: a model's own sampling (GGUF general.sampling.*) replaces the hub default, never a hub setting or the app's ask. */
class ModelDeclaredSamplingTest {
    private fun prefs(set: Map<String, Any> = emptyMap()): SharedPreferences =
        mockk(relaxed = true) {
            every { contains(any()) } answers { firstArg<String>() in set }
            every { getBoolean(any(), any()) } answers { (set[firstArg<String>()] as? Boolean) ?: secondArg() }
            every { getFloat(any(), any()) } answers { (set[firstArg<String>()] as? Float) ?: secondArg() }
            every { getInt(any(), any()) } answers { (set[firstArg<String>()] as? Int) ?: secondArg() }
        }

    @Test
    fun modelDefaultReplacesHubDefault() {
        // LFM3-Omni declares greedy decoding: temp 0, top_k 1.
        assertEquals(0f, ModelTuningPrefs.resolveTemperature(prefs(), "omni", null, 0f).value)
        assertEquals(1, ModelTuningPrefs.resolveTopK(prefs(), "omni", 1))
    }

    @Test
    fun noModelDefaultKeepsHubDefault() {
        assertEquals(ModelTuningPrefs.DEFAULT_TEMPERATURE, ModelTuningPrefs.resolveTemperature(prefs(), "m", null, null).value)
        assertEquals(ModelTuningPrefs.DEFAULT_TOP_K, ModelTuningPrefs.resolveTopK(prefs(), "m", null))
    }

    @Test
    fun appAskWinsOverModelDefault() {
        assertEquals(0.7f, ModelTuningPrefs.resolveTemperature(prefs(), "omni", 0.7f, 0f).value)
    }

    @Test
    fun hubSettingWinsOverModelDefault() {
        val p = prefs(mapOf(ModelTuningPrefs.topKKey("vl") to 20))
        assertEquals(20, ModelTuningPrefs.resolveTopK(p, "vl", 50))
    }

    @Test
    fun appAskWinsOverModelDefaultUnlessImportant() {
        assertEquals(40, ModelTuningPrefs.resolveTopK(prefs(), "omni", 1, 40))
        assertEquals(0.95f, ModelTuningPrefs.resolveTopP(prefs(), "omni", 0.95f), 0.001f)
        val locked = prefs(
            mapOf(
                ModelTuningPrefs.topKKey("omni") to 1,
                ModelTuningPrefs.topKImportantKey("omni") to true,
                ModelTuningPrefs.topPImportantKey("omni") to true,
            ),
        )
        assertEquals(1, ModelTuningPrefs.resolveTopK(locked, "omni", 8, 40))
        assertEquals(0.95f, ModelTuningPrefs.resolveTopP(locked, "omni", 0.5f), 0.001f)
    }
}
