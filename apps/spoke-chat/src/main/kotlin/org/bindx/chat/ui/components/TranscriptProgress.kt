package org.bindx.chat.ui.components

import org.bindx.chat.tools.ToolRound
import org.bindx.chat.tools.ToolRoundText
import org.bindx.runtime.common.stats.TurnPhases

/**
 * Latest top-level thinking beat that has already finished (bold heading/lead,
 * Markdown heading, or first sentence of a new paragraph). The line still being
 * written is left out.
 */
internal fun liveThinkingLead(thinking: String): String {
    if (thinking.length > 2_000) {
        val windowStart = thinking.length - 2_000
        val paraBreak = thinking.indexOf("\n\n", windowStart)
        if (paraBreak >= 0 && paraBreak + 2 < thinking.length) {
            val tailLead = thinkingBeats(thinking.substring(paraBreak + 2), includeOpenTail = false).lastOrNull()
            if (!tailLead.isNullOrBlank()) return tailLead
        }
    }
    return thinkingBeats(thinking, includeOpenTail = false).lastOrNull().orEmpty()
}

private val ABBREVIATIONS = setOf(
    "etc", "eg", "ie", "vs", "dr", "mr", "mrs", "ms", "prof",
    "sr", "jr", "inc", "ltd", "fig", "no", "vol", "approx", "al",
)

private fun isIndentedOutlineLine(line: String, lineIndex: Int): Boolean {
    if (line.isEmpty()) return false
    if (line[0] == '\t') return true
    if (line[0] != ' ') return false
    if (lineIndex > 0) return true
    if (line.length >= 2 && (line[1] == ' ' || line[1] == '\t')) return true
    val afterSpace = line.drop(1)
    return afterSpace.startsWith("-") ||
        afterSpace.startsWith("*") ||
        afterSpace.startsWith("+") ||
        afterSpace.startsWith("•")
}

private val WHITESPACE_RUN = Regex("\\s+")

private fun cleanBeatText(text: String): String =
    text.replace("**", "").replace("__", "").replace(WHITESPACE_RUN, " ").trim()

private fun isSentenceStop(line: String, index: Int, buf: StringBuilder, lineFinished: Boolean): Boolean {
    val c = line[index]
    if (c == '?' || c == '!') return true
    if (c != '.') return false
    val prev = line.getOrNull(index - 1)
    val next = line.getOrNull(index + 1)
    if (prev != null && prev.isDigit() && next != null && next.isDigit()) return false
    if (prev == '.' || next == '.') return false
    if (next != null && !next.isWhitespace() && next !in charArrayOf('"', '\'', ')', ']')) return false
    val beforeDot = buf.substring(0, buf.length - 1).trim()
    if (beforeDot.isNotEmpty() && beforeDot.all { it.isDigit() } && next == ' ') return false
    var wordStart = buf.length - 1
    while (wordStart > 0 && buf[wordStart - 1].isLetter()) wordStart--
    val word = buf.substring(wordStart, buf.length - 1).lowercase()
    if (next == null && !lineFinished && (prev?.isDigit() == true || word.length == 1)) return false
    if (word in ABBREVIATIONS) return false
    if (word.length == 1 && wordStart > 0 && buf[wordStart - 1] == '.') return false
    return true
}

private fun stripTopLevelListPrefix(trimmed: String): String {
    for (prefix in listOf("- ", "* ", "+ ", "• ")) {
        if (trimmed.startsWith(prefix)) return trimmed.drop(prefix.length).trimStart()
    }
    var i = 0
    while (i < trimmed.length && trimmed[i].isDigit()) i++
    if (i > 0 && i + 1 < trimmed.length && (trimmed[i] == '.' || trimmed[i] == ')') && trimmed[i + 1] == ' ') {
        return trimmed.drop(i + 2).trimStart()
    }
    return trimmed
}

private fun extractLeadingBold(line: String): String? {
    val body = stripTopLevelListPrefix(line.trimStart())
    if (!body.startsWith("**")) return null
    val closeIdx = body.indexOf("**", startIndex = 2)
    if (closeIdx <= 2) return null
    return cleanBeatText(body.substring(2, closeIdx)).ifEmpty { null }
}

private fun isMarkdownHeading(trimmed: String): Boolean {
    if (!trimmed.startsWith("#")) return false
    var count = 0
    while (count < trimmed.length && trimmed[count] == '#') count++
    return count in 1..6 && trimmed.getOrNull(count) == ' '
}

