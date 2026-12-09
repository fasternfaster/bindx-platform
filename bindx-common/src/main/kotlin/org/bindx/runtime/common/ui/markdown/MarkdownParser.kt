package org.bindx.runtime.common.ui.markdown

sealed class MarkdownBlock {
    data class Header(val level: Int, val text: String) : MarkdownBlock()
    data class CodeBlock(val language: String, val code: String, val isClosed: Boolean = true) : MarkdownBlock()
    data class ImageBlock(val alt: String, val url: String) : MarkdownBlock()
    data class BulletItem(val bullet: String, val text: String, val indentLevel: Int = 0) : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
    data class Table(val header: List<String>, val rows: List<List<String>>) : MarkdownBlock()
    data class MathBlock(val formula: String) : MarkdownBlock()
    data class Blockquote(val lines: List<String>, val depth: Int = 1) : MarkdownBlock()
    data object HorizontalRule : MarkdownBlock()
    data class TaskItem(val checked: Boolean, val text: String, val indentLevel: Int = 0) : MarkdownBlock()
}

object MarkdownParser {
    private val tableSeparatorRegex = Regex("""^\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?$""")
    private val horizontalRuleRegex = Regex("""^(?:-\s*){3,}$|^(?:\*\s*){3,}$|^(?:_\s*){3,}$""")
    private val taskItemRegex = Regex("""^[-*•+]\s+\[([ xX])\]\s+(.*)$""")
    private val numberedListRegex = Regex("""^(\d+\.)\s+(.*)$""")

    /** Short placeholder so Compose Text never line-breaks hundreds of KB of Base64 (history ANR). */
    const val COLLAPSED_IMAGE_PLACEHOLDER = "[Generated image]"

    /** Lines at/above this length that look like Base64 are collapsed even without a data: URI prefix. */
    const val GIANT_BASE64_MIN_LEN = 4096

    private const val DATA_MARK = "](data:image/"

    fun splitTableRow(line: String): List<String> = line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

    fun isMermaidLanguage(language: String): Boolean = language.trim().split(Regex("\\s+")).firstOrNull()?.equals("mermaid", ignoreCase = true) == true

    fun isSvgLanguage(language: String): Boolean =
        language.trim().split(Regex("\\s+")).firstOrNull()?.equals("svg", ignoreCase = true) == true

    fun isHtmlLanguage(language: String): Boolean {
        val token = language.trim().split(Regex("\\s+")).firstOrNull()?.lowercase() ?: return false
        return token == "html" || token == "htm" || token == "html5" || token == "svg"
    }

    fun parseMarkdownBlocks(input: String): List<MarkdownBlock> {
        val blocks = mutableListOf<MarkdownBlock>()
        val lines = input.lines()
        var i = 0

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            if (trimmed.startsWith("<!--") && trimmed.endsWith("-->")) {
                i++
                continue
            }

            // 0. Image block: index-based (no regex over ~550 KB Base64). Also collapses
            // orphaned / truncated data:image or giant Base64 dumps that would ANR StaticLayout.
            when (val imageOrCollapse = classifyImageBearingLine(trimmed)) {
                is ImageLineResult.Image -> {
                    blocks.add(MarkdownBlock.ImageBlock(imageOrCollapse.alt, imageOrCollapse.url))
                    i++
                    continue
                }

                is ImageLineResult.Collapsed -> {
                    blocks.add(MarkdownBlock.Paragraph(COLLAPSED_IMAGE_PLACEHOLDER))
                    i++
                    continue
                }

                null -> Unit
            }

            // 1. Code block
            if (trimmed.startsWith("```")) {
                val language = trimmed.removePrefix("```").trim()
                val codeBuilder = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    codeBuilder.append(lines[i]).append("\n")
                    i++
                }
                val isClosed = i < lines.size
                blocks.add(MarkdownBlock.CodeBlock(language, codeBuilder.toString().trimEnd(), isClosed = isClosed))
                i++
                continue
            }

            // 1a. Inline <svg ...>...</svg> block outside code fences
            if (trimmed.startsWith("<svg", ignoreCase = true)) {
                val svgBuilder = StringBuilder()
                var hasClosing = false
                while (i < lines.size) {
                    val svgLine = lines[i]
                    svgBuilder.append(svgLine).append("\n")
                    if (svgLine.contains("</svg>", ignoreCase = true)) {
                        hasClosing = true
                        i++
                        break
                    }
                    i++
                }
                blocks.add(
                    MarkdownBlock.CodeBlock(
                        language = "svg",
                        code = svgBuilder.toString().trimEnd(),
                        isClosed = hasClosing,
                    ),
                )
                continue
            }

