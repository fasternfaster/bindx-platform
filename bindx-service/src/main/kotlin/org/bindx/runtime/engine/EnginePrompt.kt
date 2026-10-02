package org.bindx.runtime.engine

/**
 * Llama reads a system role only when the prompt starts with "System: " and a blank line.
 * LiteRT gets the system text on its own; this join is for engines that take one string.
 */
object EnginePrompt {
    fun join(prompt: String, system: String?): String {
        val sys = system?.trim().orEmpty()
        if (sys.isEmpty()) return prompt
        if (prompt.startsWith("System: ")) return prompt
        return "System: $sys\n\n$prompt"
    }
}
