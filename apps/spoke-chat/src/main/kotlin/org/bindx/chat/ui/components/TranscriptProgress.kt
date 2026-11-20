package org.bindx.chat.ui.components

import org.bindx.chat.tools.ToolRound
import org.bindx.chat.tools.ToolRoundText
import org.bindx.runtime.common.stats.TurnPhases

/**
 * Latest sentence that has already finished. A sentence ends at `?`, `!`, or `.`
 * (a decimal point stays), or when the model moves to the next line. The line
 * still being written is left out.
 */
internal fun liveThinkingLead(thinking: String): String =
    completedSentences(thinking, includeOpenTail = false).lastOrNull().orEmpty()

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
    var i = 0
    while (i < normalized.length) {
        val c = normalized[i]
        if (c == '\n') {
            emit()
            i++
            continue
        }
        buf.append(c)
        val stop = when (c) {
            '?', '!' -> true
            '.' -> {
                val prev = normalized.getOrNull(i - 1)
                val next = normalized.getOrNull(i + 1)
                !(prev != null && prev.isDigit() && next != null && next.isDigit())
            }
            else -> false
        }
        if (stop) emit()
        i++
    }
    if (includeOpenTail) emit()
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
        lines += settledLines(liveThinking, includeOpenTail = !stillThinking)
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
