package org.bindx.manager.cloud

import org.bindx.runtime.engine.ContextTokenBeat

/**
 * Context occupancy for one Web API turn.
 *
 * The prompt estimate plus the text streamed so far moves the gauge while the provider has not
 * reported usage. A reported total (prompt + completion, including thoughts) replaces that estimate.
 * [ContextTokenBeat] throttles the live callbacks the same way a local engine does.
 */
internal class WebApiContextCount(
    initialPromptTokens: Int,
    private val beat: ContextTokenBeat = ContextTokenBeat(),
) {
    private val promptEstimate: Int = initialPromptTokens.coerceAtLeast(0)
    private var providerPrompt: Int = 0
    private var providerCompletion: Int = 0
    private var sawProviderPrompt: Boolean = false
    private var sawProviderCompletion: Boolean = false
    private var reportedTotal: Int = 0
    private var generatedChars: Int = 0

    /** A count to publish now, or null when this chunk did not change the gauge. */
    fun onDelta(delta: CloudStreamer.ParsedTokenDelta): Int? {
        var changed = false
        if (delta.promptTokens > 0) {
            providerPrompt = delta.promptTokens
            sawProviderPrompt = true
            changed = true
        }
        if (delta.completionTokens > 0) {
            providerCompletion = delta.completionTokens
            sawProviderCompletion = true
            changed = true
        }
        if (delta.contextTokens > 0) {
            reportedTotal = delta.contextTokens
            changed = true
        }
        val added = delta.text.length + delta.reasoning.length
        if (added > 0) {
            generatedChars += added
            changed = true
        }
        if (!changed) return null
        val count = live()
        if (count <= 0) return null
        return beat.observe(count)
    }

    /** What the gauge should show while the reply is still streaming. */
    fun live(): Int {
        val summed = promptNow() + completionNow()
        return maxOf(reportedTotal, summed)
    }

    /**
     * The count stored when the turn ends. The provider total wins, including thought tokens
     * that are not part of the answer count. Otherwise the prompt plus what was generated.
     */
    fun finalCount(): Int = when {
        reportedTotal > 0 -> reportedTotal
        sawProviderCompletion -> promptNow() + providerCompletion
        else -> live()
    }

    /** The last count, when it was not already published. */
    fun finish(): Int? = beat.finish(finalCount())

    private fun promptNow(): Int = if (sawProviderPrompt) providerPrompt else promptEstimate

    private fun completionNow(): Int = when {
        sawProviderCompletion -> providerCompletion
        generatedChars > 0 -> (generatedChars / 4).coerceAtLeast(1)
        else -> 0
    }
}

/** Full context occupancy from one usage object. [extra] is thought tokens a total does not already include. */
internal fun webApiUsageContext(total: Int, prompt: Int, completion: Int, extra: Int = 0): Int = when {
    total > 0 -> total
    prompt + completion + extra > 0 -> prompt + completion + extra
    else -> 0
}
