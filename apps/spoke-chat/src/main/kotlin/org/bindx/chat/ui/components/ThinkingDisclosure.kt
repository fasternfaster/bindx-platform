package org.bindx.chat.ui.components

/**
 * Whether a thought starts open. The Chat setting chooses that.
 * A tap flips this block. The answer arriving does not.
 */
internal data class ThinkingDisclosure(
    val expanded: Boolean = false,
) {
    fun toggle(): ThinkingDisclosure = copy(expanded = !expanded)
}

private const val GENERATION_STOPPED_MARK = "(Generation stopped)"

/** A real answer collapses nothing by itself. The stop line alone is not an answer. */
internal fun answerHidesThinking(answer: String): Boolean {
    val body = answer.trim()
    return body.isNotEmpty() && !body.equals(GENERATION_STOPPED_MARK, ignoreCase = true)
}

internal fun initialThinkingDisclosure(expandByDefault: Boolean): ThinkingDisclosure =
    ThinkingDisclosure(expanded = expandByDefault)

/**
 * Drops a leading heading line that repeats [heading], including a markdown or
 * emoji wrapper and a parenthetical subtitle. A same-line `Heading:` prefix is
 * removed and the rest of that line is kept. Any other sentence is left as-is.
 */
internal fun hideRepeatedDisclosureHeading(body: String, heading: String): String {
    if (body.isBlank() || heading.isBlank()) return body
    val text = body.replace("\r\n", "\n").replace('\r', '\n')
    val breakAt = text.indexOf('\n')
    val first = if (breakAt < 0) text else text.substring(0, breakAt)
    val rest = if (breakAt < 0) "" else text.substring(breakAt + 1)
    val kept = stripLeadingHeading(first, heading) ?: return body
    if (kept.isEmpty()) return rest.trimStart('\n')
    return if (rest.isEmpty()) kept else "$kept\n$rest"
}

private fun stripLeadingHeading(line: String, heading: String): String? {
    val start = line.trim()
    var i = 0
    while (i < start.length && !start[i].isLetterOrDigit()) i++
    val core = start.substring(i)
    if (!core.startsWith(heading, ignoreCase = true)) return null
    val boundary = core.getOrNull(heading.length)
    if (boundary != null && boundary.isLetterOrDigit()) return null
    val after = core.substring(heading.length)
    val afterNoMd = after.trim { it == '*' || it == '_' || it == '`' || it == '#' || it.isWhitespace() }
    if (afterNoMd.isEmpty()) return ""
    if (afterNoMd.startsWith("(")) {
        val close = afterNoMd.indexOf(')')
        if (close >= 0 && afterNoMd.substring(close + 1).all { !it.isLetterOrDigit() }) return ""
    }
    val sep = after.trimStart { it == '*' || it == '_' || it == '`' || it == '#' || it.isWhitespace() }
    if (sep.startsWith(":") || sep.startsWith("-") || sep.startsWith("–") || sep.startsWith("—")) {
        return sep.substring(1).trimStart { it == '*' || it == '_' || it == '`' || it == '#' || it.isWhitespace() }
    }
    return null
}
