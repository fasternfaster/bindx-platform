package org.bindx.manager.ui.components.playground

import org.bindx.runtime.common.ui.TtsRuleOptions
import org.json.JSONObject

/**
 * How a TTS benchmark prepares text before synthesis.
 * [AUTO] uses each model's saved playground rules, including manifest preferences.
 * Any other [mode] is one shared preset (or Custom dials) applied to every model.
 */
data class BenchmarkTtsNorm(
    val mode: String = AUTO,
    val codeBlocks: Boolean = false,
    val acronyms: Boolean = false,
    val mathSymbols: Boolean = false,
    val currencies: Boolean = true,
    val units: Boolean = true,
    val numbersDates: Boolean = false,
    val emojiVerbalization: Boolean = true,
    val urlsPaths: Boolean = false,
    val homographs: Boolean = true,
    val leetspeak: Boolean = false,
) {
    fun resolve(perModel: TtsRuleOptions): TtsRuleOptions = when (mode) {
        AUTO -> perModel
        "Custom" -> sharedOptions().copy(voicePrompt = perModel.voicePrompt)
        else -> TtsRuleOptions.fromPreset(mode, perModel.voicePrompt)
    }

    fun sharedOptions(): TtsRuleOptions = if (mode == "Custom") {
        TtsRuleOptions(
            preset = "Custom",
            codeBlocks = codeBlocks,
            acronyms = acronyms,
            mathSymbols = mathSymbols,
            currencies = currencies,
            units = units,
            numbersDates = numbersDates,
            emojiVerbalization = emojiVerbalization,
            urlsPaths = urlsPaths,
            homographs = homographs,
            leetspeak = leetspeak,
        )
    } else {
        TtsRuleOptions.fromPreset(if (mode == AUTO) "Casual" else mode)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("mode", mode)
        .put("codeBlocks", codeBlocks)
        .put("acronyms", acronyms)
        .put("mathSymbols", mathSymbols)
        .put("currencies", currencies)
        .put("units", units)
        .put("numbersDates", numbersDates)
        .put("emojiVerbalization", emojiVerbalization)
        .put("urlsPaths", urlsPaths)
        .put("homographs", homographs)
        .put("leetspeak", leetspeak)

    companion object {
        const val AUTO = "AUTO"
        val KNOWN = setOf(AUTO, "None", "Casual", "Developer", "Accessibility", "Custom")

        fun fromShared(options: TtsRuleOptions) = BenchmarkTtsNorm(
            mode = options.preset,
            codeBlocks = options.codeBlocks,
            acronyms = options.acronyms,
            mathSymbols = options.mathSymbols,
            currencies = options.currencies,
            units = options.units,
            numbersDates = options.numbersDates,
            emojiVerbalization = options.emojiVerbalization,
            urlsPaths = options.urlsPaths,
            homographs = options.homographs,
            leetspeak = options.leetspeak,
        )

        fun fromJson(obj: JSONObject?): BenchmarkTtsNorm {
            if (obj == null) return BenchmarkTtsNorm()
            val mode = obj.optString("mode", AUTO).let { if (it in KNOWN) it else AUTO }
            return BenchmarkTtsNorm(
                mode = mode,
                codeBlocks = obj.optBoolean("codeBlocks", false),
                acronyms = obj.optBoolean("acronyms", false),
                mathSymbols = obj.optBoolean("mathSymbols", false),
                currencies = obj.optBoolean("currencies", true),
                units = obj.optBoolean("units", true),
                numbersDates = obj.optBoolean("numbersDates", false),
                emojiVerbalization = obj.optBoolean("emojiVerbalization", true),
                urlsPaths = obj.optBoolean("urlsPaths", false),
                homographs = obj.optBoolean("homographs", true),
                leetspeak = obj.optBoolean("leetspeak", false),
            )
        }
    }
}
