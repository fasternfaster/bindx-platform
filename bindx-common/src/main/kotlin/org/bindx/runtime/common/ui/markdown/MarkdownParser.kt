package org.bindx.runtime.common.ui.markdown

sealed class MarkdownBlock {
    data class Header(val level: Int, val text: String) : MarkdownBlock()
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock()
    data class ImageBlock(val alt: String, val url: String) : MarkdownBlock()
    data class BulletItem(val bullet: String, val text: String, val indentLevel: Int = 0) : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
    data class Table(val header: List<String>, val rows: List<List<String>>) : MarkdownBlock()
}

object MarkdownParser {
    private val tableSeparatorRegex = Regex("""^\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?$""")

    fun splitTableRow(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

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

            // 0. Image block: ![alt](url)
            val imageMatch = Regex("""^!\[(.*?)\]\((.*?)\)$""").find(trimmed)
            if (imageMatch != null) {
                val alt = imageMatch.groupValues[1]
                val url = imageMatch.groupValues[2]
                blocks.add(MarkdownBlock.ImageBlock(alt, url))
                i++
                continue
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
                blocks.add(MarkdownBlock.CodeBlock(language, codeBuilder.toString().trimEnd()))
                i++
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

            // 2. Headers
            if (trimmed.startsWith("#")) {
                val hashCount = trimmed.takeWhile { it == '#' }.length
                val content = trimmed.substring(hashCount).trim()
                blocks.add(MarkdownBlock.Header(hashCount, content))
                i++
                continue
            }

            // 3. Bullet points or numbered lists or sub-bullets
            val isBullet = trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") || trimmed.startsWith("↳ ")
            val isNumbered = Regex("""^\d+\.\s+""").containsMatchIn(trimmed)

            if (isBullet || isNumbered) {
                val indent = (line.length - line.trimStart().length) / 2
                val bulletPrefix: String
                val content: String
                if (isNumbered) {
                    val match = Regex("""^(\d+\.)\s+(.*)""").find(trimmed)
                    bulletPrefix = match?.groupValues?.get(1) ?: "•"
                    content = match?.groupValues?.get(2) ?: trimmed
                } else if (trimmed.startsWith("↳ ")) {
                    bulletPrefix = "↳"
                    content = trimmed.removePrefix("↳ ").trim()
                } else {
                    bulletPrefix = "•"
                    content = trimmed.replace(Regex("""^[-*•]\s+"""), "")
                }
                blocks.add(MarkdownBlock.BulletItem(bulletPrefix, content, indentLevel = indent))
                i++
                continue
            }

            // 4. Regular paragraph (if not blank)
            if (trimmed.isNotBlank()) {
                blocks.add(MarkdownBlock.Paragraph(line))
            }

            i++
        }

        return blocks
    }
}
