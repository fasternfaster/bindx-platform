package org.bindx.chat.ui.components

/**
 * Formats chat bubble text for plain-text copy vs. formatted Markdown copy (`SPOKE-01.2.5`).
 */
internal object MarkdownCopyFormatter {
    private val FENCE_LINE = Regex("""^\s*```.*$""")
    private val HEADING_PREFIX = Regex("""^\s{0,3}#{1,6}\s+""")
    private val BLOCKQUOTE_PREFIX = Regex("""^\s*>\s?""")
    private val HR_LINE = Regex("""^\s*(?:[-*_]\s*){3,}$""")
    private val IMAGE_SYNTAX = Regex("""!\[([^\]]*)]\([^)]+\)""")
    private val LINK_SYNTAX = Regex("""\[([^\]]+)]\(([^)]+)\)""")
    private val INLINE_CODE = Regex("""`([^`]+)`""")
    private val BOLD_STAR = Regex("""\*\*([^*]+)\*\*""")
    private val BOLD_UNDER = Regex("""__([^_]+)__""")
    private val ITALIC_STAR = Regex("""(?<!\*)\*([^*]+)\*(?!\*)""")
    private val ITALIC_UNDER = Regex("""(?<!_)_([^_]+)_(?!_)""")
    private val STRIKE = Regex("""~~([^~]+)~~""")

    fun toFormattedMarkdown(raw: String): String =
        raw.replace("\r\n", "\n").trim()

    fun toPlainText(raw: String): String {
        val normalized = raw.replace("\r\n", "\n").trim()
        if (normalized.isEmpty()) return ""
        val out = ArrayList<String>()
        var inCodeBlock = false
        for (line in normalized.lines()) {
            if (FENCE_LINE.matches(line)) {
                inCodeBlock = !inCodeBlock
                continue
            }
            if (inCodeBlock) {
                out.add(line)
                continue
            }
            if (HR_LINE.matches(line)) continue
            var cleaned = line
            cleaned = HEADING_PREFIX.replace(cleaned, "")
            cleaned = BLOCKQUOTE_PREFIX.replace(cleaned, "")
            cleaned = IMAGE_SYNTAX.replace(cleaned) { it.groupValues[1] }
            cleaned = LINK_SYNTAX.replace(cleaned) { m ->
                m.groupValues[1].ifBlank { m.groupValues[2] }
            }
            cleaned = INLINE_CODE.replace(cleaned) { it.groupValues[1] }
            cleaned = BOLD_STAR.replace(cleaned) { it.groupValues[1] }
            cleaned = BOLD_UNDER.replace(cleaned) { it.groupValues[1] }
            cleaned = ITALIC_STAR.replace(cleaned) { it.groupValues[1] }
            cleaned = ITALIC_UNDER.replace(cleaned) { it.groupValues[1] }
            cleaned = STRIKE.replace(cleaned) { it.groupValues[1] }
            out.add(cleaned)
        }
        return out.joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }
}
