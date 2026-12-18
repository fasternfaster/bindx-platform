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
    includePriorThinking: Boolean = true,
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

    for ((index, node) in slice.withIndex()) {
        val countThinking = includePriorThinking || index == slice.lastIndex
        for (round in node.toolRounds) {
            toolCallsChars += (round.name.length + round.arguments.length + round.result.length).toLong()
            if (countThinking) thinkingChars += round.thinking.length.toLong()
            conversationChars += round.preface.length.toLong()
        }
        if (node.isGenerating && !node.liveToolName.isNullOrBlank()) {
            toolCallsChars += (node.liveToolName!!.length + (node.liveToolArguments?.length ?: 0)).toLong()
        }
        if (countThinking) thinkingChars += (node.thinkingText?.length ?: 0).toLong()
        conversationChars += node.text.length.toLong() +
            node.attachments.sumOf { (it.extractedText?.length ?: 0).toLong() }
    }

    val dynamicWeights = longArrayOf(toolCallsChars, thinkingChars, conversationChars)
    val dynamicWeightSum = dynamicWeights.sum()
    if (toolsAndSystemChars <= 0L && dynamicWeightSum <= 0L) {
        return ContextTokenBreakdown(
            toolsAndSystemTokens = safeUsed,
            toolCallsTokens = 0,
            thinkingTokens = 0,
            conversationTokens = 0,
            totalUsedTokens = safeUsed,
            windowTokens = safeWindow,
        )
    }

    // Anchor tool definitions & system prompt to their fixed ~4 chars/token baseline so
    // live thinking/tool-call/reply tokens do not inflate the static prompt bucket.
    val estimatedToolsAndSystem = if (toolsAndSystemChars <= 0L) 0 else ((toolsAndSystemChars + 3L) / 4L).toInt()
    if (dynamicWeightSum <= 0L) {
        val liveThinking = slice.lastOrNull()?.isGenerating == true && estimatedToolsAndSystem < safeUsed
        return ContextTokenBreakdown(
            toolsAndSystemTokens = if (liveThinking) estimatedToolsAndSystem else safeUsed,
            toolCallsTokens = 0,
            thinkingTokens = if (liveThinking) safeUsed - estimatedToolsAndSystem else 0,
            conversationTokens = 0,
            totalUsedTokens = safeUsed,
            windowTokens = safeWindow,
        )
    }

    if (estimatedToolsAndSystem < safeUsed) {
        val dynamicAlloc = distributeProportionally(dynamicWeights, safeUsed - estimatedToolsAndSystem)
        return ContextTokenBreakdown(
            toolsAndSystemTokens = estimatedToolsAndSystem,
            toolCallsTokens = dynamicAlloc[0],
            thinkingTokens = dynamicAlloc[1],
            conversationTokens = dynamicAlloc[2],
            totalUsedTokens = safeUsed,
            windowTokens = safeWindow,
        )
    }

    val allAlloc = distributeProportionally(
        longArrayOf(toolsAndSystemChars, toolCallsChars, thinkingChars, conversationChars),
        safeUsed,
    )
    return ContextTokenBreakdown(
        toolsAndSystemTokens = allAlloc[0],
        toolCallsTokens = allAlloc[1],
        thinkingTokens = allAlloc[2],
        conversationTokens = allAlloc[3],
        totalUsedTokens = safeUsed,
        windowTokens = safeWindow,
    )
}

private fun distributeProportionally(weights: LongArray, totalTokens: Int): IntArray {
    val alloc = IntArray(weights.size)
    if (totalTokens <= 0) return alloc
    val totalWeight = weights.sum()
    if (totalWeight <= 0L) return alloc

    val remainders = LongArray(weights.size)
    var assigned = 0
    for (i in weights.indices) {
        val product = weights[i] * totalTokens.toLong()
        alloc[i] = (product / totalWeight).toInt()
        remainders[i] = product % totalWeight
        assigned += alloc[i]
    }
    var leftover = totalTokens - assigned
    if (leftover > 0) {
        val order = weights.indices
            .filter { weights[it] > 0L }
            .sortedWith(compareByDescending<Int> { remainders[it] }.thenByDescending { weights[it] })
        for (idx in order) {
            if (leftover <= 0) break
            alloc[idx]++
            leftover--
        }
    }
    return alloc
}