            // 1b. Table: header row, separator row (|:--- |:---), then body rows
            if (trimmed.startsWith("|") && i + 1 < lines.size && lines[i + 1].trim().let { it.contains("-") && tableSeparatorRegex.matches(it) }) {
                val header = splitTableRow(trimmed)
                val rows = mutableListOf<List<String>>()
                i += 2
                while (i < lines.size && lines[i].trim().startsWith("|")) {
                    rows.add(splitTableRow(lines[i]))
                    i++
                }
                blocks.add(MarkdownBlock.Table(header, rows))
                continue
            }

            // 1c. Math block: $$...$$ or \[...\] or \begin{equation}...\end{equation}
            if (trimmed.startsWith("$$") || trimmed.startsWith("\\[")) {
                val isDoubleDollar = trimmed.startsWith("$$")
                val startDelim = if (isDoubleDollar) "$$" else "\\["
                val endDelim = if (isDoubleDollar) "$$" else "\\]"
                val mathBuilder = StringBuilder()

                val withoutStart = trimmed.removePrefix(startDelim).trim()
                if (withoutStart.endsWith(endDelim) && withoutStart.length >= endDelim.length) {
                    val formula = withoutStart.removeSuffix(endDelim).trim()
                    if (formula.isNotEmpty()) {
                        blocks.add(MarkdownBlock.MathBlock(formula))
                    }
                    i++
                    continue
                } else {
                    if (withoutStart.isNotEmpty()) {
                        mathBuilder.append(withoutStart).append("\n")
                    }
                    i++
                    while (i < lines.size && !lines[i].trim().endsWith(endDelim)) {
                        mathBuilder.append(lines[i]).append("\n")
                        i++
                    }
                    if (i < lines.size) {
                        val endLine = lines[i].trim().removeSuffix(endDelim).trim()
                        if (endLine.isNotEmpty()) {
                            mathBuilder.append(endLine)
                        }
                        i++
                    }
                    val formula = mathBuilder.toString().trim()
                    if (formula.isNotEmpty()) {
                        blocks.add(MarkdownBlock.MathBlock(formula))
                    }
                    continue
                }
            }

            if (trimmed.startsWith("\\begin{equation}") || trimmed.startsWith("\\begin{equation*}") ||
                trimmed.startsWith("\\begin{align}") || trimmed.startsWith("\\begin{align*}") ||
                trimmed.startsWith("\\begin{gather}") || trimmed.startsWith("\\begin{gather*}")
            ) {
                val endTag = "\\end{" + trimmed.substringAfter("\\begin{").substringBefore("}") + "}"
                val mathBuilder = StringBuilder()
                while (i < lines.size && !lines[i].contains(endTag)) {
                    mathBuilder.append(lines[i]).append("\n")
                    i++
                }
                if (i < lines.size) {
                    mathBuilder.append(lines[i])
                    i++
                }
                blocks.add(MarkdownBlock.MathBlock(mathBuilder.toString().trim()))
                continue
            }

            // 2. Horizontal rules (check before bullets so `* * *` or `- - -` isn't treated as a bullet)
            if (horizontalRuleRegex.matches(trimmed)) {
                blocks.add(MarkdownBlock.HorizontalRule)
                i++
                continue
            }

