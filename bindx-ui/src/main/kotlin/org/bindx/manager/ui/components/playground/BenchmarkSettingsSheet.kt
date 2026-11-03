package org.bindx.manager.ui.components.playground

/**
 * Standardized Benchmark Execution Settings.
 * Applies uniform parameters across all models in a comparative run to eliminate variable drift.
 */
data class BenchmarkSettings(
    // Context length stays on each model's tuning sheet. Chat template stays on (the request omits it).
    /** Longest answer. Same dial as model tuning ("Longest answer allowed"), llama.cpp `n_predict`. */
    val maxTokens: Int = 2048,
    val temperature: Float = 0.0f,
    val thoughtTier: String = "MEDIUM",
    /** Word choice variety. Same recommended default as model tuning. */
    val topK: Int = BenchmarkSampling.TOP_K,
    /** Answer focus. Same recommended default as model tuning. 0 is a real value. */
    val topP: Float = BenchmarkSampling.TOP_P,
    /** STT longest answer. Speech-in uses this; 512 covers a long clip. */
    val sttMaxTokens: Int = 512,
    /** STT thinking. Speech-in always transcribes with thinking off, so this stays Off. */
    val sttThoughtTier: String = "NONE",
    /** TTS synthesis budget. The request sends this; a model that ignores it is unchanged. */
    val ttsMaxTokens: Int = 2048,
    val runMode: BenchmarkRunMode = BenchmarkRunMode.COLD_LOAD,
    val enableThermalCooldown: Boolean = true,
    val cooldownTargetCelsius: Float = 36.0f,
    val enableAutomatedEval: Boolean = true,
    /** TTS only. Auto per model, or one shared preset / custom rules for every model. */
    val ttsNorm: BenchmarkTtsNorm = BenchmarkTtsNorm(),
    /**
     * Image generation. True: each model uses its own steps and CFG.
     * False: [imageSteps] and [imageCfg] apply to every model. The seed is always shared.
     */
    val imageStepsAuto: Boolean = true,
    val imageSteps: Int = BenchmarkImageRun.DEFAULT_STEPS,
    val imageCfg: Float = BenchmarkImageRun.DEFAULT_CFG,
    /** 0 or less: one random seed is drawn for the whole suite. A positive seed is shared as entered. */
    val imageSeed: Long = BenchmarkImageRun.DEFAULT_SEED,
    val imageNegative: String = "",
)

enum class BenchmarkRunMode(val label: String) {
    COLD_LOAD("Cold Load Only"),
    WARM_PRIMED("Warm Primed"),
}

/** Recommended sampling defaults. They match model tuning (top-k 40, top-p 0.95). */
object BenchmarkSampling {
    const val TOP_K = 40
    const val TOP_P = 0.95f
    const val TOP_K_MIN = 1
    const val TOP_K_MAX = 100
}

/**
 * Longest-answer range. It matches model tuning (`ModelTuningPrefs` 256–32768, step 256).
 * The benchmark slider used to stop at 2048, which is the default, not the engine limit.
 */
object BenchmarkTokenRange {
    const val MIN = 256
    const val MAX = 32768
    const val STEP = 256
    const val TEMP_MAX = 2f

    fun snap(value: Int): Int {
        val snapped = ((value + STEP / 2) / STEP) * STEP
        return snapped.coerceIn(MIN, MAX)
    }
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
