package org.bindx.chat.ui

import org.bindx.chat.data.MessageNode

/**
 * Aurora covers a turn from the moment Send is pressed through loading,
 * warming up, and reading/prefill, then fades out once generation starts.
 * An idle chat stays black.
 */
internal object AuroraVisibility {
    fun show(isPreparing: Boolean): Boolean = isPreparing
}

internal fun isTurnPreparing(
    isGenerating: Boolean,
    activeNode: MessageNode?,
): Boolean {
    if (!isGenerating) return false
    if (activeNode == null || !activeNode.isGenerating) return true
    return activeNode.bubbleGenerateStartedAtMs == 0L &&
        activeNode.text.isBlank() &&
        activeNode.thinkingText.isNullOrBlank() &&
        activeNode.toolRounds.isEmpty() &&
        activeNode.liveToolName.isNullOrBlank() &&
        activeNode.workStartedAtMs == 0L &&
        activeNode.generatedImageUri == null
}
