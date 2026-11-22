package org.bindx.runtime.engine

/**
 * Llama reads a system role only when the prompt starts with "System: " and a blank line.
 * LiteRT gets the system text on its own; this join is for engines that take one string.
 */
object EnginePrompt {
    private val BLANK_LINE = Regex("""\r?\n[ \t]*\r?\n+""")

    internal fun flattenSystem(system: String): String = system.trim().replace(BLANK_LINE, "\n")

    fun join(prompt: String, system: String?): String {
        val sys = system?.let(::flattenSystem).orEmpty()
        if (sys.isEmpty()) return prompt
        if (prompt.startsWith("System: ")) {
            val sep = prompt.indexOf("\n\n")
            if (sep != -1) {
                val existingSys = prompt.substring(8, sep).trim()
                if (existingSys != sys) {
                    val remaining = prompt.substring(sep + 2)
                    return "System: $sys\n\n$remaining"
                }
            }
            return prompt
        }
        return "System: $sys\n\n$prompt"
    }
}
