package org.bindx.chat.viewmodel

internal const val GENERATION_STOPPED_MARK = "(Generation stopped)"

/**
 * A user stop keeps the partial answer and appends [GENERATION_STOPPED_MARK].
 * A blank answer is the mark alone. Calling this twice does not stack the mark.
 */
internal fun textAfterUserStop(answer: String): String {
    val body = answer.trim().removeSuffix(GENERATION_STOPPED_MARK).trim()
    if (body.isEmpty()) return GENERATION_STOPPED_MARK
    return body + "\n\n" + GENERATION_STOPPED_MARK
}