private fun isNonBoldBulletLine(trimmed: String): Boolean =
    trimmed.startsWith("- ") ||
        trimmed.startsWith("* ") ||
        trimmed.startsWith("+ ") ||
        trimmed.startsWith("• ")

private fun firstFinishedSentence(line: String, lineFinished: Boolean): String {
    val buf = StringBuilder()
    for (i in line.indices) {
        buf.append(line[i])
        if (isSentenceStop(line, i, buf, lineFinished)) {
            val cleaned = cleanBeatText(buf.toString())
            if (cleaned.isNotEmpty()) return cleaned
            buf.clear()
        }
    }
    return if (lineFinished) cleanBeatText(buf.toString()) else ""
}

/**
 * High-level beats from model thinking across diverse formats (LFM, Gemma, etc.):
 * Markdown `#` headings, leading `**bold**` leads, or the opening finished sentence
 * of each new paragraph. Continuation sentences, indented sub-bullets, and non-bold
 * detail bullets are skipped.
 */
internal fun thinkingBeats(text: String, includeOpenTail: Boolean): List<String> {
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    if (normalized.isBlank()) return emptyList()
    val out = ArrayList<String>()
    val lines = normalized.split('\n')
    var atParagraphStart = true
    for (lineIndex in lines.indices) {
        val line = lines[lineIndex]
        if (line.isBlank()) {
            atParagraphStart = true
            continue
        }
        if (isIndentedOutlineLine(line, lineIndex)) {
            atParagraphStart = false
            continue
        }
        val lineFinished = lineIndex < lines.lastIndex || includeOpenTail
        val trimmed = line.trimStart()
        if (isMarkdownHeading(trimmed)) {
            if (lineFinished) {
                val heading = cleanBeatText(trimmed.dropWhile { it == '#' })
                if (heading.isNotEmpty()) out += heading
            }
            atParagraphStart = false
            continue
        }
        val boldLead = extractLeadingBold(line)
        if (boldLead != null) {
            out += boldLead
            atParagraphStart = false
            continue
        }
        if (isNonBoldBulletLine(trimmed)) {
            atParagraphStart = false
            continue
        }
        if (atParagraphStart) {
            val opener = firstFinishedSentence(line, lineFinished)
            if (opener.isNotEmpty()) out += opener
        }
        atParagraphStart = false
    }
    return out
}

/**
 * Finished sentences, in order. [includeOpenTail] keeps a trailing fragment that
 * has no stop yet. A stored preface uses that. A live thought does not.
 */
internal fun completedSentences(text: String, includeOpenTail: Boolean): List<String> {
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    if (normalized.isBlank()) return emptyList()
    val out = ArrayList<String>()
    val buf = StringBuilder()
    fun emit() {
        val sentence = buf.toString().replace(Regex("\\s+"), " ").trim()
        buf.clear()
        if (sentence.isNotEmpty()) out += sentence
    }
    val lines = normalized.split('\n')
    for (lineIndex in lines.indices) {
        val line = lines[lineIndex]
        if (isIndentedOutlineLine(line, lineIndex)) {
            buf.clear()
            continue
        }
        val lineFinished = lineIndex < lines.lastIndex || includeOpenTail
        var i = 0
        while (i < line.length) {
            buf.append(line[i])
            if (isSentenceStop(line, i, buf, lineFinished)) emit()
            i++
        }
        if (lineFinished) {
            emit()
        } else {
            buf.clear()
        }
    }
    return out
}

/** Finished thought. Seconds appear once this pass has a clock. */
internal fun finishedThinkingLabel(durationMs: Long): String {
    if (durationMs <= 0L) return "Thinking"
    return "Thinking ${TurnPhases.seconds(durationMs)}"
}

internal fun thinkingHeader(text: String, stillThinking: Boolean, durationMs: Long): String {
    if (stillThinking) {
        val lead = liveThinkingLead(text)
        if (lead.isNotBlank()) return lead
    }
    return finishedThinkingLabel(durationMs)
}

private fun settledLines(text: String, includeOpenTail: Boolean): List<ProgressLine> =
    completedSentences(text, includeOpenTail).map { ProgressLine(it, pinned = false) }

/** One working-row line. A pinned line is a tool step or a finished thought. */
internal data class ProgressLine(val text: String, val pinned: Boolean)

/** How long the window keeps its lines before it jumps to the newest finished ones. */
internal const val PROGRESS_HOLD_MS = 800L

internal data class HeldProgress(
    val lines: List<String> = emptyList(),
    val untilMs: Long = 0L,
)

