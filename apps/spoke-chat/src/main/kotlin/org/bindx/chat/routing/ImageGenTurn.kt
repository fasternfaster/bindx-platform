package org.bindx.chat.routing

/**
 * Current-turn image-generation detection (`IMG-02.3` slash dispatch).
 *
 * Only the composer text for THIS send is considered. A prior `/image` / `/draw`
 * turn must not keep Spoke in image mode or re-kick diffusion on a follow-up.
 */
object ImageGenTurn {
    private val SLASH = Regex("^/(image|draw)\\b", RegexOption.IGNORE_CASE)

    private val LEADING_REQUEST = Regex(
        "^(?:please\\s+)?(?:draw|create\\s+an\\s+image)\\b" +
            "(?:\\s+(?:me|us))?(?:\\s+of)?" +
            "(?:\\s+(?:an\\s+image|a\\s+picture)\\s+of)?" +
            "\\s*[,:!?.\\-]?\\s*",
        RegexOption.IGNORE_CASE,
    )

    fun isSlashCommand(prompt: String): Boolean {
        val t = prompt.trim()
        if (t.isEmpty()) return false
        val head = t.split(Regex("\\s+"), limit = 2).first()
        return head.equals("/image", ignoreCase = true) || head.equals("/draw", ignoreCase = true)
    }

    /** Strip a leading /image or /draw from historical user text used as LLM context. */
    fun stripSlashPrefix(text: String): String = SLASH.replace(text.trim(), "").trim()

    /**
     * The image model receives the picture. A leading "draw" or "create an image" is the request.
     */
    fun imageDescription(text: String): String {
        var picture = text.trim()
        repeat(3) {
            val next = LEADING_REQUEST.replaceFirst(picture, "").trim()
            if (next == picture) return picture
            picture = next
        }
        return picture
    }
}
