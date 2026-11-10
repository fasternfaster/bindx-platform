package org.bindx.manager.ui.readme

import java.net.URLDecoder

/**
 * Turns a Hugging Face model-card README into the markdown subset
 * [org.bindx.runtime.common.ui.markdown.CommonMarkdownRenderer] draws.
 *
 * Cards mix markdown with HTML (`<div>`, `<img>`, `<a>`, tables, `<br>`).
 * Fenced and inline code is left unchanged. Layout tags are unwrapped.
 * Images become their own `![alt](url)` lines so the renderer can load them.
 * Relative Hub paths resolve against `https://huggingface.co/{repo}/`.
 */
object ReadmeHtml {
    fun toMarkdown(source: String, repoId: String): String {
        if (source.isEmpty()) return source
        val needsWork = source.contains('<') || source.contains('&') || source.contains("](") || source.contains("![")
        if (!needsWork) return source

        val mask = CodeMask()
        var text = mask.protect(source)
        text = COMMENT.replace(text, "")
        text = SCRIPT_OR_STYLE.replace(text, "")
        text = SVG_BLOCK.replace(text, "")
        text = SOURCE_TAG.replace(text, "")
        text = PICTURE_TAG.replace(text, "\n")
        text = convertPres(text)
        text = mask.protect(text)
        text = convertTables(text, repoId)
        text = convertHeadings(text)
        text = convertEmphasis(text)
        text = convertDetails(text)
        text = convertLists(text)
        text = convertMedia(text)
        text = convertHtmlImages(text)
        text = convertAnchors(text, repoId)
        text = convertBreaks(text)
        text = INLINE_TAG.replace(text, "")
        text = BLOCK_TAG.replace(text, "\n")
        text = hoistImages(text, repoId)
        text = rewriteLinks(text, repoId)
        text = decodeEntities(text)
        return mask.restore(tidy(text))
    }

    /** URL the image loader should GET. Shields badges are SVG unless the path ends in a bitmap type. */
    fun imageFetchUrl(url: String): String {
        var fetch = url.trim()
        if (fetch.startsWith("http://huggingface.co/") || fetch.startsWith("https://huggingface.co/")) {
            fetch = fetch.replaceFirst("/blob/", "/resolve/")
        }
        val host = fetch.substringAfter("://").substringBefore("/")
        if (host == "img.shields.io" || host.endsWith(".shields.io")) {
            val query = fetch.substringAfter("?", "")
            val path = fetch.substringBefore("?")
            val lower = path.substringAfterLast("/").lowercase()
            val bitmap = lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                lower.endsWith(".webp") || lower.endsWith(".gif")
            if (!bitmap) {
                val pngPath = if (path.endsWith(".svg", ignoreCase = true)) {
                    path.dropLast(4) + ".png"
                } else {
                    "$path.png"
                }
                fetch = if (query.isEmpty()) pngPath else "$pngPath?$query"
            }
        }
        return fetch
    }

    private fun convertPres(text: String): String {
        return PRE_BLOCK.replace(text) { match ->
            val preAttrs = match.groupValues[1]
            val codeAttrs = match.groupValues[2]
            val body = match.groupValues[3]
                .replace(Regex("""</code>\s*$""", RegexOption.IGNORE_CASE), "")
            val decoded = decodeEntities(body).trim('\n')
            if (decoded.isBlank()) {
                ""
            } else {
                val lang = languageOf(codeAttrs).ifBlank { languageOf(preAttrs) }
                "\n```$lang\n$decoded\n```\n"
            }
        }
    }

    private fun languageOf(attrs: String): String {
        if (attrs.isBlank()) return ""
        val cls = attr(attrs, "class").orEmpty()
        return Regex("""language-([A-Za-z0-9_+-]+)""").find(cls)?.groupValues?.get(1).orEmpty()
    }

    private fun convertTables(text: String, repoId: String): String {
        return TABLE.replace(text) { match ->
            val inner = match.groupValues[1]
            val caption = CAPTION.find(inner)?.groupValues?.get(1).orEmpty()
            val body = if (caption.isEmpty()) inner else CAPTION.replace(inner, "")
            val rows = TR.findAll(body).map { row ->
                CELL.findAll(row.groupValues[1]).map { cell ->
                    cellText(cell.groupValues[1], repoId)
                }.toList()
            }.filter { it.isNotEmpty() }.toList()
            if (rows.isEmpty()) {
                return@replace if (caption.isBlank()) "" else "\n${inlineBits(caption, repoId)}\n"
            }
            val width = rows.maxOf { it.size }
            fun line(cells: List<String>): String {
                return "| " + (0 until width).joinToString(" | ") { index ->
                    cells.getOrElse(index) { "" }
                } + " |"
            }
            val header = line(rows.first())
            val separator = "| " + (0 until width).joinToString(" | ") { "---" } + " |"
            val rest = rows.drop(1).joinToString("\n") { line(it) }
            val cap = inlineBits(caption, repoId).trim()
            val capLine = if (cap.isBlank()) "" else "**$cap**\n\n"
            "\n$capLine$header\n$separator\n$rest\n"
        }
    }