            // 2b. Blockquotes (`>` / `>>`)
            if (trimmed.startsWith(">")) {
                var maxDepth = 1
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    val qTrimmed = lines[i].trimStart()
                    val depth = qTrimmed.takeWhile { it == '>' }.length.coerceAtLeast(1)
                    if (depth > maxDepth) maxDepth = depth
                    val stripped = qTrimmed.drop(depth).removePrefix(" ")
                    quoteLines.add(sanitizeInlinePayload(stripped))
                    i++
                }
                blocks.add(MarkdownBlock.Blockquote(lines = quoteLines, depth = maxDepth))
                continue
            }

            // 2c. Headers
            if (trimmed.startsWith("#")) {
                val hashCount = trimmed.takeWhile { it == '#' }.length
                val content = trimmed.substring(hashCount).trim()
                blocks.add(MarkdownBlock.Header(hashCount, sanitizeInlinePayload(content)))
                i++
                continue
            }

            // 3. Task lists (`- [ ]` / `- [x]`), bullet points, or numbered lists (with nested indent)
            var indentSpaces = 0
            for (ch in line) {
                when (ch) {
                    ' ' -> indentSpaces++
                    '\t' -> indentSpaces += 2
                    else -> break
                }
            }
            val indent = indentSpaces / 2
            val taskMatch = taskItemRegex.find(trimmed)
            if (taskMatch != null) {
                val checked = taskMatch.groupValues[1].equals("x", ignoreCase = true)
                val content = taskMatch.groupValues[2]
                blocks.add(
                    MarkdownBlock.TaskItem(
                        checked = checked,
                        text = sanitizeInlinePayload(content),
                        indentLevel = indent,
                    ),
                )
                i++
                continue
            }

            val isBullet = trimmed.startsWith("- ") || trimmed.startsWith("* ") ||
                trimmed.startsWith("+ ") || trimmed.startsWith("• ") || trimmed.startsWith("↳ ")
            val numberedMatch = numberedListRegex.find(trimmed)

            if (isBullet || numberedMatch != null) {
                val bulletPrefix: String
                val content: String
                if (numberedMatch != null) {
                    bulletPrefix = numberedMatch.groupValues[1]
                    content = numberedMatch.groupValues[2]
                } else if (trimmed.startsWith("↳ ")) {
                    bulletPrefix = "↳"
                    content = trimmed.removePrefix("↳ ").trim()
                } else {
                    bulletPrefix = when {
                        indent >= 2 -> "▪"
                        indent == 1 -> "◦"
                        else -> "•"
                    }
                    content = trimmed.replace(Regex("""^[-*+•]\s+"""), "")
                }
                blocks.add(MarkdownBlock.BulletItem(bulletPrefix, sanitizeInlinePayload(content), indentLevel = indent))
                i++
                continue
            }

            // 4. Regular paragraph (if not blank) — never emit giant Base64 as text
            if (trimmed.isNotBlank()) {
                blocks.add(MarkdownBlock.Paragraph(sanitizeInlinePayload(line)))
            }

            i++
        }

        return blocks
    }

    /**
     * Index-based parse of `![alt](data:image/…;base64,…)` embedded in a line.
     * Avoids regex backtracking over hundreds of KB of Base64.
     */
    fun parseDataImage(line: String): Pair<String, String>? {
        val start = line.indexOf("![")
        if (start < 0) return null
        val mark = line.indexOf(DATA_MARK, start)
        if (mark < start + 2) return null
        val urlStart = mark + 2
        val close = line.indexOf(')', urlStart)
        if (close < 0) return null
        val url = line.substring(urlStart, close)
        val comma = url.indexOf("base64,")
        if (comma < 0 || comma + 7 >= url.length) return null
        for (i in comma + 7 until url.length) {
            val c = url[i]
            val ok = (c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') || c == '+' || c == '/' || c == '='
            if (!ok) return null
        }
        val alt = sanitizeAlt(line.substring(start + 2, mark))
        return alt to url
    }

    /** True when [text] is long and overwhelmingly Base64 alphabet (orphaned image-gen slices). */
    fun looksLikeGiantBase64(text: String): Boolean {
        if (text.length < GIANT_BASE64_MIN_LEN) return false
        var ok = 0
        val n = minOf(text.length, 512)
        for (i in 0 until n) {
            val c = text[i]
            if ((c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') || c == '+' || c == '/' || c == '=') ok++
        }
        // Also sample near the middle for long lines
        if (text.length > 1024) {
            val mid = text.length / 2
            for (i in mid until mid + minOf(256, text.length - mid)) {
                val c = text[i]
                if ((c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') || c == '+' || c == '/' || c == '=') ok++
            }
        }
        val checked = n + if (text.length > 1024) minOf(256, text.length / 2) else 0
        return ok * 100 / checked >= 95
    }

    private sealed class ImageLineResult {
        data class Image(val alt: String, val url: String) : ImageLineResult()
        object Collapsed : ImageLineResult()
    }

    private fun classifyImageBearingLine(trimmed: String): ImageLineResult? {
        if (trimmed.isEmpty()) return null
        parseDataImage(trimmed)?.let { (alt, url) -> return ImageLineResult.Image(alt, url) }

        // Non-data image markdown: ![alt](https://…) / file: / content:
        if (trimmed.startsWith("![") && trimmed.endsWith(")")) {
            val closeBracket = trimmed.indexOf("](")
            if (closeBracket > 2) {
                val alt = sanitizeAlt(trimmed.substring(2, closeBracket))
                val url = trimmed.substring(closeBracket + 2, trimmed.length - 1)
                if (url.isNotBlank() && !url.contains("data:image/")) {
                    return ImageLineResult.Image(alt, url)
                }
            }
        }

        if (trimmed.contains("data:image/") || looksLikeGiantBase64(trimmed)) {
            return ImageLineResult.Collapsed
        }
        return null
    }

    /** Collapse any inline data:image / giant Base64 so Compose Text never sees it. */
    private fun sanitizeInlinePayload(text: String): String {
        if (!text.contains("data:image/") && !looksLikeGiantBase64(text)) return text
        parseDataImage(text)?.let { (alt, url) ->
            // Should have been classified as ImageBlock; if embedded in prose, keep a short ref.
            return text.replace("![$alt]($url)", COLLAPSED_IMAGE_PLACEHOLDER)
        }
        if (text.contains("data:image/")) {
            // Truncated or malformed URI — strip from data:image/ to end (or to whitespace).
            val idx = text.indexOf("data:image/")
            val prefix = text.substring(0, idx).trimEnd()
            return if (prefix.isBlank()) {
                COLLAPSED_IMAGE_PLACEHOLDER
            } else {
                "$prefix $COLLAPSED_IMAGE_PLACEHOLDER"
            }
        }
        return COLLAPSED_IMAGE_PLACEHOLDER
    }

    private fun sanitizeAlt(alt: String): String = alt.replace(Regex("""[\[\]()\r\n]+"""), " ").replace(Regex("""\s+"""), " ").trim()
        .ifBlank { "image" }

    /**
     * Rewrite polluted history markdown for safe display/storage.
     * Keeps at most one complete `![alt](data:image/...)` (prefers PNG),
     * collapses orphaned/truncated Base64 dumps to a single placeholder,
     * and preserves ordinary prose (progress labels, captions, etc.).
     * Idempotent when input is already clean.
     */
    fun sanitizeHistoryMarkdown(input: String): String {
        if (input.isEmpty()) return input
        val needsWork = input.contains("data:image/") ||
            input.lines().any { looksLikeGiantBase64(it) }
        if (!needsWork) return input

        val blocks = parseMarkdownBlocks(input)
        var bestImage: MarkdownBlock.ImageBlock? = null
        var sawCollapsed = false
        val prose = mutableListOf<String>()

        for (block in blocks) {
            when (block) {
                is MarkdownBlock.ImageBlock -> {
                    if (block.url.startsWith("data:image/")) {
                        val isPng = block.url.startsWith("data:image/png")
                        val bestIsPng = bestImage?.url?.startsWith("data:image/png") == true
                        if (bestImage == null || (isPng && !bestIsPng) || (isPng == bestIsPng)) {
                            bestImage = block
                        }
                    } else {
                        prose.add("![${block.alt}](${block.url})")
                    }
                }

                is MarkdownBlock.Paragraph -> {
                    if (block.text == COLLAPSED_IMAGE_PLACEHOLDER) {
                        sawCollapsed = true
                    } else if (block.text.isNotBlank()) {
                        prose.add(block.text)
                    }
                }

                is MarkdownBlock.Header -> prose.add("#".repeat(block.level) + " " + block.text)

                is MarkdownBlock.BulletItem -> prose.add("${block.bullet} ${block.text}")

                is MarkdownBlock.CodeBlock -> {
                    prose.add("```${block.language}")
                    prose.add(block.code)
                    if (block.isClosed) {
                        prose.add("```")
                    }
                }

                is MarkdownBlock.Table -> {
                    prose.add("| " + block.header.joinToString(" | ") + " |")
                    prose.add("| " + block.header.joinToString(" | ") { "---" } + " |")
                    for (row in block.rows) {
                        prose.add("| " + row.joinToString(" | ") + " |")
                    }
                }

                is MarkdownBlock.MathBlock -> {
                    prose.add("$$")
                    prose.add(block.formula)
                    prose.add("$$")
                }

                is MarkdownBlock.Blockquote -> {
                    val prefix = ">".repeat(block.depth.coerceAtLeast(1))
                    for (qLine in block.lines) {
                        prose.add("$prefix $qLine")
                    }
                }

                MarkdownBlock.HorizontalRule -> prose.add("---")

                is MarkdownBlock.TaskItem -> {
                    val mark = if (block.checked) "x" else " "
                    val pad = "  ".repeat(block.indentLevel.coerceAtLeast(0))
                    prose.add("$pad- [$mark] ${block.text}")
                }
            }
        }

        return buildString {
            for (line in prose) {
                append(line).append('\n')
            }
            if (bestImage != null) {
                append("![${bestImage.alt}](${bestImage.url})\n")
            } else if (sawCollapsed) {
                append(COLLAPSED_IMAGE_PLACEHOLDER).append('\n')
            }
        }.trimEnd()
    }
}
