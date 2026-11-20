package org.bindx.chat.viewmodel

/**
 * Auto-feedback for Mermaid blocks that fail to render (`SPOKE-02.13`): the render error is sent back
 * to the model as a follow-up user turn, at most [MAX_ATTEMPTS] times in a row.
 */
object MermaidRepair {
    const val MAX_ATTEMPTS = 3
    const val PREFIX = "[Auto] The mermaid diagram in your previous reply failed to render."

    fun prompt(error: String): String =
        "$PREFIX\nError: ${error.trim().take(400)}\n" +
            "Reply with the corrected diagram only, in a single ```mermaid code block."

    /** Number of consecutive auto-repair user turns at the end of the active thread. */
    fun attemptsSoFar(userTextsOldestFirst: List<String>): Int =
        userTextsOldestFirst.asReversed().takeWhile { it.startsWith(PREFIX) }.size

    fun canRetry(userTextsOldestFirst: List<String>): Boolean = attemptsSoFar(userTextsOldestFirst) < MAX_ATTEMPTS
}
