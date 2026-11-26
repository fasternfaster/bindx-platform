package org.bindx.runtime.ui.models

import kotlin.math.roundToInt

/**
 * Thinking effort for one model.
 * The budget is a fraction of the context window, then a hard cap, so a 256K window
 * does not spend tens of thousands of tokens on the thought.
 */
enum class ThinkingTier {
    OFF,
    LOW,
    MEDIUM,
    HIGH,
    XHIGH,
    CUSTOM,
    ;

    fun stored(): String = when (this) {
        OFF -> "off"
        LOW -> "low"
        MEDIUM -> "med"
        HIGH -> "high"
        XHIGH -> "xhigh"
        CUSTOM -> "custom"
    }

    companion object {
        fun fromStored(raw: String?): ThinkingTier? = when (raw) {
            "off" -> OFF
            "low" -> LOW
            "med" -> MEDIUM
            "high" -> HIGH
            "xhigh" -> XHIGH
            "custom" -> CUSTOM
            else -> null
        }
    }
}

internal data class ThinkingChoice(
    val tier: ThinkingTier,
    val customTokens: Int,
)

/**
 * Thinking budget = min(fraction × context, hard cap).
 * Effective limit = min(budget, context − prompt − answer reserve − headroom).
 * Headroom is at least 5% of the context and at least 1,000 tokens.
 *
 * Answer reserve follows the same shape, with its own fraction and cap:
 * low 5% up to 4,096, medium 7.5% up to 8,192, high and a positive custom count 12.5% up to 16,384.
 * Custom -1 is unlimited. It is not capped like High and may use the whole context.
 */
internal object ThinkingBudget {
    const val LOW_CAP = 2_048
    const val MEDIUM_CAP = 8_192
    const val HIGH_CAP = 16_384
    const val XHIGH_CAP = 32_768
    const val LOW_ANSWER_CAP = 4_096
    const val HEADROOM_MIN = 1_000
    const val THINKING_SLIDER_STEP = 512

    fun thinkingTokens(tier: ThinkingTier, contextTokens: Int, customTokens: Int = 0): Int {
        if (tier == ThinkingTier.CUSTOM && customTokens < 0) return -1
        if (contextTokens <= 0 || tier == ThinkingTier.OFF) return 0
        return when (tier) {
            ThinkingTier.OFF -> 0
            ThinkingTier.LOW -> minOf(share(contextTokens, 5, 100), LOW_CAP)
            ThinkingTier.MEDIUM -> minOf(share(contextTokens, 125, 1_000), MEDIUM_CAP)
            ThinkingTier.HIGH -> minOf(share(contextTokens, 25, 100), HIGH_CAP)
            ThinkingTier.XHIGH -> minOf(share(contextTokens, 35, 100), XHIGH_CAP)
            ThinkingTier.CUSTOM -> customTokens
        }
    }

    fun answerReserve(tier: ThinkingTier, contextTokens: Int): Int {
        if (contextTokens <= 0 || tier == ThinkingTier.OFF) return 0
        return when (tier) {
            ThinkingTier.OFF -> 0
            ThinkingTier.LOW -> minOf(share(contextTokens, 5, 100), LOW_ANSWER_CAP)
            ThinkingTier.MEDIUM -> minOf(share(contextTokens, 75, 1_000), MEDIUM_CAP)
            ThinkingTier.HIGH, ThinkingTier.XHIGH, ThinkingTier.CUSTOM -> minOf(share(contextTokens, 125, 1_000), HIGH_CAP)
        }
    }

    fun headroom(contextTokens: Int): Int {
        if (contextTokens <= 0) return HEADROOM_MIN
        return maxOf(share(contextTokens, 5, 100), HEADROOM_MIN)
    }

    /** Answer reserve plus headroom. Zero when thinking is off or custom is unlimited. */
    fun contextReserve(tier: ThinkingTier, contextTokens: Int, customTokens: Int = 0): Int {
        if (tier == ThinkingTier.OFF) return 0
        if (tier == ThinkingTier.CUSTOM && customTokens < 0) return 0
        return answerReserve(tier, contextTokens) + headroom(contextTokens)
    }

    fun effective(tier: ThinkingTier, contextTokens: Int, promptTokens: Int, customTokens: Int = 0): Int {
        val budget = thinkingTokens(tier, contextTokens, customTokens)
        if (budget < 0) return -1
        if (budget == 0) return 0
        val room = contextTokens - promptTokens.coerceAtLeast(0) - contextReserve(tier, contextTokens, customTokens)
        return minOf(budget, room.coerceAtLeast(0))
    }

