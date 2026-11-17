package org.bindx.runtime.ui.inspector

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.privacy.AuditRetention

private val systemScaffold =
    Regex("""^((?:\s*!\[[^\]]*]\([^)]*\))*)\s*System: (.*?)(?:\n\n|$)""", RegexOption.DOT_MATCHES_ALL)

/** Splits a leading `System: ...` scaffold (optionally preceded by attached-image markdown) from the user prompt. */
internal fun splitSystemScaffold(raw: String): Pair<String?, String> {
    val m = systemScaffold.find(raw) ?: return null to raw
    val images = m.groupValues[1].trim()
    var system = m.groupValues[2].trim()
    var rest = raw.substring(m.range.last + 1).trim()
    // Spoke Chat appends its describe-image instruction to the system text as a second paragraph.
    if (rest.startsWith("A picture is attached.")) {
        val tail = rest.substringBefore("\n\n")
        val after = rest.substringAfter("\n\n", "").trim()
        if (after.isNotBlank()) {
            system = "$system\n\n$tail"
            rest = after
        }
    }
    if (rest.isBlank()) return null to raw
    return system to (if (images.isEmpty()) rest else "$images\n\n$rest")
}

/**
 * The question on this audit row. Tool-loop prompts append `Assistant:` lines after the last
 * `User:`; those lines already have their own rows, so they are not part of the question.
 */
internal fun inspectorCurrentUser(rawPrompt: String): String {
    val afterSystem = splitSystemScaffold(rawPrompt).second
    val current = parsePromptContext(afterSystem).second
    val cut = current.indexOf("\nAssistant:")
    return (if (cut >= 0) current.substring(0, cut) else current).trim()
}

/** A later model round of the same question. A fresh send of the same words still shows. */
internal fun hidesContinuationUser(earlierPrompt: String?, thisPrompt: String?): Boolean {
    if (earlierPrompt == null || thisPrompt == null) return false
    if (!thisPrompt.contains("\nAssistant:")) return false
    val current = inspectorCurrentUser(thisPrompt)
    return current.isNotBlank() && current == inspectorCurrentUser(earlierPrompt)
}

internal fun previousTextTurn(turns: List<ChatDisplayTurn>, index: Int): ChatDisplayTurn.TextTurn? {
    var cursor = index - 1
    while (cursor >= 0) {
        val turn = turns[cursor]
        if (turn is ChatDisplayTurn.TextTurn) return turn
        cursor--
    }
    return null
}

fun parsePromptContext(rawUserPrompt: String): Pair<String?, String> {
    if (rawUserPrompt.isBlank()) return null to rawUserPrompt

    // Formats produced by multi-turn / multi-model prompts:
    // 1) "User: ... \nAssistant: ... \n\nUser: <current>"
    // 2) "[Context Memory Anchor: ...]\n\nUser: <current>"
    val lastUserMarker = "User: "
    val lastUserIndex = rawUserPrompt.lastIndexOf(lastUserMarker)

    if (lastUserIndex > 0) {
        val prev = rawUserPrompt.substring(0, lastUserIndex).trim()
        val curr = rawUserPrompt.substring(lastUserIndex + lastUserMarker.length).trim()
        if (prev.isNotBlank() && (prev.contains("Assistant:") || prev.contains("Context Memory Anchor") || prev.contains("User:"))) {
            return prev to curr
        }
    }

    if (rawUserPrompt.contains("Assistant:")) {
        val lastAssistant = rawUserPrompt.lastIndexOf("Assistant:")
        val afterAssistant = rawUserPrompt.substring(lastAssistant)
        val userAfter = afterAssistant.indexOf("User: ")
        if (userAfter != -1) {
            val splitIdx = lastAssistant + userAfter
            val prev = rawUserPrompt.substring(0, splitIdx).trim()
            val curr = rawUserPrompt.substring(splitIdx + "User: ".length).trim()
            return prev to curr
        }
    }

    val cleanCurrent =
        if (rawUserPrompt.startsWith("User: ")) {
            rawUserPrompt.removePrefix("User: ").trim()
        } else {
            rawUserPrompt
        }
    return null to cleanCurrent
}

