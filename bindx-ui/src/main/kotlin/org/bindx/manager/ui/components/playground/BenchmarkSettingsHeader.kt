package org.bindx.manager.ui.components.playground

/** Matrix settings header: only the settings the task's runs actually use. */
object BenchmarkSettingsHeader {
    data class Item(val text: String, val color: Long)

    fun items(s: BenchmarkSettings, task: BenchmarkTask): List<Item> = when (task) {
        BenchmarkTask.TEXT -> listOf(
            Item("CTX: ${s.contextWindow}", 0xFF81D4FA),
            Item("MAX: ${s.maxTokens}", 0xFF80CBC4),
            Item("TEMP: ${s.temperature}", 0xFFFFD54F),
            Item("TOP-P: ${s.topP}", 0xFFCE93D8),
            Item("TOP-K: ${s.topK}", 0xFFFFAB91),
            Item("THOUGHT: ${s.thoughtTier}", 0xFFB0BEC5),
        )
        // Speech runs take no generation settings; only priming and cooldown apply.
        BenchmarkTask.TTS, BenchmarkTask.STT -> listOf(
            Item("MODE: " + if (s.runMode == BenchmarkRunMode.WARM_PRIMED) "WARM" else "COLD", 0xFF81D4FA),
            Item("COOLDOWN: " + if (s.enableThermalCooldown) "${s.cooldownTargetCelsius}\u00B0C" else "OFF", 0xFFB0BEC5),
        )
    }
}
