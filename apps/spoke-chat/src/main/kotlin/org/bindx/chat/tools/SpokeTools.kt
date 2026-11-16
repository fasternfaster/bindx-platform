package org.bindx.chat.tools

import android.content.SharedPreferences

/** One built-in tool the model may call. Phase 1 is Clock and Calculator. */
internal enum class SpokeToolId {
    CLOCK,
    CALCULATOR,
}

/**
 * Saved Tools section. The master switch defaults off, so a turn sends no schemas
 * until the user turns tools on. Clock and Calculator default on and are offered
 * only while the master switch is on.
 */
data class SpokeToolSettings(
    val master: Boolean = false,
    val maxRounds: Int = 8,
    val clock: Boolean = true,
    val calculator: Boolean = true,
)

/** Schema and the short description the info icon shows. */
internal data class SpokeTool(
    val id: SpokeToolId,
    val title: String,
    val functionName: String,
    val description: String,
    val touches: String,
    val leavesPhone: Boolean,
    val parametersJson: String,
    val defaultEnabled: Boolean,
) {
    fun infoBody(): String {
        val where = if (leavesPhone) "A call leaves the phone." else "A call stays on the phone."
        return "$description\n\n$touches\n\n$where"
    }
}

internal object SpokeTools {
    const val KEY_MASTER = "tools_master"
    const val KEY_MAX_ROUNDS = "tools_max_rounds"
    const val KEY_CLOCK = "tools_clock"
    const val KEY_CALCULATOR = "tools_calculator"

    const val DEFAULT_MAX_ROUNDS = 8
    const val MIN_ROUNDS = 1
    const val MAX_ROUNDS = 32

    const val ROUNDS_INFO =
        "This is the safety stop. A turn still ends earlier when the model stops calling tools."

    const val UNSUPPORTED_REASON = "This model cannot call tools."

    val CLOCK = SpokeTool(
        id = SpokeToolId.CLOCK,
        title = "Clock",
        functionName = "clock",
        description = "Reports the phone's date, time, and time zone.",
        touches = "Reads the device clock. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{},"additionalProperties":false}""",
        defaultEnabled = true,
    )

    val CALCULATOR = SpokeTool(
        id = SpokeToolId.CALCULATOR,
        title = "Calculator",
        functionName = "calculator",
        description = "Evaluates one math expression. Arithmetic, powers, roots, trigonometry, logarithms, factorial, rounding, and scientific notation. SIN, COS, and TAN take degrees. SINR, COSR, and TANR take radians. Constants are PI and E. No variables and no assignment.",
        touches = "Reads the expression only. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"expression":{"type":"string","description":"One math expression. Operators + - * / ^ %. Functions such as SQRT, SIN, COS, TAN, LOG, LOG10, ABS, and FACT. Constants PI and E. No variables."}},"required":["expression"],"additionalProperties":false}""",
        defaultEnabled = true,
    )

    val PHASE_1 = listOf(CLOCK, CALCULATOR)

    fun clampRounds(value: Int): Int = value.coerceIn(MIN_ROUNDS, MAX_ROUNDS)

    fun normalize(settings: SpokeToolSettings): SpokeToolSettings =
        settings.copy(maxRounds = clampRounds(settings.maxRounds))

    /**
     * Tools this turn may offer. Empty when the master switch is off, or when the
     * loaded template reports that it cannot call tools. Saved switches are unchanged.
     */
    fun offered(settings: SpokeToolSettings, templateSupportsTools: Boolean): List<SpokeTool> {
        if (!templateSupportsTools || !settings.master) return emptyList()
        return PHASE_1.filter { tool ->
            when (tool.id) {
                SpokeToolId.CLOCK -> settings.clock
                SpokeToolId.CALCULATOR -> settings.calculator
            }
        }
    }

    fun enabled(settings: SpokeToolSettings, id: SpokeToolId): Boolean = when (id) {
        SpokeToolId.CLOCK -> settings.clock
        SpokeToolId.CALCULATOR -> settings.calculator
    }

    fun withEnabled(settings: SpokeToolSettings, id: SpokeToolId, enabled: Boolean): SpokeToolSettings =
        when (id) {
            SpokeToolId.CLOCK -> settings.copy(clock = enabled)
            SpokeToolId.CALCULATOR -> settings.copy(calculator = enabled)
        }

    fun read(prefs: SharedPreferences): SpokeToolSettings = normalize(
        SpokeToolSettings(
            master = prefs.getBoolean(KEY_MASTER, false),
            maxRounds = prefs.getInt(KEY_MAX_ROUNDS, DEFAULT_MAX_ROUNDS),
            clock = prefs.getBoolean(KEY_CLOCK, true),
            calculator = prefs.getBoolean(KEY_CALCULATOR, true),
        ),
    )

    fun write(prefs: SharedPreferences, settings: SpokeToolSettings) {
        val next = normalize(settings)
        prefs.edit()
            .putBoolean(KEY_MASTER, next.master)
            .putInt(KEY_MAX_ROUNDS, next.maxRounds)
            .putBoolean(KEY_CLOCK, next.clock)
            .putBoolean(KEY_CALCULATOR, next.calculator)
            .apply()
    }
}