fun groupAuditLogs(logs: List<InferenceAuditLog>): List<AppAuditRollup> {
    if (logs.isEmpty()) return emptyList()

    val groupedByPkg = logs.groupBy { it.packageName }
    val result = mutableListOf<AppAuditRollup>()

    for ((pkg, pkgLogs) in groupedByPkg) {
        val appName = pkgLogs.firstOrNull()?.appName ?: pkg
        val sortedLogs = pkgLogs.sortedBy { it.timestamp }

        val sessionMap = mutableMapOf<String, MutableList<InferenceAuditLog>>()
        var autoSessionIndex = 0
        var lastLogTime = 0L

        for (log in sortedLogs) {
            val key =
                if (log.sessionId.isNotBlank()) {
                    log.sessionId
                } else {
                    if (lastLogTime > 0L && (log.timestamp - lastLogTime) > 20 * 60 * 1000L) {
                        autoSessionIndex++
                    }
                    "session_${pkg}_$autoSessionIndex"
                }
            lastLogTime = log.timestamp
            sessionMap.getOrPut(key) { mutableListOf() }.add(log)
        }

        val sessions =
            sessionMap
                .map { (sId, sLogs) ->
                    val firstLog = sLogs.first()
                    val lastLog = sLogs.last()

                    // Prefer TEXT_LLM user text for list titles; STT data:audio URIs are useless previews.
                    val previewSource =
                        sLogs.firstOrNull {
                            val m = it.modality.trim().uppercase()
                            m != "STT" && m != "TTS" && !it.promptText.isNullOrBlank() &&
                                !it.promptText!!.startsWith("data:audio", ignoreCase = true)
                        } ?: sLogs.firstOrNull {
                            it.modality.trim().equals("STT", ignoreCase = true) &&
                                !it.responseText.isNullOrBlank()
                        } ?: sLogs.firstOrNull {
                            it.modality.trim().equals("TTS", ignoreCase = true) &&
                                !it.promptText.isNullOrBlank()
                        } ?: firstLog

                    val rawPrompt =
                        when {
                            previewSource.modality.trim().equals("STT", ignoreCase = true) -> {
                                previewSource.responseText ?: "Voice turn"
                            }

                            else -> {
                                previewSource.promptText ?: "Conversation"
                            }
                        }
                    val cleanPrompt = splitSystemScaffold(rawPrompt).second

                    val cleanTurnPrompt = inspectorCurrentUser(stripAttachedImageMarkdown(cleanPrompt))
                    val fullPrompt =
                        firstSentence(cleanTurnPrompt.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim())
                            .let { if (it.startsWith("data:audio", ignoreCase = true)) "" else it }
                    val truncatedPreview = if (fullPrompt.length > 45) fullPrompt.take(42) + "..." else fullPrompt

                    val displayId = org.bindx.runtime.service.CanonicalSessionId.extractDisplaySessionId(sId)
                    val title = fullPrompt.ifBlank { "Session ${displayId.take(8)}" }
                    val preview = truncatedPreview.ifBlank { "Session ${displayId.take(8)}" }

                    SessionAuditRollup(
                        sessionId = sId,
                        packageName = pkg,
                        appName = appName,
                        startTimestamp = firstLog.timestamp,
                        lastTimestamp = lastLog.timestamp,
                        // Visible chat cards after coalesce (matches transcript header).
                        messageCount = coalesceSessionLogsForChat(sLogs).size,
                        promptPreview = preview,
                        totalTokens = sLogs.sumOf { (it.promptTokens + it.completionTokens).toLong() },
                        logs = sLogs,
                        sessionTitle = title,
                    )
                }.sortedByDescending { it.lastTimestamp }

        val lastUsed = sessions.maxOfOrNull { it.lastTimestamp } ?: 0L
        val totalMsgs = sessions.sumOf { it.messageCount }
        val totalTokens = sessions.sumOf { it.totalTokens }

        result.add(
            AppAuditRollup(
                packageName = pkg,
                appName = appName,
                lastUsedTimestamp = lastUsed,
                sessionCount = sessions.size,
                messageCount = totalMsgs,
                totalTokens = totalTokens,
                sessions = sessions,
            ),
        )
    }

    return result.sortedByDescending { it.lastUsedTimestamp }
}

