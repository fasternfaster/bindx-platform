package org.bindx.chat.data

data class CompressedTurnEntry(
    val userQuestion: String,
    val attachments: List<String> = emptyList(),
    val decisionsAndAnswers: List<String>,
)

object ContextCompressor {
    // Pleasantry patterns to omit
    private val FILLER_PATTERNS =
        listOf(
            Regex(
                "^(sure|certainly|of course|here is|here are|i would be happy|i'd be glad|let's dive in|as an ai|in this explanation|let me explain).*",
                RegexOption.IGNORE_CASE,
            ),
            Regex(
                "^(hope this helps|let me know if you|feel free to ask|if you have any more questions|is there anything else|in conclusion|to sum up).*",
                RegexOption.IGNORE_CASE,
            ),
        )

    /**
     * Extracts key decisions, direct answers, and conclusions from AI response text,
     * purposefully omitting verbose instructional explanations and filler.
     */
    fun extractDecisionsAndKeyAnswers(aiText: String): List<String> {
        val trimmed = aiText.trim()
            .replace(Regex("(?i)\\n*\\(Generation stopped\\)\\s*$"), "")
            .trim()
        if (trimmed.isEmpty()) return emptyList()

        // A stop mark alone is ignored above. A partial answer before that mark is kept.
        // Fatal inference errors and a cancelled coroutine still contribute nothing.
        if (trimmed.contains("StandaloneCoroutine was cancelled", ignoreCase = true) ||
            trimmed.contains("Inference Error:", ignoreCase = true)
        ) {
            return emptyList()
        }

        // If the answer is already concise (<= 150 chars or 2 lines), keep it verbatim
        val nonBlankLines = trimmed.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (trimmed.length <= 150 || nonBlankLines.size <= 2) {
            val clean =
                nonBlankLines.filterNot { line ->
                    FILLER_PATTERNS.any { it.matches(line) } || line.startsWith("Error:")
                }
            return clean
        }

        val results = mutableListOf<String>()

        // 1. Check for dedicated Summary / Conclusion / Decisions section
        val summarySectionMatch =
            Regex(
                "(?i)#{1,4}\\s*\\*{0,2}(?:summary|conclusion|decisions?|key takeaways?|results?)\\*{0,2}(.*?)(?=#{1,4}\\s*\\*{0,2}|$)",
                RegexOption.DOT_MATCHES_ALL,
            ).find(trimmed)
        if (summarySectionMatch != null) {
            val sectionBody = summarySectionMatch.groupValues[1].trim()
            val sectionLines =
                sectionBody
                    .lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("---") }
                    .filterNot { line -> FILLER_PATTERNS.any { it.matches(line) } }

            for (line in sectionLines) {
                val cleanLine = line.replace(Regex("^[-*•\\d.]+\\s*"), "").trim()
                if (cleanLine.isNotBlank()) {
                    results.add(cleanLine)
                }
            }
            if (results.isNotEmpty()) {
                return results.take(6)
            }
        }

        // 2. Extract bullet points / numbered lists / bold definitions
        for (line in nonBlankLines) {
            if (FILLER_PATTERNS.any { it.matches(line) }) continue
            if (line.startsWith("---")) continue

            // Markdown bullet or numbered item
            val isBullet =
                line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") || Regex("^\\d+\\.\\s+").containsMatchIn(line)
            if (isBullet) {
                val cleanBullet = line.replace(Regex("^[-*•\\d.]+\\s*"), "").trim()
                // If it has bold heading like **Layers**: The network...
                val boldMatch = Regex("^\\*\\*([^\\*]+)\\*\\*[:\\s]*(.*)").find(cleanBullet)
                if (boldMatch != null) {
                    val term = boldMatch.groupValues[1].trim()
                    val rest = boldMatch.groupValues[2].trim()
                    // Extract first decisive clause/sentence, omitting long explanation
                    val conciseRest = rest.split(Regex("[.;\n]")).firstOrNull()?.trim() ?: ""
                    if (conciseRest.isNotBlank()) {
                        results.add("$term: $conciseRest")
                    } else {
                        results.add(term)
                    }
                } else {
                    // Regular bullet: take up to first sentence or 100 chars
                    val firstSentence = cleanBullet.split(Regex("[.;\n]")).firstOrNull()?.trim() ?: cleanBullet
                    if (firstSentence.isNotBlank() && firstSentence.length <= 120) {
                        results.add(firstSentence)
                    }
                }
            }
        }

        if (results.isNotEmpty()) {
            return results.take(6)
        }

        // 3. Fallback for continuous prose: extract thesis sentence and conclusion sentence
        val paragraphs = trimmed.split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }
        for (para in paragraphs) {
            if (FILLER_PATTERNS.any { it.matches(para) }) continue
            val sentences = para.split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
            val first = sentences.firstOrNull()
            if (first != null && !FILLER_PATTERNS.any { it.matches(first) }) {
                results.add(first)
            }
        }

        return if (results.isNotEmpty()) results.take(4) else listOf(trimmed.take(150))
    }

    /**
     * Builds the formatted Memory Anchor text preserving every question in full
     * and every key decision/answer without lossy arbitrary truncation.
     */
    fun formatMemoryAnchor(entries: List<CompressedTurnEntry>): String = buildString {
        append("🧠 **Context Memory Anchor (Key Decisions & Prior Inquiries)**\n\n")
        entries.forEachIndexed { index, entry ->
            append("• **Inquiry**: ${entry.userQuestion.trim()}\n")
            if (entry.attachments.isNotEmpty()) {
                append("  ↳ **Attachments**: ${entry.attachments.joinToString(", ")}\n")
            }
            if (entry.decisionsAndAnswers.isNotEmpty()) {
                append("  ↳ **Decisions & Key Takeaways**:\n")
                for (d in entry.decisionsAndAnswers) {
                    append("    - $d\n")
                }
            }
            if (index < entries.lastIndex) {
                append("\n")
            }
        }
    }

    /**
     * Parses an existing anchor text into CompressedTurnEntry items so they can be merged.
     */
    fun parseExistingAnchor(text: String): List<CompressedTurnEntry> {
        val entries = mutableListOf<CompressedTurnEntry>()
        val blocks = text.split("• **Inquiry**:")
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty() || lines[0].startsWith("🧠")) continue
            val question = lines[0].removePrefix(":").trim()
            val decisions = mutableListOf<String>()
            val attachments = mutableListOf<String>()

            for (line in lines.drop(1)) {
                if (line.startsWith("↳ **Attachments**:")) {
                    val attStr = line.substringAfter("↳ **Attachments**:").trim()
                    attachments.addAll(attStr.split(",").map { it.trim() }.filter { it.isNotEmpty() })
                } else if (line.startsWith("- ")) {
                    val dec = line.removePrefix("- ").trim()
                    if (!dec.contains("StandaloneCoroutine was cancelled", ignoreCase = true) &&
                        !dec.startsWith("Error:", ignoreCase = true) &&
                        !dec.startsWith("Inference Error:", ignoreCase = true)
                    ) {
                        decisions.add(dec)
                    }
                }
            }
            entries.add(CompressedTurnEntry(question, attachments, decisions))
        }
        return entries
    }
}
