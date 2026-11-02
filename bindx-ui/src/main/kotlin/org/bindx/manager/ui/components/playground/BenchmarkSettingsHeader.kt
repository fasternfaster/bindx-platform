package org.bindx.manager.ui.components.playground

/** Matrix settings header: only the settings the task's runs actually use. */
object BenchmarkSettingsHeader {
    data class Item(val text: String, val color: Long)

    fun items(s: BenchmarkSettings, task: BenchmarkTask): List<Item> {
        // Priming and cooldown apply to every task.
        val common = listOf(
            Item("MODE: " + if (s.runMode == BenchmarkRunMode.WARM_PRIMED) "WARM" else "COLD", 0xFF81D4FA),
            Item("COOLDOWN: " + if (s.enableThermalCooldown) "${s.cooldownTargetCelsius}\u00B0C" else "OFF", 0xFFB0BEC5),
        )
        return when (task) {
            BenchmarkTask.TEXT -> common + listOf(
                Item("MAX: ${s.maxTokens}", 0xFF80CBC4),
                Item("TEMP: ${s.temperature}", 0xFFFFD54F),
                Item("THOUGHT: ${s.thoughtTier}", 0xFFCE93D8),
            )
            // Speech runs take no generation settings.
            BenchmarkTask.TTS, BenchmarkTask.STT -> common
        }
    }
}
