package org.bindx.chat.routing

import org.bindx.core.ImageGenerationParams

/**
 * Current-turn image-generation detection (`IMG-02.3` slash dispatch).
 *
 * Only the composer text for THIS send is considered. A prior `/image` / `/draw`
 * turn must not keep Spoke in image mode or re-kick diffusion on a follow-up.
 */
object ImageGenTurn {
    data class ParsedImageCommand(
        val prompt: String,
        val params: ImageGenerationParams? = null,
        val width: Int? = null,
        val height: Int? = null,
        val numOutputs: Int? = null,
        val initImageUri: String? = null,
        val showHelp: Boolean = false,
    )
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

    /**
     * Parses `/image` or `/draw` inline flags (`IMG-02.3.1`), returning the cleaned prompt and
     * any [ImageGenerationParams] overrides. Unspecified flags fall back to Hub defaults.
     */
    fun parseSlashCommand(raw: String): ParsedImageCommand {
        val body = stripSlashPrefix(raw)
        if (body.isEmpty()) return ParsedImageCommand(prompt = "")

        val tokens = tokenizeArgs(body)
        val promptTokens = mutableListOf<String>()
        var steps = 0
        var cfgScale = 0f
        var seed = 0L
        var negativePrompt: String? = null
        var strength = 0f
        var width: Int? = null
        var height: Int? = null
        var numOutputs: Int? = null
        var initImageUri: String? = null
        var showHelp = false

        var i = 0
        while (i < tokens.size) {
            val tok = tokens[i]
            val lower = tok.lowercase()
            fun nextVal(): String? = if (i + 1 < tokens.size) tokens[i + 1] else null

            when (lower) {
                "--help", "-h" -> {
                    showHelp = true
                    i++
                }
                "--steps", "-s" -> {
                    val v = nextVal()?.toIntOrNull()?.takeIf { it > 0 }
                    if (v != null) {
                        steps = v
                        i += 2
                    } else {
                        promptTokens.add(tok)
                        i++
                    }
                }
                "--cfg", "-c" -> {
                    val v = nextVal()?.toFloatOrNull()?.takeIf { it > 0f }
                    if (v != null) {
                        cfgScale = v
                        i += 2
                    } else {
                        promptTokens.add(tok)
                        i++
                    }
                }
                "--seed" -> {
                    val v = nextVal()?.toLongOrNull()?.takeIf { it > 0L }
                    if (v != null) {
                        seed = v
                        i += 2
                    } else {
                        promptTokens.add(tok)
                        i++
                    }
                }
                "--neg", "--negative", "-n" -> {
                    val v = nextVal()?.trim()?.takeIf { it.isNotEmpty() }
                    if (v != null) {
                        negativePrompt = v
                        i += 2
                    } else {
                        promptTokens.add(tok)
                        i++
                    }
                }
                "--strength" -> {
                    val v = nextVal()?.toFloatOrNull()?.takeIf { it > 0f && it <= 1f }
                    if (v != null) {
                        strength = v
                        i += 2
                    } else {
                        promptTokens.add(tok)
                        i++
                    }
                }
                "--width" -> {
                    val v = nextVal()?.toIntOrNull()?.takeIf { it > 0 }
                    if (v != null) {
                        width = v
                        i += 2
                    } else {
                        promptTokens.add(tok)
                        i++
                    }
                }
                "--height" -> {
                    val v = nextVal()?.toIntOrNull()?.takeIf { it > 0 }
                    if (v != null) {
                        height = v
                        i += 2
                    } else {
                        promptTokens.add(tok)
                        i++
                    }
                }
                "--n" -> {
                    val v = nextVal()?.toIntOrNull()?.takeIf { it > 0 }
                    if (v != null) {
                        numOutputs = v
                        i += 2
                    } else {
                        promptTokens.add(tok)
                        i++
                    }
                }
                "--init" -> {
                    val v = nextVal()?.trim()?.takeIf { it.isNotEmpty() }
                    if (v != null) {
                        initImageUri = v
                        i += 2
                    } else {
                        promptTokens.add(tok)
                        i++
                    }
                }
                else -> {
                    promptTokens.add(tok)
                    i++
                }
            }
        }

        val hasParams = steps > 0 || cfgScale > 0f || seed > 0L || negativePrompt != null || strength > 0f
        val params = if (hasParams) {
            ImageGenerationParams(
                steps = steps,
                cfgScale = cfgScale,
                seed = seed,
                negativePrompt = negativePrompt,
                strength = strength,
            )
        } else {
            null
        }
        return ParsedImageCommand(
            prompt = imageDescription(promptTokens.joinToString(" ")),
            params = params,
            width = width,
            height = height,
            numOutputs = numOutputs,
            initImageUri = initImageUri,
            showHelp = showHelp,
        )
    }

    fun mergeParams(
        draft: ImageGenerationParams?,
        inline: ImageGenerationParams?,
    ): ImageGenerationParams? {
        if (draft == null) return inline
        if (inline == null) return draft
        return ImageGenerationParams(
            steps = if (inline.steps > 0) inline.steps else draft.steps,
            cfgScale = if (inline.cfgScale > 0f) inline.cfgScale else draft.cfgScale,
            seed = if (inline.seed > 0L) inline.seed else draft.seed,
            negativePrompt = inline.negativePrompt?.takeIf { it.isNotBlank() } ?: draft.negativePrompt,
            inspectAllSteps = inline.inspectAllSteps || draft.inspectAllSteps,
            seedRandom = inline.seedRandom || draft.seedRandom,
            strength = if (inline.strength > 0f) inline.strength else draft.strength,
        )
    }

    private fun tokenizeArgs(text: String): List<String> {
        val out = mutableListOf<String>()
        val buf = StringBuilder()
        var quote: Char? = null
        for (ch in text) {
            when {
                quote != null -> {
                    if (ch == quote) {
                        quote = null
                    } else {
                        buf.append(ch)
                    }
                }
                ch == '"' || ch == '\'' -> quote = ch
                ch.isWhitespace() -> {
                    if (buf.isNotEmpty()) {
                        out.add(buf.toString())
                        buf.clear()
                    }
                }
                else -> buf.append(ch)
            }
        }
        if (buf.isNotEmpty()) out.add(buf.toString())
        return out
    }
}