fun formatRelativeTime(timestamp: Long): String {
    val now = System.currentTimeMillis()
    val diff = (now - timestamp).coerceAtLeast(0L)
    return when {
        diff < 60_000L -> "Just now"
        diff < 3600_000L -> "${diff / 60_000L}m ago"
        diff < 86400_000L -> "${diff / 3600_000L}h ago"
        else -> SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(timestamp))
    }
}

fun formatDateTime(timestamp: Long): String = SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()).format(Date(timestamp))

fun isVoiceModality(modality: String): Boolean {
    val m = modality.trim().uppercase()
    return m == "TTS" || m == "STT"
}

/**
 * Display units for the chat transcript.
 * TTS sentence chunks attach to the preceding TEXT_LLM turn when possible.
 */
sealed class ChatDisplayTurn {
    data class TextTurn(
        val log: InferenceAuditLog,
        val ttsChunks: List<InferenceAuditLog> = emptyList(),
        val precedingStt: InferenceAuditLog? = null,
    ) : ChatDisplayTurn()

    /** Orphan STT/TTS not attached to a text turn (still shown unless voice chrome hidden). */
    data class VoiceTurn(
        val chunks: List<InferenceAuditLog>,
    ) : ChatDisplayTurn()

    /** One `Tool / …` audit row: the call and its result, not a user bubble. */
    data class ToolTurn(
        val log: InferenceAuditLog,
    ) : ChatDisplayTurn()
}

/** Barge-confirm / harness STT — kept in DB, optional to hide in UI.
 *  Failed or empty real dictation attempts are real turns and must stay visible under Voice.
 */
fun isNonTurnStt(log: InferenceAuditLog): Boolean {
    if (!log.modality.trim().equals("STT", ignoreCase = true)) return false
    val route = log.routeUsed.orEmpty()
    if (route.contains("barge-confirm", ignoreCase = true) || route.contains("barge_confirm", ignoreCase = true)) {
        return true
    }
    val sid = log.sessionId.orEmpty()
    if (sid.contains("barge_confirm", ignoreCase = true)) return true
    return false
}

fun coalesceSessionLogsForChat(
    logs: List<InferenceAuditLog>,
    hideVoiceChrome: Boolean = false,
    hideNonTurnStt: Boolean = false,
    hideToolCalls: Boolean = false,
): List<ChatDisplayTurn> {
    if (logs.isEmpty()) return emptyList()
    val sorted = logs.sortedBy { it.timestamp }
    val out = mutableListOf<ChatDisplayTurn>()
    var pendingStt: InferenceAuditLog? = null
    var i = 0
    while (i < sorted.size) {
        val log = sorted[i]
        if (log.routeUsed.startsWith(AuditRetention.TOOL_ROUTE_PREFIX)) {
            if (!hideToolCalls) out.add(ChatDisplayTurn.ToolTurn(log))
            i++
            continue
        }
        val mod = log.modality.trim().uppercase()
        when (mod) {
            "STT" -> {
                if (hideNonTurnStt && isNonTurnStt(log)) {
                    i++
                } else {
                    // Prior STT without a following text Send is still an audited turn (Voice toggle).
                    pendingStt?.let { prev ->
                        if (!hideVoiceChrome) out.add(ChatDisplayTurn.VoiceTurn(listOf(prev)))
                    }
                    pendingStt = log
                    i++
                }
            }

            "TTS" -> {
                val group = mutableListOf(log)
                var j = i + 1
                while (j < sorted.size) {
                    val next = sorted[j]
                    if (next.modality.trim().uppercase() != "TTS") break
                    if (next.timestamp - group.last().timestamp > 90_000L) break
                    group.add(next)
                    j++
                }
                val last = out.lastOrNull()
                if (last is ChatDisplayTurn.TextTurn) {
                    // Replace TTS with the latest playback run for this text turn (prevents unbounded accumulation)
                    out[out.lastIndex] = last.copy(ttsChunks = group)
                } else if (!hideVoiceChrome) {
                    out.add(ChatDisplayTurn.VoiceTurn(group))
                }
                // When voice chrome hidden and no text turn yet, drop orphan TTS (details only)
                i = j
            }

            else -> {
                // TEXT_LLM (and other text-like): consume following TTS chunks
                val tts = mutableListOf<InferenceAuditLog>()
                var j = i + 1
                while (j < sorted.size) {
                    val next = sorted[j]
                    if (next.modality.trim().uppercase() != "TTS") break
                    if (tts.isNotEmpty() && next.timestamp - tts.last().timestamp > 90_000L) break
                    // Don't steal TTS that is far after (>2 min from text)
                    if (next.timestamp - log.timestamp > 120_000L) break
                    tts.add(next)
                    j++
                }
                out.add(
                    ChatDisplayTurn.TextTurn(
                        log = log,
                        ttsChunks = tts,
                        precedingStt = pendingStt,
                    ),
                )
                pendingStt = null
                i = j
            }
        }
    }
    // Trailing STT with no following text
    pendingStt?.let { stt ->
        if (!hideVoiceChrome) out.add(ChatDisplayTurn.VoiceTurn(listOf(stt)))
    }
    return out
}

