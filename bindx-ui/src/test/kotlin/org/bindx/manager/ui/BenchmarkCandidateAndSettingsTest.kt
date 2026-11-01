package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkRunMode
import org.bindx.manager.ui.components.playground.BenchmarkSettings
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals(2048, settings.contextWindow)
        assertEquals(512, settings.maxTokens)
        assertEquals(0.7f, settings.temperature, 0.001f)
        assertEquals(0.9f, settings.topP, 0.001f)
        assertEquals(40, settings.topK)
        assertEquals("MEDIUM", settings.thoughtTier)
        assertEquals(BenchmarkRunMode.COLD_LOAD, settings.runMode)
        assertTrue(settings.enableThermalCooldown)
        assertEquals(36.0f, settings.cooldownTargetCelsius, 0.001f)
    }

    @Test
    fun testBenchmarkRunModeDescriptions() {
        val modes = BenchmarkRunMode.values()
        assertEquals(3, modes.size)
        assertEquals("Cold Load Only", BenchmarkRunMode.COLD_LOAD.label)
        assertEquals("Warm Primed", BenchmarkRunMode.WARM_PRIMED.label)
        assertEquals("Multi-Turn Follow-up", BenchmarkRunMode.MULTI_TURN.label)
    }
}
