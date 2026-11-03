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
                Item("TOPK: ${s.topK}", 0xFFFFCC80),
                Item("TOPP: ${s.topP}", 0xFFA5D6A7),
            )
            BenchmarkTask.TTS -> common + listOf(
                Item("NORM: ${normLabel(s.ttsNorm)}", 0xFF80CBC4),
                Item("MAX: ${s.ttsMaxTokens}", 0xFF80CBC4),
            )
            // Speech-in transcribes with thinking off. The request sends the longest answer, top-k, and top-p.
            BenchmarkTask.STT -> common + listOf(
                Item("MAX: ${s.sttMaxTokens}", 0xFF80CBC4),
                Item("THOUGHT: ${s.sttThoughtTier}", 0xFFCE93D8),
                Item("TOPK: ${s.topK}", 0xFFFFCC80),
                Item("TOPP: ${s.topP}", 0xFFA5D6A7),
            )
            BenchmarkTask.IMAGE -> common + listOf(
                Item(if (s.imageStepsAuto) "STEPS: AUTO" else "STEPS: ${s.imageSteps}", 0xFFF06292),
                Item(
                    if (s.imageStepsAuto) "CFG: AUTO" else String.format(java.util.Locale.US, "CFG: %.1f", s.imageCfg),
                    0xFFF48FB1,
                ),
                Item("SEED: " + if (s.imageSeed > 0L) s.imageSeed.toString() else "RANDOM", 0xFFFFD54F),
            )
        }
    }

    private fun normLabel(norm: BenchmarkTtsNorm): String =
        if (norm.mode == BenchmarkTtsNorm.AUTO) "AUTO" else norm.mode.uppercase()
}
