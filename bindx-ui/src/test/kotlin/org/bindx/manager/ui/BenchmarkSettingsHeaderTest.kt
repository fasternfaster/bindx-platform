package org.bindx.manager.ui.components.playground

import org.junit.Assert.assertEquals
import org.junit.Test

class BenchmarkSettingsHeaderTest {
    private fun labels(s: BenchmarkSettings, t: BenchmarkTask) = BenchmarkSettingsHeader.items(s, t).map { it.text.substringBefore(':') }

    @Test
    fun speechShowsNoGenerationSettings() {
        val s = BenchmarkSettings()
        assertEquals(listOf("CTX", "MAX", "TEMP", "TOP-P", "TOP-K", "THOUGHT"), labels(s, BenchmarkTask.TEXT))
        assertEquals(listOf("MODE", "COOLDOWN"), labels(s, BenchmarkTask.TTS))
        assertEquals(listOf("MODE", "COOLDOWN"), labels(s, BenchmarkTask.STT))
        val warmOff = s.copy(runMode = BenchmarkRunMode.WARM_PRIMED, enableThermalCooldown = false)
        assertEquals(listOf("MODE: WARM", "COOLDOWN: OFF"), BenchmarkSettingsHeader.items(warmOff, BenchmarkTask.TTS).map { it.text })
        assertEquals("COOLDOWN: 36.0\u00B0C", BenchmarkSettingsHeader.items(s, BenchmarkTask.STT)[1].text)
    }
}