private val attachedImageMarkdown = Regex("""!\[[^\]]*]\([^)]*\)""")

internal fun stripAttachedImageMarkdown(text: String): String = attachedImageMarkdown.replace(text, "").trim()

internal fun firstSentence(text: String): String {
    val m = Regex("""^.*?[.!?](?=\s|$)""").find(text)
    return (m?.value ?: text).trim()
}

fun formatInspectorTranscript(
    logs: List<InferenceAuditLog>,
    sessionTitle: String? = null,
    sessionId: String? = null,
    startTimestamp: Long? = null,
    rawTokens: Boolean = false,
): String {
    if (logs.isEmpty()) return ""
    val turns = coalesceSessionLogsForChat(logs, hideVoiceChrome = false)
    if (turns.isEmpty()) return ""

    val firstLog = logs.first()
    val sId = sessionId?.ifBlank { null } ?: firstLog.sessionId.ifBlank { "Session" }
    val sTime = formatDateTime(startTimestamp ?: firstLog.timestamp)
    val sTitle =
        sessionTitle?.ifBlank { null } ?: run {
            val rawPrompt = firstLog.promptText.orEmpty()
            val cleanPrompt = splitSystemScaffold(rawPrompt).second
            val curr = inspectorCurrentUser(stripAttachedImageMarkdown(cleanPrompt))
            firstSentence(curr.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()).ifBlank { "Session ${sId.take(8)}" }
        }
    val sessionHeader = "Session: $sTitle (ID: ${sId.take(8)}, $sTime)"

    return buildString {
        append(sessionHeader)
        append("\n\n")

        var first = true
        var lastUser: String? = null
        for (turn in turns) {
            when (turn) {
                is ChatDisplayTurn.TextTurn -> {
                    val rawPrompt = turn.log.promptText.orEmpty()
                    val prompt = inspectorCurrentUser(rawPrompt)
                    val repeated = hidesContinuationUser(lastUser?.let { "User: $it" }, rawPrompt)

                    val rawResponse = redactInlineDataPayloads(turn.log.responseText.orEmpty())
                    val response = if (rawTokens) {
                        rawResponse
                    } else {
                        val (_, cleanResponse) = splitThinkingTrace(rawResponse)
                        cleanResponse.trim()
                    }

                    val modelSpeaker =
                        turn.log.routeUsed
                            .replace("(Local CPU)", "")
                            .replace("(Local NPU)", "")
                            .replace("(Local)", "")
                            .replace("Local ", "")
                            .trim()
                            .ifBlank { "Assistant" }

                    if (prompt.isNotBlank() && !repeated) {
                        if (!first) append("\n\n")
                        append("User:\n$prompt")
                        first = false
                        lastUser = prompt
                    }
                    if (response.isNotBlank()) {
                        if (!first) append("\n\n")
                        append("$modelSpeaker:\n$response")
                        first = false
                    }
                }

                is ChatDisplayTurn.ToolTurn -> {
                    val name = turn.log.routeUsed.removePrefix(AuditRetention.TOOL_ROUTE_PREFIX).ifBlank { "tool" }
                    val call = turn.log.promptText.orEmpty().trim()
                    val result = redactInlineDataPayloads(turn.log.responseText.orEmpty()).trim()
                    if (!first) append("\n\n")
                    append("Tool: $name")
                    if (call.isNotBlank()) append("\n").append(call)
                    if (result.isNotBlank()) append("\n").append(result)
                    first = false
                }

                is ChatDisplayTurn.VoiceTurn -> {
                    val primary = turn.chunks.firstOrNull() ?: continue
                    val isTts = primary.modality.trim().equals("TTS", ignoreCase = true)
                    val speaker =
                        if (isTts) {
                            primary.routeUsed
                                .replace("(Local CPU)", "")
                                .replace("(Local NPU)", "")
                                .replace("(Local)", "")
                                .replace("Local ", "")
                                .trim()
                                .ifBlank { "TTS" }
                        } else {
                            "User Voice"
                        }
                    val spokenText =
                        if (isTts) {
                            turn.chunks.mapNotNull { it.promptText?.trim()?.takeIf { t -> t.isNotEmpty() } }.joinToString(" ")
                        } else {
                            (primary.responseText ?: primary.promptText ?: "")
                                .trim()
                                .takeIf { !it.startsWith("data:audio", ignoreCase = true) }
                                ?: (primary.promptText ?: "").trim()
                        }
                    if (spokenText.isNotBlank()) {
                        if (!first) append("\n\n")
                        append("$speaker:\n$spokenText")
                        first = false
                    }
                }
            }
        }
    }
}

