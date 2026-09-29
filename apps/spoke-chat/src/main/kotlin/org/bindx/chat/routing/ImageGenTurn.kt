package org.bindx.chat.routing

/**
 * Current-turn image-generation detection (`SPOKE-07.3` slash dispatch).
 *
 * Only the composer text for THIS send is considered. A prior `/image` / `/draw`
 * turn must not keep Spoke in image mode or re-kick diffusion on a follow-up.
 */
object ImageGenTurn {
    private val SLASH = Regex("^/(image|draw)\\b", RegexOption.IGNORE_CASE)

    fun isSlashCommand(prompt: String): Boolean {
        val t = prompt.trim()
        if (t.isEmpty()) return false
        val head = t.split(Regex("\\s+"), limit = 2).first()
        return head.equals("/image", ignoreCase = true) || head.equals("/draw", ignoreCase = true)
    }

    /** Strip a leading /image or /draw from historical user text used as LLM context. */
    fun stripSlashPrefix(text: String): String {
        return SLASH.replace(text.trim(), "").trim()
    }
}
