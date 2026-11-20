package org.bindx.runtime.common

import org.bindx.core.InferenceRequest

/**
 * Decision produced by [ContextGrowthPlan.resolve] for Grow-To-Ceiling (`ENG-16.3.5`).
 *
 * [targetWindow] is the context window size the turn should load or keep resident.
 * [grew] is true only when a currently resident window is stepped upward.
 */
data class ContextGrowthDecision(
    val targetWindow: Int,
    val grew: Boolean,
)

/**
 * Pure Grow-To-Ceiling window sizing state machine (`ENG-16.3.5`).
 *
 * When enabled on an on-device text/vision model, initial load starts at the smallest
 * 512-token multiple fitting `promptTokens + maxAnswerTokens` within the saved ceiling,
 * and subsequent turns keep warm KV resident until needed tokens exceed the loaded window,
 * stepping by `maxAnswerTokens + 512` up to [ceiling].
 */
object ContextGrowthPlan {
    private const val STEP_BLOCK = 512

    fun resolve(
        ceiling: Int,
        maxAnswerTokens: Int,
        promptTokens: Int,
        currentLoadedWindow: Int,
        growEnabled: Boolean,
    ): ContextGrowthDecision {
        val safeCeiling = ceiling.coerceAtLeast(STEP_BLOCK)
        val safeReply = maxAnswerTokens.coerceAtLeast(1)
        val safePrompt = promptTokens.coerceAtLeast(0)
        if (!growEnabled) {
            return ContextGrowthDecision(targetWindow = safeCeiling, grew = false)
        }
        val needed = safePrompt + safeReply
        if (currentLoadedWindow <= 0) {
            val initial = if (needed >= safeCeiling) {
                safeCeiling
            } else {
                (((needed + STEP_BLOCK - 1) / STEP_BLOCK) * STEP_BLOCK).coerceIn(STEP_BLOCK, safeCeiling)
            }
            return ContextGrowthDecision(targetWindow = initial, grew = false)
        }
        if (currentLoadedWindow > safeCeiling) {
            return ContextGrowthDecision(targetWindow = safeCeiling, grew = false)
        }
        if (needed <= currentLoadedWindow) {
            return ContextGrowthDecision(targetWindow = currentLoadedWindow, grew = false)
        }
        if (currentLoadedWindow >= safeCeiling) {
            return ContextGrowthDecision(targetWindow = safeCeiling, grew = false)
        }
        val step = safeReply + STEP_BLOCK
        var next = currentLoadedWindow
        while (next < needed && next < safeCeiling) {
            next = (next + step).coerceAtMost(safeCeiling)
        }
        return ContextGrowthDecision(targetWindow = next, grew = next > currentLoadedWindow)
    }

    /**
     * Heuristic prompt token count used on cold loads or engines whose `countContextSuffix` returns -1.
     */
    fun estimatePromptTokens(
        systemPrompt: String = "",
        prompt: String = "",
        chatMessagesJson: String = "",
        toolsJson: String = "",
        frameCount: Int = 0,
        audioDurationMs: Long = 0L,
    ): Int {
        val effectivePrompt = if (prompt == InferenceRequest.CHAT_MESSAGES_IN_PROMPT) "" else prompt
        val textChars = systemPrompt.length +
            effectivePrompt.length +
            chatMessagesJson.length +
            toolsJson.length
        val textTokens = if (textChars <= 0) 0 else (textChars + 2) / 3
        val imageTokens = frameCount.coerceAtLeast(0) * 512
        val audioSeconds = ((audioDurationMs.coerceAtLeast(0L) + 999L) / 1000L).toInt()
        val audioTokens = audioSeconds * 25
        return textTokens + imageTokens + audioTokens
    }
}
