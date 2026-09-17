package org.bindx.runtime.ui.inspector

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.data.db.InferenceAuditLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NormalChatTurnItem(
    log: InferenceAuditLog,
    hideThinkingTraces: Boolean,
    hideSystemPrompts: Boolean,
    ttsChunks: List<InferenceAuditLog> = emptyList(),
    precedingStt: InferenceAuditLog? = null,
    /** Voice filter: expanded model/meta/transcript panel only. */
    showVoiceDetails: Boolean = false
) {
    // 1. Separate System Prompt from User Prompt
    var showHiddenSystem by remember { mutableStateOf(false) }
    var isPreviousContextExpanded by remember { mutableStateOf(false) }

    val rawPrompt = log.promptText ?: ""
    val hasSystemInPrompt = rawPrompt.startsWith("System: ")
    val systemText = if (!log.systemPrompt.isNullOrBlank()) {
        log.systemPrompt
    } else if (hasSystemInPrompt) {
        rawPrompt.substringAfter("System: ").substringBefore("\n\n").trim()
    } else null

    val rawUserPrompt = if (hasSystemInPrompt && rawPrompt.contains("\n\n")) {
        rawPrompt.substringAfter("\n\n").trim()
    } else rawPrompt

    val (previousContext, currentPrompt) = parsePromptContext(rawUserPrompt)

    // 2. Separate Thinking Traces from AI Response (tolerates mangled/unclosed Gemma tags)
    var showHiddenThinking by remember { mutableStateOf(false) }
    val rawResponse = log.responseText ?: ""
    val (thinkingText, cleanResponse) = remember(rawResponse) { splitThinkingTrace(rawResponse) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF10151C), RoundedCornerShape(10.dp))
            .border(BorderStroke(1.dp, Color(0xFF1E2836)), RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // A. Optional System Prompt (if present)
        if (!systemText.isNullOrBlank()) {
            if (hideSystemPrompts && !showHiddenSystem) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFF1C2530),
                    border = BorderStroke(1.dp, Color(0xFF2C394A)),
                    modifier = Modifier.clickable { showHiddenSystem = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = null, tint = Color(0xFF80D8FF), modifier = Modifier.size(12.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("System Instructions (${systemText.length} chars) - Tap to reveal", fontSize = 10.sp, color = Color(0xFF80D8FF))
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFF1B2633),
                    border = BorderStroke(1.dp, Color(0xFF334458)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { if (hideSystemPrompts) showHiddenSystem = false }
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Settings, contentDescription = null, tint = Color(0xFF80D8FF), modifier = Modifier.size(13.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("System Prompt", fontWeight = FontWeight.Bold, fontSize = 10.sp, color = Color(0xFF80D8FF))
                            }
                            if (hideSystemPrompts) {
                                Text("Tap to collapse", fontSize = 9.sp, color = Color.Gray)
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(systemText, fontSize = 11.sp, color = Color(0xFFCFD8DC))
                    }
                }
            }
        }

        // B. Previous Context from Other Model (Collapsed by default, expandable to inspect full history)
        if (!previousContext.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFF131D28),
                border = BorderStroke(1.dp, Color(0xFF223244)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { isPreviousContextExpanded = !isPreviousContextExpanded }
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f, fill = false)
                        ) {
                            Icon(
                                Icons.Default.History,
                                contentDescription = null,
                                tint = Color(0xFF90CAF9),
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "(Previous context from other model)",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp,
                                color = Color(0xFF90CAF9)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (isPreviousContextExpanded) "Tap to collapse" else "Tap to expand",
                                fontSize = 10.sp,
                                color = Color(0xFF78909C)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                imageVector = if (isPreviousContextExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = Color(0xFF78909C),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    if (isPreviousContextExpanded) {
                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider(color = Color(0xFF223244))
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = previousContext,
                            fontSize = 11.sp,
                            color = Color(0xFFCFD8DC),
                            lineHeight = 16.sp
                        )
                    }
                }
            }
        }

        // C. User Prompt Bubble (Right-biased normal chat bubble)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = 14.dp, bottomEnd = 2.dp),
                color = Color(0xFF1B3A57),
                border = BorderStroke(1.dp, Color(0xFF2C537A)),
                modifier = Modifier.widthIn(max = 280.dp)
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "User",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF80D8FF),
                        modifier = Modifier.padding(bottom = 2.dp)
                    )
                    InspectorRichMediaContent(
                        text = currentPrompt.ifBlank { "(No prompt text recorded)" },
                        modality = log.modality,
                        baseTextColor = Color.White
                    )
                    // User-turn STT: always attach chrome when coalesce found a preceding STT row.
                    // Speak bar when mic WAV exists; otherwise show retention hint (Keep user voice).
                    if (precedingStt != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        SttVoiceChrome(
                            stt = precedingStt,
                            showDetails = showVoiceDetails
                        )
                    }
                }
            }
        }

        // C. Assistant Response Bubble (Left-biased normal chat bubble)
        Surface(
            shape = RoundedCornerShape(topStart = 2.dp, topEnd = 14.dp, bottomStart = 14.dp, bottomEnd = 14.dp),
            color = Color(0xFF152019),
            border = BorderStroke(1.dp, Color(0xFF223629)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                // Assistant Header with Hub mesh icon & route
                val isCloud = log.routeUsed.contains("Cloud", ignoreCase = true) ||
                        log.routeUsed.contains("Internet", ignoreCase = true) ||
                        log.routeUsed.contains("Gateway", ignoreCase = true)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = if (isCloud) Color(0xFF3E2723) else Color(0xFF203828),
                            modifier = Modifier.size(16.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.Hub,
                                    contentDescription = null,
                                    tint = if (isCloud) Color(0xFFFFB74D) else Color(0xFF00E676),
                                    modifier = Modifier.size(10.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isCloud) log.routeUsed else log.routeUsed.replace("Local ", ""),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isCloud) Color(0xFFFFB74D) else Color(0xFF81C784),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(log.timestamp)),
                        fontSize = 10.sp,
                        color = Color(0xFF78909C)
                    )
                }

                // Optional Thinking Trace
                if (!thinkingText.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    if (hideThinkingTraces && !showHiddenThinking) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFF1E2830),
                            border = BorderStroke(1.dp, Color(0xFF2C3946)),
                            modifier = Modifier.clickable { showHiddenThinking = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Psychology, contentDescription = null, tint = Color(0xFFFFD54F), modifier = Modifier.size(12.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Thinking Process (${thinkingText.length} chars) - Tap to reveal", fontSize = 10.sp, color = Color(0xFFFFD54F))
                            }
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFF141C22),
                            border = BorderStroke(1.dp, Color(0xFF263644)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { if (hideThinkingTraces) showHiddenThinking = false }
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Psychology, contentDescription = null, tint = Color(0xFFFFD54F), modifier = Modifier.size(12.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Thinking Process", fontWeight = FontWeight.Bold, fontSize = 10.sp, color = Color(0xFFFFD54F))
                                    }
                                    if (hideThinkingTraces) {
                                        Text("Tap to collapse", fontSize = 9.sp, color = Color.Gray)
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(thinkingText, fontSize = 11.sp, color = Color(0xFFB0BEC5), lineHeight = 15.sp)
                            }
                        }
                    }
                }

                // Main AI Response Content (With Rich Media Support for Images & Audio)
                Spacer(modifier = Modifier.height(6.dp))
                InspectorRichMediaContent(
                    text = cleanResponse.ifBlank { if (rawResponse.isBlank()) "(No response text)" else "(Response generated via streaming)" },
                    modality = log.modality,
                    baseTextColor = Color(0xFFE8F5E9)
                )

                // Footer metrics: duration, speed, token counts
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = Color(0xFF1E3024))
                Spacer(modifier = Modifier.height(6.dp))

                val tokensPerSec = if (log.durationMs > 0 && log.completionTokens > 0) {
                    String.format(Locale.US, "%.1f t/s", (log.completionTokens * 1000f) / log.durationMs)
                } else null

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "â±ï¸ ${log.durationMs}ms" + (if (tokensPerSec != null) " â€¢ âš¡ $tokensPerSec" else ""),
                        fontSize = 10.sp,
                        color = Color(0xFF81C784)
                    )
                    Text(
                        text = "Tokens: ${log.promptTokens} in / ${log.completionTokens} out",
                        fontSize = 10.sp,
                        color = Color(0xFF78909C)
                    )
                }

                // Speak bar always when TTS/STT attached; Voice filter only toggles details.
                if (ttsChunks.isNotEmpty() || precedingStt != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(color = Color(0xFF1E3024))
                    Spacer(modifier = Modifier.height(6.dp))
                    VoiceChromeRow(
                        ttsChunks = ttsChunks,
                        precedingStt = null,
                        showDetails = showVoiceDetails
                    )
                }
            }
        }
    }
}



