package org.bindx.manager.ui.components.playground

/**
 * Standardized Benchmark Execution Settings.
 * Applies uniform parameters across all models in a comparative run to eliminate variable drift.
 */
data class BenchmarkSettings(
    // Context window, top-p and top-k are per-model Hub settings; a request cannot set them, so a benchmark has none.
    val maxTokens: Int = 2048,
    val temperature: Float = 0.0f,
    val thoughtTier: String = "MEDIUM",
    val runMode: BenchmarkRunMode = BenchmarkRunMode.COLD_LOAD,
    val enableThermalCooldown: Boolean = true,
    val cooldownTargetCelsius: Float = 36.0f,
    val enableAutomatedEval: Boolean = true,
)

enum class BenchmarkRunMode(val label: String, val description: String) {
    COLD_LOAD("Cold Load Only", "Fresh process/load with cold cache, measuring load time and first turn"),
    WARM_PRIMED("Warm Primed", "Quick handshake prompt primes weights/kernels before timed run"),
    MULTI_TURN("Multi-Turn Follow-up", "Runs Prompt 1 then Prompt 2 into warm context to evaluate follow-up degradation"),
}

/** The benchmark's thinking tiers and the values the daemon accepts for them. */
object BenchmarkThought {
    val TIERS = listOf("NONE", "LOW", "MEDIUM", "HIGH")

    /** Request value for [tier]; an unknown tier is an error, never a silent Hub fallback. */
    fun wire(tier: String): String = when (tier) {
        "NONE" -> "off"
        "LOW" -> "low"
        "MEDIUM" -> "med"
        "HIGH" -> "high"
        else -> error("Unknown thinking tier: $tier")
    }
}
