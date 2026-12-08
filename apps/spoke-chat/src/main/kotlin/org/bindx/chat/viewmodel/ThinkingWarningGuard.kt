package org.bindx.chat.viewmodel

import android.content.SharedPreferences
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode

/**
 * Guards the "Thinking was enabled, but this model produced no reasoning." hint so trivial prompts
 * (e.g. "hi", "hello") do not trigger false positives, transient skips do not warn on the first
 * non-trivial turn, and models that have ever produced reasoning are not flagged again.
 */
internal object ThinkingWarningGuard {
    const val PREFS_NAME = "spoke_chat_prefs"
    const val MIN_WORDS = 5
    const val MIN_NON_WHITESPACE_CHARS = 25
    const val REQUIRED_CONSECUTIVE_TURNS = 2

    private const val EVER_THOUGHT_PREFIX = "model_ever_thought_"
    private const val WARNING_DISMISSED_PREFIX = "model_thinking_warning_dismissed_"
    private val WHITESPACE = Regex("\\s+")

    fun hasModelEverThought(prefs: SharedPreferences, modelId: String?): Boolean {
        if (modelId.isNullOrBlank()) return false
        return prefs.getBoolean("$EVER_THOUGHT_PREFIX$modelId", false)
    }

    fun isWarningDismissed(prefs: SharedPreferences, modelId: String?): Boolean {
        if (modelId.isNullOrBlank()) return false
        return prefs.getBoolean("$WARNING_DISMISSED_PREFIX$modelId", false)
    }

    fun dismissWarningForModel(prefs: SharedPreferences, modelId: String?) {
        if (modelId.isNullOrBlank()) return
        val key = "$WARNING_DISMISSED_PREFIX$modelId"
        if (!prefs.getBoolean(key, false)) {
            runCatching { prefs.edit().putBoolean(key, true).apply() }
        }
    }

    fun markModelHasThought(prefs: SharedPreferences, modelId: String?) {
        if (modelId.isNullOrBlank()) return
        val key = "$EVER_THOUGHT_PREFIX$modelId"
        if (!prefs.getBoolean(key, false)) {
            runCatching { prefs.edit().putBoolean(key, true).apply() }
        }
    }

    fun isNonTrivialPrompt(
        prompt: String,
        hasAttachments: Boolean = false,
        hasToolRounds: Boolean = false,
    ): Boolean {
        if (hasAttachments || hasToolRounds) return true
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return false
        val wordCount = trimmed.split(WHITESPACE).count { it.isNotEmpty() }
        if (wordCount >= MIN_WORDS) return true
        val nonWhitespaceChars = trimmed.count { !it.isWhitespace() }
        return nonWhitespaceChars >= MIN_NON_WHITESPACE_CHARS
    }

    fun hasThinking(node: MessageNode): Boolean =
        !node.thinkingText.isNullOrBlank() || node.toolRounds.any { it.thinking.isNotBlank() }

    /**
     * Returns true when [modelHasEverThought] is false, [turnThinkingExpected] is true, [aiNode]
     * produced no reasoning, the current turn is non-trivial, and the current conversation branch
     * has reached [REQUIRED_CONSECUTIVE_TURNS] consecutive non-trivial turns with thinking enabled
     * and no reasoning produced.
     */
    fun shouldWarnOnBranch(
        tree: ConversationTree,
        aiNode: MessageNode,
        currentPrompt: String,
        currentHasAttachments: Boolean,
        turnThinkingExpected: Boolean,
        modelHasEverThought: Boolean = false,
        warningDismissed: Boolean = false,
    ): Boolean {
        if (modelHasEverThought || warningDismissed || !turnThinkingExpected || hasThinking(aiNode)) return false
        if (!isNonTrivialPrompt(
                prompt = currentPrompt,
                hasAttachments = currentHasAttachments,
                hasToolRounds = aiNode.toolRounds.isNotEmpty(),
            )
        ) {
            return false
        }

        var consecutiveMissed = 1
        if (consecutiveMissed >= REQUIRED_CONSECUTIVE_TURNS) return true

        var cursorId: String? = aiNode.parentId
        val visited = HashSet<String>().apply { add(aiNode.id) }
        while (cursorId != null && visited.add(cursorId)) {
            val node = tree.nodes[cursorId] ?: break
            cursorId = node.parentId
            if (node.sender != "AI") continue
            if (hasThinking(node)) return false
            if (node.isError || node.text.isBlank()) continue
            if (!node.thinkingExpected) return false

            val userParent = node.parentId?.let { tree.nodes[it] }?.takeIf { it.sender == "USER" }
            val nonTrivial = isNonTrivialPrompt(
                prompt = userParent?.text.orEmpty(),
                hasAttachments = userParent?.attachments?.isNotEmpty() == true,
                hasToolRounds = node.toolRounds.isNotEmpty(),
            )
            if (!nonTrivial) continue

            consecutiveMissed++
            if (consecutiveMissed >= REQUIRED_CONSECUTIVE_TURNS) return true
        }
        return false
    }
}