    /** Tokens left for a custom budget at an empty prompt. Typed entry clamps here and does not snap. */
    fun thinkingCustomRoom(contextTokens: Int): Int {
        if (contextTokens <= 0) return 0
        return (contextTokens - contextReserve(ThinkingTier.CUSTOM, contextTokens)).coerceAtLeast(0)
    }

    /** Largest multiple of 512 that fits in [thinkingCustomRoom]. The room itself when it is under 512. */
    fun thinkingSliderMax(contextTokens: Int): Int {
        val room = thinkingCustomRoom(contextTokens)
        if (room < THINKING_SLIDER_STEP) return room
        return room - room % THINKING_SLIDER_STEP
    }

    /**
     * Slider stops are unlimited, then 0, then each 512 step.
     * Unlimited is its own stop so it has width. A range of -1..max would draw -1 on top of 0.
     */
    fun thinkingSliderLastIndex(contextTokens: Int): Int {
        val max = thinkingSliderMax(contextTokens)
        if (max <= 0) return 1
        if (max < THINKING_SLIDER_STEP) return 2
        return 1 + max / THINKING_SLIDER_STEP
    }

    /** 0 is unlimited. 1 is 0 tokens. Each later stop is one more step of 512. */
    fun thinkingSliderIndex(value: Int, contextTokens: Int): Float {
        val last = thinkingSliderLastIndex(contextTokens).toFloat()
        if (value < 0) return 0f
        val max = thinkingSliderMax(contextTokens)
        if (value <= 0 || max <= 0) return 1f.coerceAtMost(last)
        val span = if (max < THINKING_SLIDER_STEP) {
            1f + value.coerceAtMost(max).toFloat() / max
        } else {
            1f + value.coerceAtMost(max).toFloat() / THINKING_SLIDER_STEP
        }
        return span.coerceIn(1f, last)
    }

    fun thinkingValueAtIndex(index: Int, contextTokens: Int): Int {
        val i = index.coerceIn(0, thinkingSliderLastIndex(contextTokens))
        if (i == 0) return -1
        val max = thinkingSliderMax(contextTokens)
        if (max < THINKING_SLIDER_STEP) return if (i <= 1) 0 else max
        return ((i - 1) * THINKING_SLIDER_STEP).coerceAtMost(max)
    }

    fun thinkingSliderFromDrag(rawIndex: Float, contextTokens: Int): Int = thinkingValueAtIndex(rawIndex.roundToInt(), contextTokens)

    /** Nearest 512 step inside 0..[thinkingSliderMax]. Does not include unlimited. */
    fun snapThinkingSlider(value: Int, contextTokens: Int): Int {
        val max = thinkingSliderMax(contextTokens)
        if (max <= 0) return 0
        val clamped = value.coerceIn(0, max)
        if (max < THINKING_SLIDER_STEP) {
            return if (clamped * 2 >= max) max else 0
        }
        val steps = (clamped.toDouble() / THINKING_SLIDER_STEP).roundToInt()
        return (steps * THINKING_SLIDER_STEP).coerceIn(0, max)
    }

    fun thinkingSliderDown(current: Int, contextTokens: Int): Int {
        if (current < 0) return -1
        val index = thinkingSliderIndex(current, contextTokens).roundToInt()
        val at = thinkingValueAtIndex(index, contextTokens)
        val lower = if (at < current) index else index - 1
        return thinkingValueAtIndex(lower, contextTokens)
    }

    fun thinkingSliderUp(current: Int, contextTokens: Int): Int {
        val index = thinkingSliderIndex(current, contextTokens).roundToInt()
        val at = thinkingValueAtIndex(index, contextTokens)
        val higher = if (at > current) index else index + 1
        return thinkingValueAtIndex(higher, contextTokens)
    }

    /**
     * Null when [raw] is not a finished integer.
     * -1 stays unlimited. Any other value clamps to the custom room and does not round to 512.
     */
    fun parseThinkingCustom(raw: String, contextTokens: Int): Int? {
        val trimmed = raw.trim()
        if (trimmed == "-" || trimmed.isEmpty()) return null
        val value = trimmed.toIntOrNull() ?: return null
        if (value < 0) return if (value == -1) -1 else null
        return value.coerceIn(0, thinkingCustomRoom(contextTokens))
    }

    private fun share(contextTokens: Int, numerator: Int, denominator: Int): Int = (contextTokens.toLong() * numerator / denominator).toInt()
}
