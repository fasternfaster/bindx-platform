package org.bindx.manager.ui.components.playground

import org.junit.Assert.assertEquals
import org.junit.Test

class BenchmarkSettingsHeaderTest {
    private fun labels(s: BenchmarkSettings, t: BenchmarkTask) = BenchmarkSettingsHeader.items(s, t).map { it.text.substringBefore(':') }

    @Test
    fun speechShowsTheKnobsEachTaskSends() {
        val s = BenchmarkSettings()
        assertEquals(listOf("MODE", "COOLDOWN", "MAX", "TEMP", "THOUGHT", "TOPK", "TOPP"), labels(s, BenchmarkTask.TEXT))
        assertEquals(listOf("MODE", "COOLDOWN", "NORM", "MAX"), labels(s, BenchmarkTask.TTS))
        assertEquals(listOf("MODE", "COOLDOWN", "MAX", "THOUGHT", "TOPK", "TOPP"), labels(s, BenchmarkTask.STT))
        val warmOff = s.copy(runMode = BenchmarkRunMode.WARM_PRIMED, enableThermalCooldown = false)
        assertEquals(listOf("MODE: WARM", "COOLDOWN: OFF", "NORM: AUTO", "MAX: 2048"), BenchmarkSettingsHeader.items(warmOff, BenchmarkTask.TTS).map { it.text })
        val casual = s.copy(ttsNorm = BenchmarkTtsNorm.fromShared(org.bindx.runtime.common.ui.TtsRuleOptions.fromPreset("Casual")))
        assertEquals("NORM: CASUAL", BenchmarkSettingsHeader.items(casual, BenchmarkTask.TTS)[2].text)
        assertEquals("COOLDOWN: 36.0\u00B0C", BenchmarkSettingsHeader.items(s, BenchmarkTask.STT)[1].text)
    }

    @Test
    fun thinkingTierUsesTheDaemonsValues() {
        assertEquals(listOf("off", "low", "med", "high"), BenchmarkThought.TIERS.map { BenchmarkThought.wire(it) })
        assertEquals("med", BenchmarkThought.wire(BenchmarkSettings().thoughtTier))
        org.junit.Assert.assertThrows(IllegalStateException::class.java) { BenchmarkThought.wire("medium") }
    }
}