/**
 * Compact TTS/STT row when not attached to a text turn.
 * Text-first: transcript/spoken text + chat-style speaker + optional details.
 */
@Composable
fun CompactVoiceTurnItem(
    chunks: List<InferenceAuditLog>,
    showVoiceDetails: Boolean = true
) {
    if (chunks.isEmpty()) return
    val primary = chunks.first()
    val isTts = primary.modality.trim().equals("TTS", ignoreCase = true)
    val spokenText = if (isTts) {
        chunks.mapNotNull { it.promptText?.trim()?.takeIf { t -> t.isNotEmpty() } }.joinToString(" ")
    } else {
        (primary.responseText ?: primary.promptText ?: "").trim()
            .takeIf { !it.startsWith("[WAV", ignoreCase = true) && !it.startsWith("data:audio", ignoreCase = true) }
            ?: (primary.promptText ?: "").trim()
    }
    val bg = if (isTts) Color(0xFF152019) else Color(0xFF152029)
    val border = if (isTts) Color(0xFF223629) else Color(0xFF223244)
    val alignEnd = !isTts
    val timeLabel = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(primary.timestamp))

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = bg,
            border = BorderStroke(1.dp, border),
            modifier = Modifier.widthIn(max = 340.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                if (spokenText.isNotBlank()) {
                    Text(
                        text = spokenText,
                        fontSize = 13.sp,
                        color = if (isTts) Color(0xFFE8F5E9) else Color.White,
                        lineHeight = 18.sp
                    )
                } else {
                    Text(
                        text = if (isTts) "(Spoken audio)" else "(Voice input)",
                        fontSize = 12.sp,
                        color = Color.Gray
                    )
                }

                if (!isTts) {
                    val sttHint = primary.promptText.orEmpty()
                    if (extractAudioPathHints(sttHint).isNotEmpty() || sttHint.contains("data:audio")) {
                        Spacer(modifier = Modifier.height(6.dp))
                        InspectorAudioPlayerCard(modality = "STT", audioText = sttHint)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                if (isTts) {
                    VoiceChromeRow(
                        ttsChunks = chunks,
                        precedingStt = null,
                        showDetails = showVoiceDetails
                    )
                } else {
                    VoiceChromeRow(
                        ttsChunks = emptyList(),
                        precedingStt = primary,
                        showDetails = showVoiceDetails
                    )
                }
                if (!showVoiceDetails) {
                    Text(
                        timeLabel,
                        fontSize = 10.sp,
                        color = Color(0xFF78909C),
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun VoiceChromeRow(
    ttsChunks: List<InferenceAuditLog>,
    precedingStt: InferenceAuditLog?,
    showDetails: Boolean = false
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (ttsChunks.isNotEmpty()) {
            TtsVoiceChrome(ttsChunks = ttsChunks, showDetails = showDetails)
        }
        if (precedingStt != null) {
            SttVoiceChrome(stt = precedingStt, showDetails = showDetails)
        }
    }
}

@Composable
fun TtsVoiceChrome(
    ttsChunks: List<InferenceAuditLog>,
    showDetails: Boolean
) {
    if (ttsChunks.isEmpty()) return
    val hints = ttsChunks.flatMap { extractAudioPathHints(it.responseText) }
    val model = shortModelTag(ttsChunks.first().routeUsed)
    val totalMs = ttsChunks.sumOf { it.durationMs }
    val totalTok = ttsChunks.sumOf { it.completionTokens }
    // Voice OFF: speak/replay only. Voice ON: model + expanded meta (no second tap).
    if (showDetails) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Icon(
                    Icons.Default.RecordVoiceOver,
                    contentDescription = null,
                    tint = Color(0xFF81C784),
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    "TTS Â· $model",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF81C784),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            InspectorSpeakBar(
                audioHints = hints.ifEmpty { ttsChunks.mapNotNull { it.responseText } }
            )
        }
        val avgLabel = if (ttsChunks.size > 1) "Avg tokens/sec" else "Tokens/sec"
        InspectorVoiceDetailsPanel(
            title = "TTS details",
            accent = Color(0xFF81C784),
            lines = buildList {
                add("Model / route: ${ttsChunks.first().routeUsed}")
                add("Chunks: ${ttsChunks.size}")
                add("Duration: ${totalMs}ms")
                add("$avgLabel: ${formatAuditTokensPerSec(totalTok, totalMs)}")
                ttsChunks.forEachIndexed { idx, c ->
                    val spoken = (c.promptText ?: "").trim()
                    add("Chunk ${idx + 1}: ${c.durationMs}ms Â· ${formatAuditTokensPerSec(c.completionTokens, c.durationMs)}")
                    if (spoken.isNotEmpty()) add("  text: $spoken")
                    extractAudioPathHints(c.responseText).forEach { add("  file: $it") }
                }
            }
        )
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            InspectorSpeakBar(
                audioHints = hints.ifEmpty { ttsChunks.mapNotNull { it.responseText } }
            )
        }
    }
}

@Composable
fun SttVoiceChrome(
    stt: InferenceAuditLog,
    showDetails: Boolean
) {
    val hints = extractAudioPathHints(stt.promptText) + extractAudioPathHints(stt.responseText)
    val hasReplay = hints.isNotEmpty()
    if (!showDetails && !hasReplay) return
    val model = shortModelTag(stt.routeUsed)
    if (showDetails) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Icon(
                    Icons.Default.Mic,
                    contentDescription = null,
                    tint = Color(0xFF80D8FF),
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    "STT Â· $model",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF80D8FF),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (hasReplay) {
                InspectorSpeakBar(audioHints = hints, accent = Color(0xFF80D8FF))
            }
        }
        val transcript = (stt.responseText ?: "").trim()
        val retainedNote = if (hasReplay) {
            "User voice WAV retained (Settings â†’ Keep user voice)."
        } else {
            "No mic WAV on Hub. Enable Settings â†’ Keep user voice to retain replayable audio."
        }
        InspectorVoiceDetailsPanel(
            title = "STT details",
            accent = Color(0xFF80D8FF),
            lines = buildList {
                add("Model / route: ${stt.routeUsed}")
                add("Duration: ${stt.durationMs}ms")
                add("Tokens/sec: ${formatAuditTokensPerSec(stt.completionTokens, stt.durationMs)}")
                add("Prompt tokens: ${stt.promptTokens} Â· Completion tokens: ${stt.completionTokens}")
                if (transcript.isNotEmpty()) add("Transcript: $transcript")
                hints.forEach { add("file: $it") }
                add("Note: $retainedNote")
            }
        )
    } else if (hasReplay) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            InspectorSpeakBar(audioHints = hints, accent = Color(0xFF80D8FF))
        }
    }
}
