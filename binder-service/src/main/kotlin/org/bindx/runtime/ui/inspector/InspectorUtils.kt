package org.bindx.runtime.ui.inspector

import org.bindx.runtime.data.db.InferenceAuditLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    val cleanCurrent = if (rawUserPrompt.startsWith("User: ")) {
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
            val key = if (log.sessionId.isNotBlank()) {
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

        val sessions = sessionMap.map { (sId, sLogs) ->
            val firstLog = sLogs.first()
            val lastLog = sLogs.last()

            // Prefer TEXT_LLM user text for list titles; STT data:audio URIs are useless previews.
            val previewSource = sLogs.firstOrNull {
                val m = it.modality.trim().uppercase()
                m != "STT" && m != "TTS" && !it.promptText.isNullOrBlank() &&
                    !it.promptText!!.startsWith("data:audio", ignoreCase = true)
            } ?: sLogs.firstOrNull {
                it.modality.trim().equals("STT", ignoreCase = true) &&
                    !it.responseText.isNullOrBlank()
            } ?: firstLog

            val rawPrompt = when {
                previewSource.modality.trim().equals("STT", ignoreCase = true) ->
                    previewSource.responseText ?: "Voice turn"
                else -> previewSource.promptText ?: "Conversation"
            }
            val cleanPrompt = if (rawPrompt.startsWith("System: ")) {
                val after = rawPrompt.substringAfter("\n\n")
                if (after.isNotBlank()) after else rawPrompt
            } else rawPrompt

            val (_, cleanTurnPrompt) = parsePromptContext(cleanPrompt)
            val preview = cleanTurnPrompt.replace("\n", " ").trim()
                .let { if (it.startsWith("data:audio", ignoreCase = true)) "" else it }
            val truncatedPreview = if (preview.length > 60) preview.take(57) + "..." else preview

            SessionAuditRollup(
                sessionId = sId,
                packageName = pkg,
                appName = appName,
                startTimestamp = firstLog.timestamp,
                lastTimestamp = lastLog.timestamp,
                messageCount = sLogs.size,
                promptPreview = truncatedPreview.ifBlank { "Session ${sId.take(8)}" },
                totalTokens = sLogs.sumOf { (it.promptTokens + it.completionTokens).toLong() },
                logs = sLogs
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
                sessions = sessions
            )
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

fun formatDateTime(timestamp: Long): String {
    return SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()).format(Date(timestamp))
}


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
        val precedingStt: InferenceAuditLog? = null
    ) : ChatDisplayTurn()

    /** Orphan STT/TTS not attached to a text turn (still shown unless voice chrome hidden). */
    data class VoiceTurn(val chunks: List<InferenceAuditLog>) : ChatDisplayTurn()
}

fun coalesceSessionLogsForChat(
    logs: List<InferenceAuditLog>,
    hideVoiceChrome: Boolean = false
): List<ChatDisplayTurn> {
    if (logs.isEmpty()) return emptyList()
    val sorted = logs.sortedBy { it.timestamp }
    val out = mutableListOf<ChatDisplayTurn>()
    var pendingStt: InferenceAuditLog? = null
    var i = 0
    while (i < sorted.size) {
        val log = sorted[i]
        val mod = log.modality.trim().uppercase()
        when (mod) {
            "STT" -> {
                pendingStt = log
                i++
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
                    // Attach / append TTS onto the preceding text turn (same chat session)
                    out[out.lastIndex] = last.copy(ttsChunks = last.ttsChunks + group)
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
                        precedingStt = pendingStt
                    )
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

fun shortModelTag(routeUsed: String): String {
    var cleaned = routeUsed.trim()
    val paren = cleaned.indexOf('(')
    if (paren >= 0) cleaned = cleaned.substring(0, paren).trimEnd()
    cleaned = cleaned.replace("Local ", "", ignoreCase = true).trim()
    return if (cleaned.length > 36) cleaned.take(33) + "â€¦" else cleaned.ifBlank { "Voice" }
}


fun formatAuditTokensPerSec(tokens: Int, durationMs: Long): String {
    return if (durationMs > 0L && tokens > 0) {
        String.format(Locale.US, "%.1f t/s", (tokens * 1000.0) / durationMs)
    } else {
        "N/A"
    }
}

fun extractAudioPathHints(responseText: String?): List<String> {
    if (responseText.isNullOrBlank()) return emptyList()
    val out = mutableListOf<String>()
    val marker = "file:"
    var idx = 0
    while (true) {
        val at = responseText.indexOf(marker, idx, ignoreCase = true)
        if (at < 0) break
        var start = at + marker.length
        while (start < responseText.length && responseText[start].isWhitespace()) start++
        var end = start
        while (end < responseText.length) {
            val c = responseText[end]
            if (c == ']' || c == ',') break
            end++
        }
        val path = responseText.substring(start, end).trim()
        if (path.isNotEmpty()) out.add(path)
        idx = end.coerceAtLeast(at + marker.length)
    }
    if (responseText.contains("data:audio")) out.add(responseText)
    return out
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
    val markers = Regex("""(?i)(?:^|\n)\s*(?:answer|final(?:\s+answer)?|response)\s*[:\-â€“â€”]\s*""")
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
