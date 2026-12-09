package org.bindx.runtime.common.ui.markdown

data class IncrementalParseState(
    val source: String = "",
    val stablePrefixLength: Int = 0,
    val stableBlocks: List<MarkdownBlock> = emptyList(),
    val tailBlocks: List<MarkdownBlock> = emptyList(),
) {
    val blocks: List<MarkdownBlock> get() = stableBlocks + tailBlocks
}

class IncrementalMarkdownStateHolder {
    var state: IncrementalParseState = IncrementalParseState()
        private set

    fun update(markdown: String): List<MarkdownBlock> {
        state = IncrementalMarkdownParser.update(state, markdown)
        return state.blocks
    }
}

/**
 * Splits finished top-level blocks from the trailing unfinished block during live token
 * streaming and re-parses only from the last safe split point onward (`SPOKE-02.14`).
 */
object IncrementalMarkdownParser {
    fun findLastSafeSplitIndex(text: String): Int {
        if (text.isEmpty()) return 0
        var inCodeFence = false
        var mathEndDelim: String? = null
        var inInlineSvg = false
        var lastSafeSplit = 0

        var lineStart = 0
        val len = text.length
        while (lineStart < len) {
            var lineEnd = lineStart
            while (lineEnd < len && text[lineEnd] != '\n') {
                lineEnd++
            }
            val nextLineStart = if (lineEnd < len && text[lineEnd] == '\n') lineEnd + 1 else len
            val rawLine = text.substring(lineStart, lineEnd).removeSuffix("\r")
            val trimmed = rawLine.trim()

            if (inCodeFence) {
                if (trimmed.startsWith("```")) {
                    inCodeFence = false
                }
            } else if (mathEndDelim != null) {
                if (mathEndDelim.startsWith("\\end{")) {
                    if (rawLine.contains(mathEndDelim)) {
                        mathEndDelim = null
                    }
                } else if (trimmed.endsWith(mathEndDelim)) {
                    mathEndDelim = null
                }
            } else if (inInlineSvg) {
                if (rawLine.contains("</svg>", ignoreCase = true)) {
                    inInlineSvg = false
                }
            } else {
                when {
                    trimmed.startsWith("```") -> inCodeFence = true
                    trimmed.startsWith("<svg", ignoreCase = true) && !rawLine.contains("</svg>", ignoreCase = true) ->
                        inInlineSvg = true
                    trimmed.startsWith("$$") -> {
                        val after = trimmed.removePrefix("$$").trim()
                        if (!(after.endsWith("$$") && after.length >= 2)) {
                            mathEndDelim = "$$"
                        }
                    }
                    trimmed.startsWith("\\[") -> {
                        val after = trimmed.removePrefix("\\[").trim()
                        if (!(after.endsWith("\\]") && after.length >= 2)) {
                            mathEndDelim = "\\]"
                        }
                    }
                    trimmed.startsWith("\\begin{equation}") || trimmed.startsWith("\\begin{equation*}") ||
                        trimmed.startsWith("\\begin{align}") || trimmed.startsWith("\\begin{align*}") ||
                        trimmed.startsWith("\\begin{gather}") || trimmed.startsWith("\\begin{gather*}") -> {
                        val endTag = "\\end{" + trimmed.substringAfter("\\begin{").substringBefore("}") + "}"
                        if (!rawLine.contains(endTag)) {
                            mathEndDelim = endTag
                        }
                    }
                    trimmed.isEmpty() && nextLineStart < len -> {
                        lastSafeSplit = nextLineStart
                    }
                }
            }

            lineStart = nextLineStart
        }

        return lastSafeSplit
    }

    fun update(
        previous: IncrementalParseState,
        nextSource: String,
    ): IncrementalParseState {
        if (nextSource == previous.source) return previous
        if (nextSource.isEmpty()) return IncrementalParseState()

        if (previous.source.isNotEmpty() &&
            nextSource.startsWith(previous.source) &&
            previous.stablePrefixLength > 0 &&
            previous.stablePrefixLength <= nextSource.length
        ) {
            val tailSource = nextSource.substring(previous.stablePrefixLength)
            val relSplit = findLastSafeSplitIndex(tailSource)
            return if (relSplit > 0) {
                val newlyStable = MarkdownParser.parseMarkdownBlocks(tailSource.substring(0, relSplit))
                val remainingTail = MarkdownParser.parseMarkdownBlocks(tailSource.substring(relSplit))
                IncrementalParseState(
                    source = nextSource,
                    stablePrefixLength = previous.stablePrefixLength + relSplit,
                    stableBlocks = previous.stableBlocks + newlyStable,
                    tailBlocks = remainingTail,
                )
            } else {
                val remainingTail = MarkdownParser.parseMarkdownBlocks(tailSource)
                previous.copy(
                    source = nextSource,
                    tailBlocks = remainingTail,
                )
            }
        }

        val split = findLastSafeSplitIndex(nextSource)
        return if (split > 0) {
            val stable = MarkdownParser.parseMarkdownBlocks(nextSource.substring(0, split))
            val tail = MarkdownParser.parseMarkdownBlocks(nextSource.substring(split))
            IncrementalParseState(
                source = nextSource,
                stablePrefixLength = split,
                stableBlocks = stable,
                tailBlocks = tail,
            )
        } else {
            IncrementalParseState(
                source = nextSource,
                stablePrefixLength = 0,
                stableBlocks = emptyList(),
                tailBlocks = MarkdownParser.parseMarkdownBlocks(nextSource),
            )
        }
    }
}