/**
 * Steps of one working reply, oldest first.
 * Each finished sentence is its own line. The sentence still being written is left out,
 * so the three-line window shifts when the next sentence finishes.
 * A finished thought is "Thinking" and its seconds.
 * [includeThinking] is false when those thoughts are already open on the bubble.
 * Tool steps and finished thoughts are pinned so they show at once.
 */
internal fun progressEntries(
    rounds: List<ToolRound>,
    liveThinking: String?,
    thinkingMs: Long,
    stillThinking: Boolean,
    liveToolName: String?,
    liveToolArguments: String?,
    livePreface: String?,
    includeThinking: Boolean,
    extraToolTitles: Map<String, String> = emptyMap(),
): List<ProgressLine> {
    val lines = ArrayList<ProgressLine>()
    for (round in rounds) {
        if (includeThinking && round.thinking.isNotBlank()) {
            lines += ProgressLine(finishedThinkingLabel(round.genMs), pinned = true)
        }
        lines += settledLines(round.preface, includeOpenTail = true)
        if (round.name.isNotBlank()) {
            lines += ProgressLine(
                ToolRoundText.stepLine(round.name, round.arguments, extraToolTitles),
                pinned = true,
            )
        }
    }
    if (!liveToolName.isNullOrBlank()) {
        if (includeThinking && !liveThinking.isNullOrBlank()) {
            lines += ProgressLine(finishedThinkingLabel(thinkingMs), pinned = true)
        }
        lines += settledLines(livePreface.orEmpty(), includeOpenTail = true)
        lines += ProgressLine(
            ToolRoundText.stepLine(liveToolName, liveToolArguments.orEmpty(), extraToolTitles),
            pinned = true,
        )
    } else if (includeThinking && !liveThinking.isNullOrBlank()) {
        lines += thinkingBeats(liveThinking, includeOpenTail = !stillThinking)
            .map { ProgressLine(it, pinned = false) }
    }
    return lines
}

internal fun workingProgressLines(
    rounds: List<ToolRound>,
    liveThinking: String?,
    thinkingMs: Long,
    stillThinking: Boolean,
    liveToolName: String?,
    liveToolArguments: String?,
    livePreface: String?,
    includeThinking: Boolean,
    extraToolTitles: Map<String, String> = emptyMap(),
): List<String> = progressEntries(
    rounds,
    liveThinking,
    thinkingMs,
    stillThinking,
    liveToolName,
    liveToolArguments,
    livePreface,
    includeThinking,
    extraToolTitles,
).map { it.text }

/** The newest [limit] lines. The live working row shows three. */
internal fun visibleWorkLines(lines: List<String>, limit: Int = 3): List<String> {
    if (lines.size <= limit) return lines
    return lines.takeLast(limit)
}

/**
 * Holds the working window so a fast stream does not replace it on every sentence.
 * A new tool step or finished thought shows immediately. The next finished sentence
 * waits until [holdMs] has passed, then the window jumps to the newest three lines.
 */
internal fun advanceProgress(
    held: HeldProgress,
    incoming: List<ProgressLine>,
    nowMs: Long,
    holdMs: Long = PROGRESS_HOLD_MS,
): HeldProgress {
    val latest = visibleWorkLines(incoming.map { it.text })
    if (latest == held.lines) return held
    val shown = held.lines.toSet()
    val newPinned = incoming.any { it.pinned && it.text !in shown }
    if (held.lines.isNotEmpty() && nowMs < held.untilMs && !newPinned) return held
    return HeldProgress(latest, nowMs + holdMs)
}

/** `Thinking` or `Thinking 1.50s`. A sentence that merely starts with those words is not one. */
internal fun isSettledThinkingHeader(header: String): Boolean {
    if (header == "Thinking") return true
    val rest = header.removePrefix("Thinking ")
    if (rest.length == header.length || !rest.endsWith("s")) return false
    val body = rest.dropLast(1)
    val dot = body.indexOf('.')
    if (dot <= 0 || dot == body.lastIndex) return false
    return body.substring(0, dot).all { it.isDigit() } && body.substring(dot + 1).all { it.isDigit() }
}

/** Same hold for the closed thought header. A finished "Thinking" label shows at once. */
internal fun advanceThinkingHeader(
    shown: String,
    untilMs: Long,
    header: String,
    nowMs: Long,
    holdMs: Long = PROGRESS_HOLD_MS,
): Pair<String, Long> {
    if (header == shown) return shown to untilMs
    if (shown.isNotEmpty() && nowMs < untilMs && !isSettledThinkingHeader(header)) {
        return shown to untilMs
    }
    return header to nowMs + holdMs
}