    private fun cellText(raw: String, repoId: String): String {
        return inlineBits(raw, repoId)
            .replace("|", "\\|")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    /** Inline tags inside a table cell or caption. Images become links so the row stays one line. */
    private fun inlineBits(raw: String, repoId: String): String {
        var text = convertEmphasis(raw)
        text = convertHtmlImages(text)
        text = text.replace(IMAGE_TOKEN) { match ->
            val src = match.groupValues[2]
            val alt = altText(match.groupValues[1], src)
            val url = resolve(src, repoId, forImage = false)
            "[$alt]($url)"
        }
        text = convertAnchors(text, repoId)
        text = BR.replace(text, " ")
        text = INLINE_TAG.replace(text, "")
        text = BLOCK_TAG.replace(text, " ")
        return decodeEntities(text)
    }

    private fun convertHeadings(text: String): String {
        var result = text
        for (level in 6 downTo 1) {
            val pattern = Regex("""<h$level\b[^>]*>([\s\S]*?)</h$level>""", RegexOption.IGNORE_CASE)
            result = pattern.replace(result) { match ->
                val inner = match.groupValues[1].replace(Regex("""\s+"""), " ").trim()
                "\n${"#".repeat(level)} $inner\n"
            }
        }
        return result
    }

    private fun convertEmphasis(text: String): String {
        var result = text
        result = pairedTag(result, "strong|b") { "**${it.trim()}**" }
        result = pairedTag(result, "em|i") { "*${it.trim()}*" }
        result = pairedTag(result, "code|kbd") { inlineCode(it) }
        result = pairedTag(result, "del|strike") { it.trim() }
        return result
    }

    private fun inlineCode(body: String): String {
        val trimmed = body.trim()
        if (trimmed.contains('\n')) {
            return "\n```\n${trimmed.trim('\n')}\n```\n"
        }
        val fence = if (trimmed.contains('`')) "``" else "`"
        return "$fence$trimmed$fence"
    }

    private fun pairedTag(text: String, names: String, format: (String) -> String): String {
        val pattern = Regex("""<($names)\b[^>]*>([\s\S]*?)</\1>""", RegexOption.IGNORE_CASE)
        return pattern.replace(text) { match -> format(match.groupValues[2]) }
    }

    private fun convertDetails(text: String): String {
        return DETAILS.replace(text) { match ->
            val body = match.groupValues[1]
            val summary = SUMMARY.find(body)
            val title = summary?.groupValues?.get(1)?.trim().orEmpty()
            val rest = if (summary == null) body else body.removeRange(summary.range)
            val head = if (title.isBlank()) "" else "**${title.replace("*", "")}**\n\n"
            "\n$head${rest.trim()}\n"
        }
    }

    private fun convertLists(text: String): String {
        val items = LI.replace(text) { match ->
            val inner = match.groupValues[1]
                .replace(Regex("""</?p\b[^>]*>""", RegexOption.IGNORE_CASE), " ")
                .replace(BR, " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            "\n- $inner"
        }
        return LIST_TAG.replace(items, "\n")
    }

    private fun convertMedia(text: String): String {
        val opened = MEDIA_OPEN.replace(text) { match ->
            val kind = match.groupValues[1].lowercase()
            val src = attr(match.groupValues[2], "src")
            if (src.isNullOrBlank()) "" else "\n[$kind]($src)\n"
        }
        return MEDIA_CLOSE.replace(opened, "")
    }

    private fun convertHtmlImages(text: String): String {
        val unwrapped = MD_WRAPPED_IMG.replace(text) { match -> imageMarkdown(match.groupValues[1]) }
        return IMG_TAG.replace(unwrapped) { match -> imageMarkdown(match.groupValues[1]) }
    }

    private fun imageMarkdown(attrs: String): String {
        val src = attr(attrs, "src") ?: attr(attrs, "data-src") ?: return ""
        if (src.isBlank()) return ""
        return "\n![${altText(attr(attrs, "alt"), src)}]($src)\n"
    }

    private fun convertAnchors(text: String, repoId: String): String {
        return ANCHOR.replace(text) { match ->
            val href = attr(match.groupValues[1], "href").orEmpty()
            val inner = match.groupValues[2].trim()
            if (inner.isEmpty()) return@replace ""
            val onlyImages = inner.lines().all { line ->
                val trimmed = line.trim()
                trimmed.isEmpty() || IMAGE_LINE.matches(trimmed)
            }
            if (onlyImages) return@replace "\n$inner\n"
            val label = inner.replace(Regex("""\s+"""), " ").replace("[", "").replace("]", "")
            if (href.isBlank()) label else "[$label](${resolve(href, repoId, forImage = false)})"
        }
    }

    private fun convertBreaks(text: String): String {
        return text.lines().joinToString("\n") { line ->
            val broken = if (line.trimStart().startsWith("|")) {
                BR.replace(line, " ")
            } else {
                BR.replace(line, "\n")
            }
            HR.replace(broken, "\n---\n")
        }
    }

    private fun hoistImages(text: String, repoId: String): String {
        return text.lines().joinToString("\n") { line ->
            if (line.trimStart().startsWith("|")) {
                IMAGE_TOKEN.replace(line) { match ->
                    val src = match.groupValues[2]
                    val alt = altText(match.groupValues[1], src)
                    "[$alt](${resolve(src, repoId, forImage = true)})"
                }
            } else {
                hoistLineImages(line, repoId)
            }
        }
    }

    /** Pull each image onto its own line and drop the spaces that sat against the tag. */
    private fun hoistLineImages(line: String, repoId: String): String {
        if (!line.contains("![")) return line
        val parts = mutableListOf<String>()
        var last = 0
        for (match in IMAGE_TOKEN.findAll(line)) {
            val before = line.substring(last, match.range.first).trim()
            if (before.isNotEmpty()) parts += before
            val src = match.groupValues[2]
            val alt = altText(match.groupValues[1], src)
            parts += "![${alt}](${resolve(src, repoId, forImage = true)})"
            last = match.range.last + 1
        }
        val after = line.substring(last).trim()
        if (after.isNotEmpty()) parts += after
        return parts.joinToString("\n")
    }

    private fun rewriteLinks(text: String, repoId: String): String {
        return MD_LINK.replace(text) { match ->
            val label = match.groupValues[1]
            val href = resolve(match.groupValues[2], repoId, forImage = false)
            "[$label]($href)"
        }
    }

    private fun resolve(url: String, repoId: String, forImage: Boolean): String {
        val trimmed = decodeEntities(url.trim())
        if (trimmed.isEmpty()) return trimmed
        if (trimmed.startsWith("data:", ignoreCase = true)) return markdownUrl(trimmed)
        if (trimmed.startsWith("mailto:", ignoreCase = true) || trimmed.startsWith("#")) return trimmed
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return markdownUrl(trimmed)
        if (trimmed.startsWith("//")) return markdownUrl("https:$trimmed")
        if (repoId.isBlank()) return markdownUrl(trimmed)
        val repo = repoId.trim().trim('/')
        if (trimmed.startsWith("/")) return markdownUrl("https://huggingface.co$trimmed")
        val path = trimmed.removePrefix("./")
        val kind = if (forImage) "resolve" else "blob"
        return markdownUrl("https://huggingface.co/$repo/$kind/main/$path")
    }

    private fun markdownUrl(url: String): String {
        return url.replace(" ", "%20").replace("(", "%28").replace(")", "%29")
    }

    private fun altText(raw: String?, src: String): String {
        val cleaned = raw.orEmpty()
            .replace(Regex("""[<>\[\]()\r\n]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (cleaned.isNotEmpty()) return cleaned
        val name = src.substringBefore('?').substringBefore('#').substringAfterLast('/').substringBeforeLast('.')
        val decoded = try {
            URLDecoder.decode(name, Charsets.UTF_8.name())
        } catch (_: Exception) {
            name
        }
        val pretty = decoded.replace('_', ' ').replace('-', ' ').trim()
        return pretty.ifBlank { "image" }
    }

    private fun attr(attrs: String, name: String): String? {
        val match = Regex(
            """(?i)(?:^|\s)${Regex.escape(name)}\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""",
        ).find(attrs) ?: return null
        val value = match.groups[1]?.value ?: match.groups[2]?.value ?: match.groups[3]?.value ?: return null
        return decodeEntities(value)
    }

    private fun decodeEntities(text: String): String {
        if (!text.contains('&')) return text
        return ENTITY.replace(text) { match ->
            val body = match.groupValues[1]
            when {
                body.startsWith("#x") || body.startsWith("#X") -> body.drop(2).toIntOrNull(16)?.toChar()?.toString() ?: match.value
                body.startsWith("#") -> body.drop(1).toIntOrNull()?.toChar()?.toString() ?: match.value
                else -> NAMED_ENTITIES[body.lowercase()] ?: match.value
            }
        }
    }

    private fun tidy(text: String): String {
        return text
            .replace("\r\n", "\n")
            .replace(Regex("""[ \t]+\n"""), "\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    private class CodeMask {
        private val slots = mutableListOf<String>()

        fun protect(text: String): String {
            val out = StringBuilder()
            var index = 0
            while (index < text.length) {
                if (text.startsWith("```", index)) {
                    val end = text.indexOf("```", index + 3)
                    val close = if (end < 0) text.length else end + 3
                    out.append(slot(text.substring(index, close)))
                    index = close
                } else if (text[index] == '`') {
                    val end = text.indexOf('`', index + 1)
                    val spansLine = end < 0 || text.substring(index + 1, end).contains('\n')
                    if (spansLine) {
                        out.append(text[index])
                        index++
                    } else {
                        out.append(slot(text.substring(index, end + 1)))
                        index = end + 1
                    }
                } else {
                    out.append(text[index])
                    index++
                }
            }
            return out.toString()
        }

        fun restore(text: String): String {
            var result = text
            for (index in slots.indices.reversed()) {
                result = result.replace("\u0000R$index\u0000", slots[index])
            }
            return result
        }

        private fun slot(chunk: String): String {
            val id = slots.size
            slots += chunk
            return "\u0000R$id\u0000"
        }
    }

    private val NAMED_ENTITIES = mapOf(
        "nbsp" to " ",
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "mdash" to "\u2014",
        "ndash" to "\u2013",
        "hellip" to "\u2026",
        "copy" to "\u00A9",
        "reg" to "\u00AE",
        "middot" to "\u00B7",
    )

    private val ENTITY = Regex("""&(#x[0-9a-fA-F]+|#\d+|[A-Za-z][A-Za-z0-9]+);""")
    private val COMMENT = Regex("""<!--[\s\S]*?-->""")
    private val SCRIPT_OR_STYLE = Regex("""<(script|style)\b[^>]*>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE)
    private val SVG_BLOCK = Regex("""<svg\b[\s\S]*?</svg>""", RegexOption.IGNORE_CASE)
    private val SOURCE_TAG = Regex("""<source\b[^>]*/?>""", RegexOption.IGNORE_CASE)
    private val PICTURE_TAG = Regex("""</?picture\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val PRE_BLOCK = Regex(
        """<pre\b([^>]*)>\s*(?:<code\b([^>]*)>)?([\s\S]*?)</pre>""",
        RegexOption.IGNORE_CASE,
    )
    private val TABLE = Regex("""<table\b[^>]*>([\s\S]*?)</table>""", RegexOption.IGNORE_CASE)
    private val CAPTION = Regex("""<caption\b[^>]*>([\s\S]*?)</caption>""", RegexOption.IGNORE_CASE)
    private val TR = Regex("""<tr\b[^>]*>([\s\S]*?)</tr>""", RegexOption.IGNORE_CASE)
    private val CELL = Regex("""<t[hd]\b[^>]*>([\s\S]*?)</t[hd]>""", RegexOption.IGNORE_CASE)
    private val DETAILS = Regex("""<details\b[^>]*>([\s\S]*?)</details>""", RegexOption.IGNORE_CASE)
    private val SUMMARY = Regex("""<summary\b[^>]*>([\s\S]*?)</summary>""", RegexOption.IGNORE_CASE)
    private val LI = Regex("""<li\b[^>]*>([\s\S]*?)</li>""", RegexOption.IGNORE_CASE)
    private val LIST_TAG = Regex("""</?(?:ul|ol)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val MEDIA_OPEN = Regex("""<(video|audio|iframe|embed)\b([^>]*)/?>""", RegexOption.IGNORE_CASE)
    private val MEDIA_CLOSE = Regex("""</(?:video|audio|iframe|embed)>""", RegexOption.IGNORE_CASE)
    private val MD_WRAPPED_IMG = Regex(
        """\[\s*<img\b([^>]*?)\s*/?>\s*\]\([^)\n]*\)""",
        RegexOption.IGNORE_CASE,
    )
    private val IMG_TAG = Regex("""<img\b([^>]*?)\s*/?>""", RegexOption.IGNORE_CASE)
    private val ANCHOR = Regex("""<a\b([^>]*)>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
    private val BR = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val HR = Regex("""<hr\s*/?>""", RegexOption.IGNORE_CASE)
    private val INLINE_TAG = Regex(
        """</?(?:span|font|small|u|mark)\b[^>]*>""",
        RegexOption.IGNORE_CASE,
    )
    private val BLOCK_TAG = Regex(
        """</?(?:div|center|section|article|header|footer|main|nav|figure|figcaption|p|picture|tbody|thead|tfoot|colgroup|col|details|summary|blockquote)\b[^>]*>""",
        RegexOption.IGNORE_CASE,
    )
    private val IMAGE_TOKEN = Regex("""!\[([^\]\n]*)\]\(([^)\n]+)\)""")
    private val IMAGE_LINE = Regex("""!\[[^\]\n]*\]\([^)\n]+\)""")
    private val MD_LINK = Regex("""(?<!!)\[([^\]\n]+)\]\(([^)\n]+)\)""")
}