fun shortModelTag(routeUsed: String): String {
    var cleaned = routeUsed.trim()
    val paren = cleaned.indexOf('(')
    if (paren >= 0) cleaned = cleaned.substring(0, paren).trimEnd()
    cleaned = cleaned.replace("Local ", "", ignoreCase = true).trim()
    return if (cleaned.length > 36) cleaned.take(33) + "…" else cleaned.ifBlank { "Voice" }
}

fun formatAuditTokensPerSec(
    tokens: Int,
    durationMs: Long,
): String = if (durationMs > 0L && tokens > 0) {
    String.format(Locale.US, "%.1f t/s", (tokens * 1000.0) / durationMs)
} else {
    "N/A"
}

/**
 * Hub-local WAV behind an audit row's typed `audioUri` column, or null when the row has no audio
 * or the file has expired. Only absolute `file://` URIs (or absolute paths) resolve.
 */
fun auditAudioFile(audioUri: String?): File? {
    val path = audioUri?.trim()?.removePrefix("file://").orEmpty()
    if (path.isEmpty()) return null
    return File(path).takeIf { it.isAbsolute && it.isFile }
}

/**
 * Split model output into (thinking, visibleAnswer).
 * Tolerates mangled think tags: missing `>`, unclosed blocks, odd casing,
 * leftover fragments like `<think` / `</think`, and `<redacted_reasoning>`.
 * When the visible answer is empty but CoT contains a trailing answer-like
 * paragraph (some models park the reply inside think), promote that tail.
 * Last resort: promote the whole think body so Inspector is not blank.
 */
