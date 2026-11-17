package org.bindx.chat.viewmodel.coordinators

import android.content.SharedPreferences

class PromptCoordinator(
    private val prefs: SharedPreferences,
    private val voiceOverlayProvider: () -> Boolean,
) {
    companion object {
        const val INCLUDE_TIME = "include_time"

        fun includeTime(prefs: SharedPreferences): Boolean = prefs.getBoolean(INCLUDE_TIME, true)

        const val VOICE_MODE_SYSTEM_HINT: String =
            "You are in a live voice conversation. Reply in 1-3 short spoken sentences and stop. " +
                "Natural spoken prose only — no markdown, lists, code, or role labels like Assistant:."

        private val THINK_PROMPT_LINE: Regex =
            Regex(
                """(?i).*\b(think(?:ing)?\s*tags?|reasoning\s*tags?|chain[- ]of[- ]thought|<\s*/?\s*think|<\s*/?\s*redacted_reasoning|show\s+your\s+(?:work|reasoning)|private\s+reasoning)\b.*""",
            )
    }

    var customSystemPrompt: String = prefs.getString("system_prompt", "") ?: ""
        private set

    fun updateCustomSystemPrompt(prompt: String) {
        customSystemPrompt = prompt
        prefs.edit().putString("system_prompt", prompt).apply()
    }

    fun stripThinkRelatedPromptLines(prompt: String): String {
        if (prompt.isBlank()) return ""
        return prompt
            .lineSequence()
            .filterNot { THINK_PROMPT_LINE.matches(it.trim()) || it.contains("<think", ignoreCase = true) }
            .joinToString("\n")
            .trim()
    }

    fun effectiveSystemPromptForRequest(): String {
        if (!voiceOverlayProvider()) {
            val custom: String = customSystemPrompt.trim()
            return if (custom.isNotBlank()) custom else "You are a helpful, concise AI assistant."
        }
        val cleaned: String = stripThinkRelatedPromptLines(customSystemPrompt)
        return if (cleaned.isBlank()) {
            VOICE_MODE_SYSTEM_HINT
        } else {
            "$cleaned\n\n$VOICE_MODE_SYSTEM_HINT"
        }
    }
}
