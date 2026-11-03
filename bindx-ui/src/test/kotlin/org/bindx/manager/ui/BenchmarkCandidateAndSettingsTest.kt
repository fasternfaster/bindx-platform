package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkRunMode
import org.bindx.manager.ui.components.playground.BenchmarkSampling
import org.bindx.manager.ui.components.playground.BenchmarkSettings
import org.bindx.manager.ui.components.playground.SavedBenchmarkConfig
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkCandidateAndSettingsTest {

    @Test
    fun testCandidateUniqueKey() {
        val model = PlaygroundModel(
            id = "phonon-tts",
            displayName = "Phonon TTS",
            modality = Modality.TTS,
            voices = listOf("speaker-1", "speaker-2"),
        )

        val candidatePlain = BenchmarkCandidate(model, null)
        assertEquals("phonon-tts", candidatePlain.uniqueKey)
        assertEquals("Phonon TTS", candidatePlain.displayLabel)

        val candidateVoice = BenchmarkCandidate(model, "speaker-1")
        assertEquals("phonon-tts::speaker-1", candidateVoice.uniqueKey)
        assertEquals("Phonon TTS (speaker-1)", candidateVoice.displayLabel)
    }

    @Test
    fun testBenchmarkSettingsDefaults() {
        val settings = BenchmarkSettings()
        assertEquals(2048, settings.maxTokens)
        assertEquals(0.0f, settings.temperature, 0.001f)
        assertEquals("MEDIUM", settings.thoughtTier)
        assertEquals(BenchmarkSampling.TOP_K, settings.topK)
        assertEquals(BenchmarkSampling.TOP_P, settings.topP, 0.001f)
        assertEquals(512, settings.sttMaxTokens)
        assertEquals("NONE", settings.sttThoughtTier)
        assertEquals(2048, settings.ttsMaxTokens)
        assertEquals(BenchmarkRunMode.COLD_LOAD, settings.runMode)
        assertTrue(settings.enableThermalCooldown)
        assertEquals(36.0f, settings.cooldownTargetCelsius, 0.001f)
    }

    @Test
    fun testBenchmarkRunModeDescriptions() {
        val modes = BenchmarkRunMode.values()
        assertEquals(2, modes.size)
        assertEquals("Cold Load Only", BenchmarkRunMode.COLD_LOAD.label)
        assertEquals("Warm Primed", BenchmarkRunMode.WARM_PRIMED.label)
    }

    @Test
    fun unknownRunModeFailsTheLoadAndIsKept() {
        val good = SavedBenchmarkConfig(name = "Good", settings = BenchmarkSettings(), prompts = listOf("p"), expectedAnswers = listOf(""), candidateKeys = emptyList()).toJson()
        val bad = org.json.JSONObject(good.toString()).put("name", "Old").put("runMode", "MULTI_TURN")
        val stored = org.bindx.manager.ui.components.playground.BenchmarkStorageManager.parse(org.json.JSONArray().put(good).put(bad).toString())
        assertEquals(listOf("Good"), stored.configs.map { it.name }.distinct())
        assertEquals(listOf("'Old': unknown run mode 'MULTI_TURN'"), stored.errors)
        assertEquals("Old", stored.unreadable.single().getString("name"))
    }

    @Test
    fun testSavedBenchmarkConfigSerialization() {
        val original = SavedBenchmarkConfig(
            name = "Test Reasoning Suite",
            settings = BenchmarkSettings(
                maxTokens = 1024,
                temperature = 0.5f,
                thoughtTier = "HIGH",
            ),
            prompts = listOf("Explain quantum computing", "Summarize in 10 words"),
            expectedAnswers = listOf("qubits", "ten words"),
            candidateKeys = listOf("model-1", "model-2"),
        )

        val json = original.toJson()
        assertNotNull(json)
        assertEquals("Test Reasoning Suite", json.getString("name"))

        val legacy = org.json.JSONObject(json.toString())
        legacy.remove("topK")
        legacy.remove("topP")
        legacy.put("applyChatTemplate", false)
        val fromLegacy = SavedBenchmarkConfig.fromJson(legacy)
        assertEquals(BenchmarkSampling.TOP_K, fromLegacy.settings.topK)
        assertEquals(BenchmarkSampling.TOP_P, fromLegacy.settings.topP, 0.001f)
        assertFalse(json.has("applyChatTemplate"))

        val restored = SavedBenchmarkConfig.fromJson(json)
        assertEquals(original.name, restored.name)
        assertEquals(original.settings.maxTokens, restored.settings.maxTokens)
        assertEquals(original.settings.temperature, restored.settings.temperature, 0.001f)
        assertEquals(original.settings.thoughtTier, restored.settings.thoughtTier)
        assertEquals(original.prompts, restored.prompts)
        assertEquals(original.expectedAnswers, restored.expectedAnswers)
        assertEquals(original.candidateKeys, restored.candidateKeys)
    }
}
