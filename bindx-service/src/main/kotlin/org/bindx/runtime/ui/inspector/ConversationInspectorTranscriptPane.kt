package org.bindx.runtime.ui.inspector

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator
import org.bindx.runtime.data.db.InferenceAuditLog

/**
 * Level 3 — Transcript drill (Sprint 9 Task 3 / INSP-01.3.1).
 * Fixed header + LazyColumn turns only + fixed turn-metrics dock.
 * Filters (incl. Fmt/Raw) live in a compact drawer — no horizontal chips.
 */
@Composable
internal fun ConversationInspectorTranscriptPane(
    context: Context,
    session: SessionAuditRollup,
    hideThinkingTraces: Boolean,
    onHideThinkingTracesChange: (Boolean) -> Unit,
    hideSystemPrompts: Boolean,
    onHideSystemPromptsChange: (Boolean) -> Unit,
    hideVoiceModalities: Boolean,
    onHideVoiceModalitiesChange: (Boolean) -> Unit,
    hideNonTurnStt: Boolean,
    onHideNonTurnSttChange: (Boolean) -> Unit,
    showRawTokens: Boolean,
    onShowRawTokensChange: (Boolean) -> Unit,
    showImages: Boolean,
    onShowImagesChange: (Boolean) -> Unit,
    hideToolCalls: Boolean,
    onHideToolCallsChange: (Boolean) -> Unit,
    hideToolDefinitions: Boolean = true,
    onHideToolDefinitionsChange: (Boolean) -> Unit = {},
    onBackToSessions: () -> Unit,
) {
    val auditActions = LocalInspectorAuditActions.current
    var filtersOpen by remember { mutableStateOf(false) }

    val displayTurns = remember(session.logs, hideNonTurnStt, hideToolCalls) {
        coalesceSessionLogsForChat(
            session.logs,
            hideVoiceChrome = false,
            hideNonTurnStt = hideNonTurnStt,
            hideToolCalls = hideToolCalls,
        )
    }
    val showVoiceDetails = !hideVoiceModalities
    val displayId = org.bindx.runtime.service.CanonicalSessionId.extractDisplaySessionId(session.sessionId)
    val sessionHeaderLabel =
        "Session: ${session.sessionTitle} (ID: ${displayId.take(8)}, ${formatDateTime(session.startTimestamp)})"

    // Focus keys cover TextTurn AND VoiceTurn. Previously only TextTurn ids were tracked, so
    // orphan TTS/STT VoiceTurns (e.g. "BindX neural speech synthesis is operational") could never
    // bind the bottom metrics dock — metrics only appeared inside Voice-filter details.
    val focusKeys = remember(displayTurns) {
        displayTurns.mapIndexed { idx, turn -> turnFocusKey(turn, idx) }
    }
    var focusedKey by remember(session.sessionId) { mutableStateOf<String?>(null) }
    LaunchedEffect(focusKeys) {
        if (focusedKey == null || focusKeys.none { it == focusedKey }) {
            focusedKey = focusKeys.lastOrNull()
        }
    }
    val focusedTurn = remember(displayTurns, focusedKey) {
        displayTurns.withIndex().firstOrNull { (idx, turn) ->
            turnFocusKey(turn, idx) == focusedKey
        }?.value ?: displayTurns.lastOrNull()
    }

    val listState = rememberLazyListState()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 30.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBackToSessions, modifier = Modifier.size(28.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to Sessions",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.sessionTitle,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Count visible coalesced turns (cards), not raw audit rows (STT/TTS/partials).
                val visible = displayTurns.size
                val countLabel =
                    if (visible == 1) "1 message" else "$visible messages"
                Text(text = countLabel, fontSize = 11.sp, color = Color(0xFF80D8FF))
            }
            IconButton(
                onClick = {
                    copyInspectorTranscript(
                        context = context,
                        logs = session.logs,
                        sessionTitle = session.sessionTitle,
                        sessionId = session.sessionId,
                        startTimestamp = session.startTimestamp,
                    )
                },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    Icons.Default.ContentCopy,
                    contentDescription = "Copy transcript",
                    tint = Color(0xFF80D8FF),
                    modifier = Modifier.size(18.dp),
                )
            }
            if (auditActions != null) {
                InspectorDeleteButton(
                    contentDescription = "Delete session",
                    confirmTitle = "Delete session?",
                    confirmText = "Removes all ${session.messageCount} recorded message${if (session.messageCount == 1) "" else "s"} of \"${session.promptPreview}\" and their voice/image files from BindX Inspector.",
                    onConfirm = {
                        auditActions.deleteLogs(session.logs)
                        onBackToSessions()
                    },
                    buttonSize = 32.dp,
                    iconSize = 18.dp,
                )
            }
            Box {
                IconButton(onClick = { filtersOpen = true }, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Menu,
                        contentDescription = "Filters",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(
                    expanded = filtersOpen,
                    onDismissRequest = { filtersOpen = false },
                ) {
                    InspectorFiltersDrawerContent(
                        hideThinkingTraces = hideThinkingTraces,
                        onHideThinkingTracesChange = onHideThinkingTracesChange,
                        hideSystemPrompts = hideSystemPrompts,
                        onHideSystemPromptsChange = onHideSystemPromptsChange,
                        hideVoiceModalities = hideVoiceModalities,
                        onHideVoiceModalitiesChange = onHideVoiceModalitiesChange,
                        hideNonTurnStt = hideNonTurnStt,
                        onHideNonTurnSttChange = onHideNonTurnSttChange,
                        showRawTokens = showRawTokens,
                        onShowRawTokensChange = onShowRawTokensChange,
                        showImages = showImages,
                        onShowImagesChange = onShowImagesChange,
                        hideToolCalls = hideToolCalls,
                        onHideToolCallsChange = onHideToolCallsChange,
                        hideToolDefinitions = hideToolDefinitions,
                        onHideToolDefinitionsChange = onHideToolDefinitionsChange,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = Color(0xFF253140))
        Spacer(modifier = Modifier.height(8.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            InspectorConversationalSelection {
                CompositionLocalProvider(LocalInspectorImagesCollapsed provides !showImages) {
                    if (displayTurns.isEmpty()) {
                        Text(
                            text = "No turns to display for current filter settings.",
                            fontSize = 12.sp,
                            color = Color.Gray,
                            modifier = Modifier.padding(top = 8.dp, bottom = 8.dp, end = 30.dp),
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .lazyScrollPositionIndicator(listState)
                                .padding(end = 30.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(bottom = 8.dp),
                        ) {
                            itemsIndexed(
                                items = displayTurns,
                                key = { index, turn -> turnFocusKey(turn, index) },
                            ) { turnIdx, turn ->
                                val turnKey = turnFocusKey(turn, turnIdx)
                                val isFocused = turnKey == (focusedKey ?: focusKeys.lastOrNull())
                                when (turn) {
                                    is ChatDisplayTurn.TextTurn -> {
                                        val prevTurn =
                                            if (turnIdx > 0) {
                                                displayTurns[turnIdx - 1] as? ChatDisplayTurn.TextTurn
                                            } else {
                                                null
                                            }
                                        val isSameSystem = prevTurn != null &&
                                            !turn.log.systemPrompt.isNullOrBlank() &&
                                            turn.log.systemPrompt == prevTurn.log.systemPrompt
                                        val isSameTools = prevTurn != null &&
                                            !turn.log.toolsJson.isNullOrBlank() &&
                                            turn.log.toolsJson == prevTurn.log.toolsJson
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = Color.Transparent,
                                            border = if (isFocused) {
                                                BorderStroke(1.dp, Color(0xFF80D8FF).copy(alpha = 0.45f))
                                            } else {
                                                null
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { focusedKey = turnKey },
                                        ) {
                                            val earlier = previousTextTurn(displayTurns, turnIdx)
                                        NormalChatTurnItem(
                                                log = turn.log,
                                                hideThinkingTraces = hideThinkingTraces,
                                                hideSystemPrompts = hideSystemPrompts,
                                                ttsChunks = turn.ttsChunks,
                                                precedingStt = turn.precedingStt,
                                                showVoiceDetails = showVoiceDetails,
                                                sessionId = session.sessionId,
                                                sessionHeader = sessionHeaderLabel,
                                                isSystemPromptSameAsPrevious = isSameSystem,
                                                hideToolDefinitions = hideToolDefinitions,
                                                isToolDefinitionsSameAsPrevious = isSameTools,
                                                showRawTokens = showRawTokens,
                                                dockedChrome = true,
                                                hideUserBubble = hidesContinuationUser(
                                                    earlier?.log?.promptText,
                                                    turn.log.promptText,
                                                ),
                                            )
                                        }
                                    }

                                    is ChatDisplayTurn.ToolTurn -> {
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = Color.Transparent,
                                            border = if (isFocused) {
                                                BorderStroke(1.dp, Color(0xFF80D8FF).copy(alpha = 0.45f))
                                            } else {
                                                null
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { focusedKey = turnKey },
                                        ) {
                                            ToolAuditTurnItem(
                                                log = turn.log,
                                                sessionId = session.sessionId,
                                                sessionHeader = sessionHeaderLabel,
                                            )
                                        }
                                    }

                                    is ChatDisplayTurn.VoiceTurn -> {
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = Color.Transparent,
                                            border = if (isFocused) {
                                                BorderStroke(1.dp, Color(0xFF80D8FF).copy(alpha = 0.45f))
                                            } else {
                                                null
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { focusedKey = turnKey },
                                        ) {
                                            CompactVoiceTurnItem(
                                                chunks = turn.chunks,
                                                showVoiceDetails = showVoiceDetails,
                                                sessionId = session.sessionId,
                                                sessionHeader = sessionHeaderLabel,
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

        FocusedTurnDock(focusedTurn = focusedTurn)
    }
}

@Composable
private fun FocusedTurnDock(focusedTurn: ChatDisplayTurn?) {
    val auditActions = LocalInspectorAuditActions.current
    Surface(
        color = Color(0xFF121922),
        border = BorderStroke(1.dp, Color(0xFF2C3847)),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (focusedTurn == null) {
                Text(
                    text = "Select a turn for metrics",
                    fontSize = 11.sp,
                    color = Color(0xFF78909C),
                    modifier = Modifier.weight(1f),
                )
            } else {
                val metrics = remember(focusedTurn) {
                    formatDisplayTurnDockMetrics(focusedTurn)
                }
                Text(
                    text = metrics,
                    fontSize = 11.sp,
                    color = Color(0xFF81C784),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (auditActions != null) {
                    val deleteLogs = remember(focusedTurn) { logsForDisplayTurn(focusedTurn) }
                    InspectorDeleteButton(
                        contentDescription = "Delete this message from Inspector",
                        confirmTitle = "Delete message?",
                        confirmText = "Removes this turn (prompt, response and attached voice/image files) from BindX Inspector history. Spoke apps keep their own copies.",
                        onConfirm = { auditActions.deleteLogs(deleteLogs) },
                        buttonSize = 28.dp,
                        iconSize = 16.dp,
                    )
                }
            }
        }
    }
}

internal fun turnFocusKey(turn: ChatDisplayTurn, index: Int): String = when (turn) {
    is ChatDisplayTurn.TextTurn -> "t-${turn.log.id}"

    is ChatDisplayTurn.ToolTurn -> "tool-${turn.log.id}"

    is ChatDisplayTurn.VoiceTurn ->
        "v-${turn.chunks.firstOrNull()?.id ?: index}"
}

internal fun logsForDisplayTurn(turn: ChatDisplayTurn): List<InferenceAuditLog> = when (turn) {
    is ChatDisplayTurn.TextTurn ->
        listOf(turn.log) + turn.ttsChunks + listOfNotNull(turn.precedingStt)

    is ChatDisplayTurn.ToolTurn -> listOf(turn.log)

    is ChatDisplayTurn.VoiceTurn -> turn.chunks
}

internal fun formatDisplayTurnDockMetrics(turn: ChatDisplayTurn): String = when (turn) {
    is ChatDisplayTurn.TextTurn -> formatTurnDockMetrics(turn.log)
    is ChatDisplayTurn.ToolTurn -> formatTurnDockMetrics(turn.log)
    is ChatDisplayTurn.VoiceTurn -> formatVoiceTurnDockMetrics(turn.chunks)
}

/** Aggregate common gen-time / t/s metrics for orphan TTS/STT VoiceTurns. */
internal fun formatVoiceTurnDockMetrics(chunks: List<InferenceAuditLog>): String {
    if (chunks.isEmpty()) return "Gen 0ms"
    if (chunks.size == 1) return formatTurnDockMetrics(chunks.first())
    val totalMs = chunks.sumOf { it.durationMs }
    val totalCompletion = chunks.sumOf { it.completionTokens }
    val totalPrompt = chunks.sumOf { it.promptTokens }
    val isTts = chunks.first().modality.trim().equals("TTS", ignoreCase = true)
    val tokensPerSec = if (totalMs > 0 && totalCompletion > 0) {
        String.format(Locale.US, "%.1f t/s", (totalCompletion * 1000f) / totalMs)
    } else {
        null
    }
    return buildString {
        append("Gen ${totalMs}ms")
        if (tokensPerSec != null) append(" · ⚡$tokensPerSec")
        if (isTts) {
            append(" · ${chunks.size} chunks · $totalPrompt in / $totalCompletion out")
        } else {
            append(" · $totalPrompt in / $totalCompletion out")
        }
    }
}

internal fun formatTurnDockMetrics(log: InferenceAuditLog): String {
    val isImageTurn = log.modality.trim().equals("IMAGE", ignoreCase = true) ||
        log.modality.trim().equals("IMAGE_GEN", ignoreCase = true)
    val metrics = org.bindx.runtime.engine.ModelPerfLog.parseTurnMetrics(log)
    val genTps = if (!isImageTurn && metrics.genTokensPerSec > 0f) {
        String.format(Locale.US, "%.1f t/s", metrics.genTokensPerSec)
    } else {
        null
    }
    return buildString {
        if (isImageTurn) {
            if (metrics.loadMs > 0L) {
                append(String.format(Locale.US, "Load %.1fs · ", metrics.loadMs / 1000.0))
            }
            append(String.format(Locale.US, "Gen %.1fs · Image", log.durationMs / 1000.0))
        } else {
            if (metrics.apiTimings && metrics.ttftMs > 0L) {
                append(String.format(Locale.US, "TTFT %.1fs · ", metrics.ttftMs / 1000.0))
            } else if (metrics.loadMs > 0L) {
                append(String.format(Locale.US, "Load %.1fs · ", metrics.loadMs / 1000.0))
            }
            if (metrics.readMs > 0L) {
                val readTps = if (metrics.readTokensPerSec > 0f) {
                    String.format(Locale.US, " (%.0f t/s)", metrics.readTokensPerSec)
                } else {
                    ""
                }
                append(String.format(Locale.US, "Read %.1fs%s · ", metrics.readMs / 1000.0, readTps))
            }
            if (metrics.genMs >= 1000L) {
                append(String.format(Locale.US, "Gen %.1fs", metrics.genMs / 1000.0))
            } else {
                append("Gen ${metrics.genMs}ms")
            }
            if (genTps != null) append(" · ⚡$genTps")
            append(" · ${log.promptTokens} in / ${log.completionTokens} out")
            if (metrics.contextTokens > 0) {
                if (metrics.contextCapacity > 0) {
                    append(" · Ctx ${metrics.contextTokens}/${metrics.contextCapacity}")
                } else {
                    append(" · Ctx ${metrics.contextTokens}")
                }
            }
        }
    }
}
