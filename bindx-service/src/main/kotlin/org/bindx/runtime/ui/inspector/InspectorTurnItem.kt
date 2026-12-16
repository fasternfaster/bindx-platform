package org.bindx.runtime.ui.inspector

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.bindx.runtime.common.ui.MathSymbolFormatter
import org.bindx.runtime.common.ui.markdown.CommonMarkdownRenderer
import org.bindx.runtime.common.ui.selection.ConversationalClipboardManager
import org.bindx.runtime.data.db.AppliedImageGenSettings
import org.bindx.runtime.data.db.InferenceAuditLog

@Composable
fun NormalChatTurnItem(
    log: InferenceAuditLog,
    hideThinkingTraces: Boolean,
    hideSystemPrompts: Boolean,
    ttsChunks: List<InferenceAuditLog> = emptyList(),
    precedingStt: InferenceAuditLog? = null,
    /** Voice filter: expanded model/meta/transcript panel only. */
    showVoiceDetails: Boolean = false,
    sessionId: String? = null,
    sessionHeader: String? = null,
    isSystemPromptSameAsPrevious: Boolean = false,
    hideToolDefinitions: Boolean = true,
    isToolDefinitionsSameAsPrevious: Boolean = false,
    showRawTokens: Boolean = false,
    /** When true, metrics/delete/Fmt-Raw live in transcript dock + filters drawer. */
    dockedChrome: Boolean = false,
    /** A later tool-loop round repeats the same question. Show only the new assistant text. */
    hideUserBubble: Boolean = false,
) {
    // 0. Raw / Unformatted Response Inspection Toggle (INSP-01.2.6)
    var isRawMode by remember(showRawTokens) { mutableStateOf(showRawTokens) }

    // 1. Separate System Prompt from User Prompt
    var isSystemExpanded by remember(hideSystemPrompts) { mutableStateOf(!hideSystemPrompts) }
    var isToolDefsExpanded by remember(hideToolDefinitions) { mutableStateOf(!hideToolDefinitions) }
    var isPreviousContextExpanded by remember { mutableStateOf(false) }

    val rawPrompt = log.promptText ?: ""
    val (scaffoldSystem, rawUserPrompt) = splitSystemScaffold(rawPrompt)
    val systemText = if (!log.systemPrompt.isNullOrBlank()) {
        log.systemPrompt
    } else {
        scaffoldSystem
    }

    val previousContext = parsePromptContext(rawUserPrompt).first
    val currentPrompt = inspectorCurrentUser(rawPrompt)

    // 2. Separate Thinking Traces from AI Response (tolerates mangled/unclosed Gemma tags)
    var isThinkingExpanded by remember(hideThinkingTraces) { mutableStateOf(!hideThinkingTraces) }
    val rawResponse = log.responseText ?: ""
    val (thinkingText, cleanResponse) = remember(rawResponse) { splitThinkingTrace(rawResponse) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF10151C), RoundedCornerShape(10.dp))
            .border(BorderStroke(1.dp, Color(0xFF1E2836)), RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // A. Optional System Prompt (if present and not identical to previous turn in session)
        if (!systemText.isNullOrBlank() && !isSystemPromptSameAsPrevious) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color(0xFF1B2633),
                border = BorderStroke(1.dp, Color(0xFF334458)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    DisableSelection {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { isSystemExpanded = !isSystemExpanded },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Settings, contentDescription = null, tint = Color(0xFF80D8FF), modifier = Modifier.size(13.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("System Prompt (${systemText.length} chars)", fontWeight = FontWeight.SemiBold, fontSize = 11.sp, color = Color(0xFF80D8FF))
                            }
                            Icon(
                                if (isSystemExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (isSystemExpanded) "Collapse" else "Expand",
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    if (isSystemExpanded) {
                        Spacer(modifier = Modifier.height(6.dp))
                        val taggedSystem = remember(log.id, systemText, sessionId) {
                            ConversationalClipboardManager.tagBubbleText(
                                bubbleId = "sys_${log.id}",
                                speakerLabel = "System Prompt",
                                sessionId = sessionId,
                                sessionHeader = sessionHeader,
                                text = inspectorSafeText(systemText),
                            )
                        }
                        Text(taggedSystem, fontSize = 11.sp, color = Color(0xFFCFD8DC))
                    }
                }
            }
        }

        // A2. Optional Tool Definitions (when offered on this turn and not identical to previous turn)
        val rawTools = log.toolsJson
        if (!rawTools.isNullOrBlank() && !isToolDefinitionsSameAsPrevious) {
            val parsedDefs = remember(rawTools) { parseInspectorToolDefinitions(rawTools) }
            val headerTitle = if (parsedDefs.isNotEmpty()) {
                "Tool Definitions (${parsedDefs.size} · ${rawTools.length} chars)"
            } else {
                "Tool Definitions (${rawTools.length} chars)"
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color(0xFF152326),
                border = BorderStroke(1.dp, Color(0xFF2B464B)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    DisableSelection {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { isToolDefsExpanded = !isToolDefsExpanded },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Code, contentDescription = null, tint = Color(0xFF80CBC4), modifier = Modifier.size(13.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(headerTitle, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, color = Color(0xFF80CBC4))
                            }
                            Icon(
                                if (isToolDefsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (isToolDefsExpanded) "Collapse" else "Expand",
                                tint = Color(0xFF80CBC4),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    if (isToolDefsExpanded) {
                        Spacer(modifier = Modifier.height(6.dp))
                        if (isRawMode || parsedDefs.isEmpty()) {
                            Text(
                                text = remember(rawTools) { prettyPrintToolsJson(rawTools) },
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFCFD8DC),
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                parsedDefs.forEachIndexed { idx, def ->
                                    if (idx > 0) {
                                        HorizontalDivider(color = Color(0xFF23393D))
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = def.compactSignature(),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            fontFamily = FontFamily.Monospace,
                                            color = Color(0xFF80CBC4),
                                        )
                                        if (def.description.isNotBlank()) {
                                            Text(
                                                text = def.description,
                                                fontSize = 11.sp,
                                                color = Color(0xFFCFD8DC),
                                            )
                                        }
                                        def.params.forEach { param ->
                                            val reqLabel = if (param.required) ", required" else ""
                                            val descPart = if (param.description.isNotBlank()) ": ${param.description}" else ""
                                            Text(
                                                text = "• ${param.name} (${param.type}$reqLabel)$descPart",
                                                fontSize = 10.sp,
                                                color = Color(0xFFB0BEC5),
                                                modifier = Modifier.padding(start = 8.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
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
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    DisableSelection {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { isPreviousContextExpanded = !isPreviousContextExpanded },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f, fill = false),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF1B2836),
                                    modifier = Modifier.size(16.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Default.History,
                                            contentDescription = null,
                                            tint = Color(0xFF80D8FF),
                                            modifier = Modifier.size(10.dp),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Previous Context (${previousContext.length} chars)",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF80D8FF),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                if (isPreviousContextExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    if (isPreviousContextExpanded) {
                        Spacer(modifier = Modifier.height(6.dp))
                        val taggedContext = remember(log.id, previousContext, sessionId) {
                            ConversationalClipboardManager.tagBubbleText(
                                bubbleId = "ctx_${log.id}",
                                speakerLabel = "Previous Context",
                                sessionId = sessionId,
                                sessionHeader = sessionHeader,
                                text = inspectorSafeText(previousContext),
                            )
                        }
                        Text(
                            text = taggedContext,
                            fontSize = 11.sp,
                            color = Color(0xFFCFD8DC),
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        }

        // C. User Prompt Bubble (Right-biased normal chat bubble)
        val hasAttachedImage = log.attachmentUri != null ||
            currentPrompt.contains("![") ||
            (log.promptText?.contains("![") == true)
        if (!hideUserBubble) {
            val userPromptToRender = if (log.attachmentUri != null && !currentPrompt.contains("![")) {
                if (currentPrompt.isBlank() || currentPrompt == "(No prompt text recorded)") {
                    "![Attached Image](${log.attachmentUri})"
                } else {
                    "![Attached Image](${log.attachmentUri})\n\n$currentPrompt"
                }
            } else {
                currentPrompt.ifBlank { "(No prompt text recorded)" }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Surface(
                    shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = 14.dp, bottomEnd = 2.dp),
                    color = Color(0xFF1B3A57),
                    border = BorderStroke(1.dp, Color(0xFF2C537A)),
                    modifier = Modifier.widthIn(max = if (hasAttachedImage) 340.dp else 280.dp),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        DisableSelection {
                            Text(
                                text = "User",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF80D8FF),
                                modifier = Modifier.padding(bottom = 2.dp),
                            )
                        }
                        InspectorRichMediaContent(
                            text = userPromptToRender,
                            modality = log.modality,
                            audioUri = log.audioUri.takeIf { log.modality.trim().equals("STT", ignoreCase = true) },
                            baseTextColor = Color.White,
                            bubbleId = "user_${log.id}",
                            speakerLabel = "User",
                            sessionId = sessionId,
                            sessionHeader = sessionHeader,
                            // INSP-06.1: attachment metadata for Info (i); RichMedia also falls back from URL.
                            detailLines = if (hasAttachedImage) {
                                inspectorAttachmentDetailLines(log.attachmentUri.orEmpty(), "")
                            } else {
                                emptyList()
                            },
                        )
                        // User-turn STT: always attach chrome when coalesce found a preceding STT row.
                        // Speak bar when mic WAV exists; otherwise show retention hint (Keep user voice).
                        if (precedingStt != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            DisableSelection {
                                SttVoiceChrome(
                                    stt = precedingStt,
                                    showDetails = showVoiceDetails,
                                )
                            }
                        }
                    }
                }
            }
        }

        // C. Assistant Response Bubble (Left-biased normal chat bubble)
        Surface(
            shape = RoundedCornerShape(topStart = 2.dp, topEnd = 14.dp, bottomStart = 14.dp, bottomEnd = 14.dp),
            color = Color(0xFF152019),
            border = BorderStroke(1.dp, Color(0xFF223629)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                // Assistant Header with Hub mesh icon & route
                val isCloud = log.routeUsed.contains("Cloud", ignoreCase = true) ||
                    log.routeUsed.contains("Internet", ignoreCase = true) ||
                    log.routeUsed.contains("Gateway", ignoreCase = true)
                DisableSelection {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = if (isCloud) Color(0xFF3E2723) else Color(0xFF203828),
                                modifier = Modifier.size(16.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.Hub,
                                        contentDescription = null,
                                        tint = if (isCloud) Color(0xFFFFB74D) else Color(0xFF00E676),
                                        modifier = Modifier.size(10.dp),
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
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(log.timestamp)),
                            fontSize = 10.sp,
                            color = Color(0xFF78909C),
                        )
                    }
                }

                val cleanModel = log.routeUsed.replace("Local ", "").trim().ifBlank { "Assistant" }
                val isImageTurn = log.modality.equals("TEXT_TO_IMAGE", ignoreCase = true) ||
                    log.modality.equals("IMAGE_GENERATION", ignoreCase = true)

                if (isRawMode) {
                    // Raw, unformatted token response view (INSP-01.2.6)
                    val rawDisplay = rawResponse.ifBlank { log.imageUri.orEmpty() }
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFF0F171E),
                        border = BorderStroke(1.dp, Color(0xFF263238)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "RAW RESPONSE TOKENS",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFFB74D),
                                    letterSpacing = 0.5.sp,
                                )
                                Text(
                                    text = "${rawDisplay.length} chars",
                                    fontSize = 9.sp,
                                    color = Color(0xFF78909C),
                                )
                            }
                            // Never lay out inline Base64 / multi-100 KB text: StaticLayout ANRs on large payloads.
                            val taggedRaw = remember(log.id, rawDisplay, sessionId) {
                                if (rawDisplay.isBlank()) {
                                    androidx.compose.ui.text.AnnotatedString("(No response text recorded)")
                                } else {
                                    ConversationalClipboardManager.tagBubbleText(
                                        bubbleId = "raw_${log.id}",
                                        speakerLabel = cleanModel,
                                        sessionId = sessionId,
                                        sessionHeader = sessionHeader,
                                        text = inspectorSafeText(rawDisplay),
                                    )
                                }
                            }
                            Text(
                                text = taggedRaw,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFECEFF1),
                                lineHeight = 16.sp,
                            )
                        }
                    }
                } else {
                    // Standard Formatted View: Optional Thinking Trace + InspectorRichMediaContent
                    val formattedThinking = remember(thinkingText) {
                        thinkingText?.let { stripLeadingThinkingHeader(it) }
                    }
                    if (!formattedThinking.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF1E1C24),
                            border = BorderStroke(1.dp, Color(0xFF38334C)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                DisableSelection {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { isThinkingExpanded = !isThinkingExpanded },
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                Icons.Default.Psychology,
                                                contentDescription = "Thinking",
                                                tint = Color(0xFFB388FF),
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "Thinking Process (${formattedThinking.length} chars)",
                                                color = Color(0xFFD1C4E9),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                        Icon(
                                            imageVector = if (isThinkingExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                            contentDescription = if (isThinkingExpanded) "Collapse" else "Expand",
                                            tint = Color(0xFF9E9E9E),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                if (isThinkingExpanded) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(vertical = 6.dp),
                                        color = Color(0xFF38334C),
                                        thickness = 0.5.dp,
                                    )
                                    CommonMarkdownRenderer(
                                        markdown = formattedThinking,
                                        baseTextColor = Color(0xFFB0BEC5),
                                        fontSize = 12.sp,
                                        fontStyle = FontStyle.Italic,
                                        modifier = Modifier.padding(top = 2.dp),
                                        tagText = { annotated ->
                                            ConversationalClipboardManager.tagBubbleText(
                                                bubbleId = "think_${log.id}",
                                                speakerLabel = "Thinking Process",
                                                sessionId = sessionId,
                                                sessionHeader = sessionHeader,
                                                text = annotated,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // Main AI Response Content (With Rich Media Support for Images & Audio)
                    Spacer(modifier = Modifier.height(6.dp))
                    val appliedImage = remember(log.id, log.appliedParamsJson) {
                        AppliedImageGenSettings.fromJson(log.appliedParamsJson)
                    }
                    InspectorRichMediaContent(
                        text = if (!log.imageUri.isNullOrBlank()) {
                            cleanResponse
                        } else {
                            cleanResponse.ifBlank { if (rawResponse.isBlank()) "(No response text)" else "(Response generated via streaming)" }
                        },
                        modality = log.modality,
                        audioUri = log.audioUri.takeIf { !log.modality.trim().equals("STT", ignoreCase = true) },
                        imageUri = log.imageUri,
                        baseTextColor = Color(0xFFE8F5E9),
                        bubbleId = "ai_${log.id}",
                        speakerLabel = cleanModel,
                        sessionId = sessionId,
                        sessionHeader = sessionHeader,
                        durationMs = log.durationMs,
                        detailLines = appliedImage?.toDisplayLines().orEmpty(),
                        editSourceUri = appliedImage?.sourceFile,
                        editMaskUri = appliedImage?.maskFile,
                    )
                }

                if (!dockedChrome) {
                    // Footer metrics: duration, speed, token counts
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(color = Color(0xFF1E3024))
                    Spacer(modifier = Modifier.height(6.dp))

                    // Reconstruct TurnMetrics (same phase split as Spoke Chat & BindX Manager: Load, Read, Gen).
                    val appliedJsonObj = remember(log.appliedParamsJson) {
                        try {
                            log.appliedParamsJson?.let { org.json.JSONObject(it) }
                        } catch (_: Exception) {
                            null
                        }
                    }
                    val metrics = remember(log.id, log.appliedParamsJson, log.durationMs, log.promptTokens, log.completionTokens) {
                        org.bindx.runtime.engine.ModelPerfLog.parseTurnMetrics(log)
                    }
                    val thoughtTier = if (appliedJsonObj != null && appliedJsonObj.has("thoughtTier")) appliedJsonObj.optString("thoughtTier") else null
                    val thoughtBudget = appliedJsonObj?.optInt("thoughtBudget", 0) ?: 0
                    val isThoughtOverride = appliedJsonObj?.optBoolean("thoughtAppOverride", false) == true
                    val genTps = if (!isImageTurn && metrics.genTokensPerSec > 0f) {
                        String.format(Locale.US, "%.1f t/s", metrics.genTokensPerSec)
                    } else {
                        null
                    }
                    val timingLabel = buildString {
                        if (isImageTurn) {
                            if (metrics.loadMs > 0L) append("Load: ${metrics.loadMs}ms • ")
                            append("⏱️ ${log.durationMs}ms")
                        } else {
                            if (metrics.apiTimings && metrics.ttftMs > 0L) {
                                append("TTFT: ${metrics.ttftMs}ms • ")
                            } else if (metrics.loadMs > 0L) {
                                append("Load: ${metrics.loadMs}ms • ")
                            }
                            if (metrics.readMs > 0L) {
                                val readTps = if (metrics.readTokensPerSec > 0f) {
                                    String.format(Locale.US, " (%.1f t/s)", metrics.readTokensPerSec)
                                } else {
                                    ""
                                }
                                append("Read: ${metrics.readMs}ms$readTps • ")
                            }
                            append("Gen: ${metrics.genMs}ms")
                            if (genTps != null) append(" • ⚡ $genTps")
                        }
                    }
                    val metricLines = remember(metrics, isImageTurn) {
                        if (isImageTurn) emptyList() else metrics.lines()
                    }

                    DisableSelection {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = timingLabel,
                                    fontSize = 10.sp,
                                    color = Color(0xFF81C784),
                                )
                                if (isImageTurn) {
                                    Text(
                                        text = "Image Generation",
                                        fontSize = 10.sp,
                                        color = Color(0xFF78909C),
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (!isImageTurn) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "Tokens: ${log.promptTokens} in / ${log.completionTokens} out",
                                            fontSize = 10.sp,
                                            color = Color(0xFF78909C),
                                        )
                                        if (thoughtTier != null) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(3.dp),
                                                color = if (isThoughtOverride) Color(0xFF2A1C36) else Color(0xFF1E222A),
                                                border = BorderStroke(0.5.dp, if (isThoughtOverride) Color(0xFFBA68C8) else Color(0xFF455A64)),
                                            ) {
                                                val tierName = when (thoughtTier.lowercase()) {
                                                    "off" -> "Off"
                                                    "low" -> "Low"
                                                    "med" -> "Med"
                                                    "high" -> "High"
                                                    "xhigh" -> "XHigh"
                                                    else -> thoughtTier.replaceFirstChar { it.uppercase() }
                                                }
                                                val label = if (isThoughtOverride) "Thinking: $tierName (App)" else "Thinking: $tierName"
                                                Text(
                                                    text = label,
                                                    fontSize = 9.sp,
                                                    color = if (isThoughtOverride) Color(0xFFCE93D8) else Color(0xFF90A4AE),
                                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                                val auditActions = LocalInspectorAuditActions.current
                                if (auditActions != null) {
                                    InspectorDeleteButton(
                                        contentDescription = "Delete this message from Inspector",
                                        confirmTitle = "Delete message?",
                                        confirmText = "Removes this turn (prompt, response and attached voice/image files) from BindX Inspector history. Spoke apps keep their own copies.",
                                        onConfirm = {
                                            auditActions.deleteLogs(listOf(log) + ttsChunks + listOfNotNull(precedingStt))
                                        },
                                        buttonSize = 22.dp,
                                        iconSize = 13.dp,
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = if (isRawMode) Color(0xFF2A2012) else Color(0xFF1B2836),
                                    border = BorderStroke(1.dp, if (isRawMode) Color(0xFFFFB74D) else Color(0xFF2E4357)),
                                    modifier = Modifier.clickable { isRawMode = !isRawMode },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Code,
                                            contentDescription = if (isRawMode) "Switch to formatted markdown" else "Switch to raw unformatted tokens",
                                            tint = if (isRawMode) Color(0xFFFFB74D) else Color(0xFF80D8FF),
                                            modifier = Modifier.size(11.dp),
                                        )
                                        Text(
                                            text = if (isRawMode) "Raw" else "Fmt",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isRawMode) Color(0xFFFFB74D) else Color(0xFF80D8FF),
                                        )
                                    }
                                }
                            }
                            if (metricLines.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    metricLines.forEach { line ->
                                        Text(
                                            text = line,
                                            fontSize = 9.sp,
                                            color = Color(0xFF90A4AE),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // INSP-06 / INSP-06.1: applied settings live on the image-panel details chevron

                // Speak bar always when TTS/STT attached; Voice filter only toggles details.
                if (ttsChunks.isNotEmpty() || precedingStt != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(color = Color(0xFF1E3024))
                    Spacer(modifier = Modifier.height(6.dp))
                    DisableSelection {
                        VoiceChromeRow(
                            ttsChunks = ttsChunks,
                            precedingStt = null,
                            showDetails = showVoiceDetails,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Compact TTS/STT row when not attached to a text turn.
 * Text-first: transcript/spoken text + chat-style speaker + optional details.
 */

/** One tool call and its result. Hiding the Tools filter omits the whole turn. */
@Composable
internal fun ToolAuditTurnItem(
    log: InferenceAuditLog,
    sessionId: String? = null,
    sessionHeader: String? = null,
) {
    val name = log.routeUsed.removePrefix("Tool / ").ifBlank { "tool" }
    val arguments = log.promptText.orEmpty().trim()
    val result = log.responseText.orEmpty().trim()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF10151C), RoundedCornerShape(10.dp))
            .border(BorderStroke(1.dp, Color(0xFF1E2836)), RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DisableSelection {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Build, contentDescription = null, tint = Color(0xFF4FC3F7), modifier = Modifier.size(13.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Tool · $name", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = Color(0xFF4FC3F7))
                if (log.durationMs > 0L) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("${log.durationMs} ms", fontSize = 11.sp, color = Color(0xFF78909C))
                }
            }
        }
        if (arguments.isNotBlank()) {
            val taggedArgs = remember(log.id, arguments, sessionId) {
                ConversationalClipboardManager.tagBubbleText(
                    bubbleId = "tool_args_${log.id}",
                    speakerLabel = "Tool $name",
                    sessionId = sessionId,
                    sessionHeader = sessionHeader,
                    text = inspectorSafeText(arguments),
                )
            }
            Text(taggedArgs, fontSize = 12.sp, color = Color(0xFFB0BEC5))
        }
        if (result.isNotBlank()) {
            val taggedResult = remember(log.id, result, sessionId) {
                ConversationalClipboardManager.tagBubbleText(
                    bubbleId = "tool_result_${log.id}",
                    speakerLabel = "Tool result $name",
                    sessionId = sessionId,
                    sessionHeader = sessionHeader,
                    text = inspectorSafeText(result),
                )
            }
            Text(taggedResult, fontSize = 13.sp, color = Color(0xFFE0E0E0))
        }
    }
}

@Composable
fun CompactVoiceTurnItem(
    chunks: List<InferenceAuditLog>,
    showVoiceDetails: Boolean = true,
    sessionId: String? = null,
    sessionHeader: String? = null,
) {
    if (chunks.isEmpty()) return
    val primary = chunks.first()
    val isTts = primary.modality.trim().equals("TTS", ignoreCase = true)
    val spokenText = if (isTts) {
        chunks.mapNotNull { it.promptText?.trim()?.takeIf { t -> t.isNotEmpty() } }.joinToString(" ")
    } else {
        (primary.responseText ?: primary.promptText ?: "").trim()
            .takeIf { !it.startsWith("data:audio", ignoreCase = true) }
            ?: (primary.promptText ?: "").trim()
    }
    val bg = if (isTts) Color(0xFF152019) else Color(0xFF152029)
    val border = if (isTts) Color(0xFF223629) else Color(0xFF223244)
    val alignEnd = !isTts
    val timeLabel = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(primary.timestamp))

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = bg,
            border = BorderStroke(1.dp, border),
            modifier = Modifier.widthIn(max = 340.dp),
        ) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                val voiceSpeaker = if (isTts) {
                    primary.routeUsed.replace("Local ", "").trim().ifBlank { "TTS" }
                } else {
                    // Attribute STT engine (Whisper / Sherpa / Platform / error) — not anonymous "User Voice".
                    val tag = shortModelTag(primary.routeUsed).ifBlank { primary.routeUsed }.ifBlank { "STT" }
                    "Speech-in · $tag"
                }
                val displayText = if (spokenText.isNotBlank()) spokenText else (if (isTts) "(Spoken audio)" else "(Voice input)")
                val taggedVoice = remember(primary.id, displayText, sessionId) {
                    ConversationalClipboardManager.tagBubbleText(
                        bubbleId = "voice_${primary.id}",
                        speakerLabel = voiceSpeaker,
                        sessionId = sessionId,
                        sessionHeader = sessionHeader,
                        text = displayText,
                    )
                }
                Text(
                    text = taggedVoice,
                    fontSize = if (spokenText.isNotBlank()) 13.sp else 12.sp,
                    color = if (spokenText.isNotBlank()) (if (isTts) Color(0xFFE8F5E9) else Color.White) else Color.Gray,
                    lineHeight = 18.sp,
                )

                DisableSelection {
                    Spacer(modifier = Modifier.height(6.dp))
                    if (isTts) {
                        VoiceChromeRow(
                            ttsChunks = chunks,
                            precedingStt = null,
                            showDetails = showVoiceDetails,
                        )
                    } else {
                        VoiceChromeRow(
                            ttsChunks = emptyList(),
                            precedingStt = primary,
                            showDetails = showVoiceDetails,
                        )
                    }
                    if (!showVoiceDetails) {
                        Text(
                            timeLabel,
                            fontSize = 10.sp,
                            color = Color(0xFF78909C),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun VoiceChromeRow(
    ttsChunks: List<InferenceAuditLog>,
    precedingStt: InferenceAuditLog?,
    showDetails: Boolean = false,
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
    showDetails: Boolean,
) {
    if (ttsChunks.isEmpty()) return
    val audioUris = ttsChunks.mapNotNull { it.audioUri }
    val model = shortModelTag(ttsChunks.first().routeUsed)
    val totalMs = ttsChunks.sumOf { it.durationMs }
    val totalTok = ttsChunks.sumOf { it.completionTokens }
    // Voice OFF: speak/replay only. Voice ON: model + expanded meta (no second tap).
    if (showDetails) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Icon(
                    Icons.Default.RecordVoiceOver,
                    contentDescription = null,
                    tint = Color(0xFF81C784),
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    "TTS · $model",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF81C784),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            InspectorSpeakBar(audioUris = audioUris)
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
                    add("Chunk ${idx + 1}: ${c.durationMs}ms · ${formatAuditTokensPerSec(c.completionTokens, c.durationMs)}")
                    if (spoken.isNotEmpty()) add("  text: $spoken")
                    c.audioUri?.let { add("  audio: $it (${c.audioBytes ?: 0} bytes)") }
                }
            },
        )
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            InspectorSpeakBar(audioUris = audioUris)
        }
    }
}

@Composable
fun SttVoiceChrome(
    stt: InferenceAuditLog,
    showDetails: Boolean,
) {
    val audioUri = stt.audioUri
    val hasReplay = audioUri != null
    if (!showDetails && !hasReplay) return
    val model = shortModelTag(stt.routeUsed)
    if (showDetails) {
        // Voice details ON: full Listen/scrub player + meta (not icon-only SpeakBar).
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Icon(
                    Icons.Default.Mic,
                    contentDescription = null,
                    tint = Color(0xFF80D8FF),
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    "STT · $model",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF80D8FF),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (hasReplay) {
            Spacer(modifier = Modifier.height(6.dp))
            InspectorAudioPlayerCard(modality = "STT", audioUri = audioUri)
        }
        val transcript = (stt.responseText ?: "").trim()
        val retainedNote = if (hasReplay) {
            "User voice WAV retained (Settings → Keep user voice)."
        } else {
            "No mic WAV on Hub. Enable Settings → Keep user voice to retain replayable audio."
        }
        InspectorVoiceDetailsPanel(
            title = "STT details",
            accent = Color(0xFF80D8FF),
            lines = buildList {
                add("Model / route: ${stt.routeUsed}")
                add(
                    "Input: " + when {
                        hasReplay && transcript.isNotEmpty() -> "sound + text"
                        hasReplay -> "sound"
                        transcript.isNotEmpty() -> "text"
                        else -> "none"
                    },
                )
                add("Duration: ${stt.durationMs}ms")
                add("Tokens/sec: ${formatAuditTokensPerSec(stt.completionTokens, stt.durationMs)}")
                add("Prompt tokens: ${stt.promptTokens} · Completion tokens: ${stt.completionTokens}")
                if (transcript.isNotEmpty()) add("Transcript: $transcript")
                audioUri?.let { add("audio: $it (${stt.audioBytes ?: 0} bytes)") }
                add("Note: $retainedNote")
            },
        )
    } else if (hasReplay) {
        // Voice details OFF: compact speaker / pause / replay only.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            InspectorSpeakBar(audioUris = listOfNotNull(audioUri))
        }
    }
}
