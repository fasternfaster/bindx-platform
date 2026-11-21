package org.bindx.chat.ui.components

import org.bindx.chat.data.MessageNode

/**
 * Token breakdown across four prompt/turn categories anchored to the runtime used count (`SPOKE-21`).
 */
data class ContextTokenBreakdown(
    val toolsAndSystemTokens: Int,
    val toolCallsTokens: Int,
    val thinkingTokens: Int,
    val conversationTokens: Int,
    val totalUsedTokens: Int,
    val windowTokens: Int,
)

/**
 * Estimates per-category token usage across the active branch from the latest `Context Memory Anchor`
 * downward (`SPOKE-11.1`, `SPOKE-11.2`), scaling proportionally so all four buckets sum to [usedTokens].
 */
fun computeContextBreakdown(
    activeBranch: List<MessageNode>,
    systemPrompt: String,
    offeredToolsChars: Int,
    usedTokens: Int,
    windowTokens: Int,
): ContextTokenBreakdown {
    val safeUsed = usedTokens.coerceAtLeast(0)
    val safeWindow = windowTokens.coerceAtLeast(1)
    if (safeUsed == 0) {
        return ContextTokenBreakdown(
            toolsAndSystemTokens = 0,
            toolCallsTokens = 0,
            thinkingTokens = 0,
            conversationTokens = 0,
            totalUsedTokens = 0,
            windowTokens = safeWindow,
        )
    }

    val anchorIndex = activeBranch.indexOfLast { it.route == "Context Memory Anchor" }
    val slice = if (anchorIndex >= 0) activeBranch.subList(anchorIndex, activeBranch.size) else activeBranch

    val toolsAndSystemChars = systemPrompt.trim().length.toLong() + offeredToolsChars.coerceAtLeast(0).toLong()
    var toolCallsChars = 0L
    var thinkingChars = 0L
    var conversationChars = 0L

    for (node in slice) {
        for (round in node.toolRounds) {
            toolCallsChars += (round.name.length + round.arguments.length + round.result.length).toLong()
            thinkingChars += round.thinking.length.toLong()
            conversationChars += round.preface.length.toLong()
        }
        thinkingChars += (node.thinkingText?.length ?: 0).toLong()
        conversationChars += node.text.length.toLong() +
            node.attachments.sumOf { (it.extractedText?.length ?: 0).toLong() }
    }

    val weights = longArrayOf(toolsAndSystemChars, toolCallsChars, thinkingChars, conversationChars)
    val totalWeight = weights.sum()
    if (totalWeight <= 0L) {
        return ContextTokenBreakdown(
            toolsAndSystemTokens = safeUsed,
            toolCallsTokens = 0,
            thinkingTokens = 0,
            conversationTokens = 0,
            totalUsedTokens = safeUsed,
            windowTokens = safeWindow,
        )
    }

    val alloc = IntArray(4)
    val remainders = LongArray(4)
    var assigned = 0
    for (i in 0..3) {
        val product = weights[i] * safeUsed.toLong()
        alloc[i] = (product / totalWeight).toInt()
        remainders[i] = product % totalWeight
        assigned += alloc[i]
    }
    var leftover = safeUsed - assigned
    if (leftover > 0) {
        val order = (0..3)
            .filter { weights[it] > 0L }
            .sortedWith(compareByDescending<Int> { remainders[it] }.thenByDescending { weights[it] })
        for (idx in order) {
            if (leftover <= 0) break
            alloc[idx]++
            leftover--
        }
    }

    return ContextTokenBreakdown(
        toolsAndSystemTokens = alloc[0],
        toolCallsTokens = alloc[1],
        thinkingTokens = alloc[2],
        conversationTokens = alloc[3],
        totalUsedTokens = safeUsed,
        windowTokens = safeWindow,
    )
}
