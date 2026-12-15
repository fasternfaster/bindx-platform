package org.bindx.runtime.common

import java.util.Locale

/**
 * Normalizes, parses, and reconciles server-declared `reasoning_effort` / `thinkingLevel`
 * tiers across Web API endpoints, Hub tuning, and Spoke Chat.
 */
object ReasoningEffortSupport {

    const val EXTRA_METADATA_KEY = "supported_reasoning_efforts"

    private val EFFORT_FIELD_REGEX = Regex(
        """reasoning_effort|reasoning\.effort|thinking_level|thinkingLevel""",
        RegexOption.IGNORE_CASE,
    )

    private val SUPPORTED_LIST_REGEX = Regex(
        """(?:supported\s+levels|supported\s+values|allowed\s+values|valid\s+values|must\s+be\s+one\s+of)\s*:\s*([^\]\)\}\.;\r\n]+)""",
        RegexOption.IGNORE_CASE,
    )

    private val SPLIT_REGEX = Regex("""\s*(?:,|/|\bor\b)\s*""", RegexOption.IGNORE_CASE)

    /** Maps raw effort strings to canonical BindX tier tokens (`off`, `low`, `med`, `high`, `xhigh`). */
    fun normalizeTier(raw: String?): String? {
        val cleaned = raw?.trim()?.trim('"', '\'', '`')?.lowercase(Locale.US) ?: return null
        return when (cleaned) {
            "off", "none", "disabled" -> "off"
            "low" -> "low"
            "med", "medium" -> "med"
            "high" -> "high"
            "xhigh" -> "xhigh"
            else -> null
        }
    }

    /**
     * Parses supported reasoning effort levels from an HTTP 400 error message such as:
     * `HTTP 400: reasoning_effort "medium" is not supported by the chat template, supported levels: low, high, xhigh`
     */
    fun parseSupportedLevelsFromError(errorText: String?): List<String>? {
        if (errorText.isNullOrBlank()) return null
        if (!EFFORT_FIELD_REGEX.containsMatchIn(errorText)) return null
        val match = SUPPORTED_LIST_REGEX.find(errorText) ?: return null
        val rawList = match.groupValues.getOrNull(1)?.trim() ?: return null
        if (rawList.isEmpty()) return null
        val parsed = rawList
            .split(SPLIT_REGEX)
            .mapNotNull { normalizeTier(it) }
            .distinct()
        return parsed.takeIf { it.isNotEmpty() }
    }

    fun encodeCsv(levels: List<String>): String =
        levels.mapNotNull { normalizeTier(it) }.distinct().joinToString(",")

    fun parseCsv(csv: String?): List<String> {
        if (csv.isNullOrBlank()) return emptyList()
        return csv.split(',')
            .mapNotNull { normalizeTier(it) }
            .distinct()
    }

    /**
     * Returns [tier] (normalized) if [supported] is empty or contains it; otherwise returns
     * the first supported level so requests never keep an unsupported tier.
     */
    fun coerceTier(tier: String?, supported: List<String>): String? {
        if (supported.isEmpty()) return tier
        val normalized = normalizeTier(tier)
        return if (normalized != null && normalized in supported) normalized else supported.first()
    }
}
