package org.bindx.manager.ui.components.playground

import org.bindx.runtime.common.ui.TtsRuleOptions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkTtsNormTest {
    @Test
    fun autoKeepsTheModelRules() {
        val model = TtsRuleOptions.fromPreset("None")
        val resolved = BenchmarkTtsNorm().resolve(model)
        assertEquals("None", resolved.preset)
        assertFalse(resolved.hasActiveRules())
    }

    @Test
    fun sharedPresetReplacesTheModel() {
        val resolved = BenchmarkTtsNorm.fromShared(TtsRuleOptions.fromPreset("Casual"))
            .resolve(TtsRuleOptions.fromPreset("None"))
        assertEquals("Casual", resolved.preset)
        assertTrue(resolved.currencies)
        assertTrue(resolved.hasActiveRules())
    }

    @Test
    fun customDialsApplyToEveryModel() {
        val custom = BenchmarkTtsNorm.fromShared(
            TtsRuleOptions.fromPreset("None").copy(preset = "Custom", numbersDates = true),
        )
        val resolved = custom.resolve(TtsRuleOptions.fromPreset("Developer"))
        assertEquals("Custom", resolved.preset)
        assertTrue(resolved.numbersDates)
        assertFalse(resolved.codeBlocks)
    }

    @Test
    fun unknownModeFallsBackToAuto() {
        assertEquals(BenchmarkTtsNorm.AUTO, BenchmarkTtsNorm.fromJson(JSONObject().put("mode", "NOPE")).mode)
    }

    @Test
    fun legacySaveLoadsAuto() {
        val json = SavedBenchmarkConfig(name = "Quick Benchmark", task = BenchmarkTask.TTS.name).toJson()
        json.remove("ttsNorm")
        assertEquals(BenchmarkTtsNorm.AUTO, SavedBenchmarkConfig.fromJson(json).settings.ttsNorm.mode)
    }

    @Test
    fun sharedPresetRoundTrips() {
        val saved = SavedBenchmarkConfig(
            name = "Voices",
            task = BenchmarkTask.TTS.name,
            settings = BenchmarkSettings(ttsNorm = BenchmarkTtsNorm.fromShared(TtsRuleOptions.fromPreset("Developer"))),
        )
        assertEquals("DEVELOPER", BenchmarkSettingsHeader.items(SavedBenchmarkConfig.fromJson(saved.toJson()).settings, BenchmarkTask.TTS)[2].text.substringAfter("NORM: "))
        assertEquals("Developer", SavedBenchmarkConfig.fromJson(saved.toJson()).settings.ttsNorm.mode)
        assertTrue(SavedBenchmarkConfig.fromJson(saved.toJson()).settings.ttsNorm.resolve(TtsRuleOptions.fromPreset("None")).codeBlocks)
    }
}