fun splitThinkingTrace(raw: String): Pair<String?, String> {
    if (raw.isBlank()) return null to raw

    val openRegex = Regex("""<\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>""", RegexOption.IGNORE_CASE)
    val openMangled = Regex("""<\s*(?:think(?:ing)?|redacted_reasoning)\b(?![^>]*>)""", RegexOption.IGNORE_CASE)
    val closeRegex = Regex("""<\s*/\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>""", RegexOption.IGNORE_CASE)
    val closeMangled = Regex("""<\s*/\s*(?:think(?:ing)?|redacted_reasoning)\b""", RegexOption.IGNORE_CASE)
    val scrubRegex = Regex("""<\s*/?\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>?""", RegexOption.IGNORE_CASE)

    val open = openRegex.find(raw) ?: openMangled.find(raw)
    if (open == null) {
        val cleaned = raw.replace(scrubRegex, "").trim()
        return null to cleaned.ifBlank { raw.trim() }
    }

    val afterOpen = open.range.last + 1
    val rest = raw.substring(afterOpen)
    val close = closeRegex.find(rest) ?: closeMangled.find(rest)

    var thinkingRaw: String
    var answerRaw: String
    if (close != null) {
        thinkingRaw = rest.substring(0, close.range.first)
        answerRaw = rest.substring(close.range.last + 1)
    } else {
        // Unclosed: try to salvage a trailing answer after a blank line inside the block
        val salvaged = salvageAnswerFromThinking(rest)
        if (salvaged != null) {
            thinkingRaw = salvaged.first
            answerRaw = salvaged.second
        } else {
            thinkingRaw = rest
            answerRaw = ""
        }
    }

    var thinking = thinkingRaw.replace(scrubRegex, "").trim().ifBlank { null }
    var answer = answerRaw.replace(scrubRegex, "").trim()
    if (answer.isEmpty() && !thinking.isNullOrBlank()) {
        val salvaged = salvageAnswerFromThinking(thinking)
        if (salvaged != null) {
            thinking = salvaged.first.ifBlank { null }
            answer = salvaged.second
        }
    }
    val prefix = raw.substring(0, open.range.first).replace(scrubRegex, "").trim()
    val visible = listOf(prefix, answer).filter { it.isNotEmpty() }.joinToString("\n").trim()
    return thinking to visible
}

/**
 * Heuristic: last paragraph after a blank line (or after "Answer:" / "Final:")
 * is treated as the spoken/visible answer when models bury it inside CoT.
 */
private fun salvageAnswerFromThinking(thinking: String): Pair<String, String>? {
    val markers = Regex("""(?i)(?:^|\n)\s*(?:answer|final(?:\s+answer)?|response)\s*[:\-–—]\s*""")
    val marker = markers.findAll(thinking).lastOrNull()
    if (marker != null) {
        val before = thinking.substring(0, marker.range.first).trim()
        val after = thinking.substring(marker.range.last + 1).trim()
        if (after.length >= 8) return before to after
    }
    val parts = thinking.split(Regex("\n\\s*\n"))
    if (parts.size >= 2) {
        val tail = parts.last().trim()
        val head = parts.dropLast(1).joinToString("\n\n").trim()
        // Prefer promoting a reasonably long trailing paragraph that does not look like meta-CoT
        if (tail.length >= 24 && !tail.startsWith("Let me", ignoreCase = true) &&
            !tail.startsWith("I need", ignoreCase = true) &&
            !tail.startsWith("The user", ignoreCase = true)
        ) {
            return head to tail
        }
    }
    // Last resort: promote entire CoT as visible answer (Inspector / voice audit)
    val trimmed = thinking.trim()
    return if (trimmed.length >= 8) "" to trimmed else null
}

/**
 * Strips redundant leading "Thinking Process:" headings and subsequent blank lines
 * from model CoT output when formatting the thinking bubble, while preserving them
 * in raw response token mode.
 */
fun stripLeadingThinkingHeader(text: String): String {
    if (text.isBlank()) return text
    // Matches "Thinking Process:" line (with optional markdown/hashes) followed by newlines
    val lineRegex = Regex("""^\s*(?:#+\s*|\*+|_*)?Thinking\s+Process[:\-–—]?\s*(?:\*+|_*)?\s*(?:\r?\n)+""", RegexOption.IGNORE_CASE)
    val match = lineRegex.find(text)
    if (match != null) {
        return text.substring(match.range.last + 1).trimStart()
    }
    // Also handle inline prefix like "Thinking Process: " at the very beginning
    val inlineRegex = Regex("""^\s*(?:#+\s*|\*+|_*)?Thinking\s+Process[:\-–—]\s*(?:\*+|_*)?\s*""", RegexOption.IGNORE_CASE)
    val inlineMatch = inlineRegex.find(text)
    if (inlineMatch != null) {
        return text.substring(inlineMatch.range.last + 1).trimStart()
    }
    return text
}
