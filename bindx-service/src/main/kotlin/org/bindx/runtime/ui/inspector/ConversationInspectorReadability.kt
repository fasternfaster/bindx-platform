package org.bindx.runtime.ui.inspector

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.selection.ConversationalClipboardManager
import org.bindx.runtime.data.db.InferenceAuditLog

@Composable
internal fun InspectorReadabilityFilters(
    hideThinkingTraces: Boolean,
    onHideThinkingTracesChange: (Boolean) -> Unit,
    hideSystemPrompts: Boolean,
    onHideSystemPromptsChange: (Boolean) -> Unit,
    hideVoiceModalities: Boolean,
    onHideVoiceModalitiesChange: (Boolean) -> Unit,
    hideNonTurnStt: Boolean,
    onHideNonTurnSttChange: (Boolean) -> Unit,
    showRawTokens: Boolean = false,
    onShowRawTokensChange: (Boolean) -> Unit = {},
    showImages: Boolean = true,
    onShowImagesChange: (Boolean) -> Unit = {},
) {
    Text(
        text = "Filters — colorful = shown; tap to toggle Think, System, Voice, Raw tokens, or Silence",
        fontSize = 10.sp,
        color = Color(0xFF78909C),
        modifier = Modifier.padding(bottom = 4.dp),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ReadabilityCoreChips(
            hideThinkingTraces = hideThinkingTraces,
            onHideThinkingTracesChange = onHideThinkingTracesChange,
            hideSystemPrompts = hideSystemPrompts,
            onHideSystemPromptsChange = onHideSystemPromptsChange,
            hideVoiceModalities = hideVoiceModalities,
            onHideVoiceModalitiesChange = onHideVoiceModalitiesChange,
        )
        InspectorFilterChip(
            label = "Silence/test",
            selected = !hideNonTurnStt,
            icon = Icons.Default.MicOff,
            selectedContainer = Color(0xFF2A1F14),
            selectedAccent = Color(0xFFFFB74D),
            onClick = { onHideNonTurnSttChange(!hideNonTurnStt) },
        )
        InspectorFilterChip(
            label = "Raw",
            selected = showRawTokens,
            icon = Icons.Default.Code,
            selectedContainer = Color(0xFF2A2012),
            selectedAccent = Color(0xFFFFB74D),
            onClick = { onShowRawTokensChange(!showRawTokens) },
        )
        InspectorFilterChip(
            label = "Images",
            selected = showImages,
            icon = Icons.Default.Image,
            selectedContainer = Color(0xFF241B2B),
            selectedAccent = Color(0xFFCE93D8),
            onClick = { onShowImagesChange(!showImages) },
        )
    }
}

@Composable
internal fun InspectorConversationalSelection(
    content: @Composable () -> Unit,
) {
    val currentClipboard = LocalClipboardManager.current
    val conversationalClipboard = remember(currentClipboard) {
        ConversationalClipboardManager(currentClipboard)
    }
    CompositionLocalProvider(LocalClipboardManager provides conversationalClipboard) {
        SelectionContainer {
            content()
        }
    }
}

@Composable
internal fun InspectorSessionTurnList(
    logs: List<InferenceAuditLog>,
    sessionId: String,
    sessionHeader: String,
    hideThinkingTraces: Boolean,
    hideSystemPrompts: Boolean,
    hideVoiceModalities: Boolean,
    hideNonTurnStt: Boolean,
    showRawTokens: Boolean = false,
    showImages: Boolean = true,
    spacedBy: Dp = 10.dp,
) {
    // Always coalesce with voice attachment; Voice chip toggles details only.
    val displayTurns = remember(logs, hideNonTurnStt) {
        coalesceSessionLogsForChat(logs, hideVoiceChrome = false, hideNonTurnStt = hideNonTurnStt)
    }
    val showVoiceDetails = !hideVoiceModalities

    if (displayTurns.isEmpty()) {
        Text(
            text = "No turns to display for current filter settings.",
            fontSize = 12.sp,
            color = Color.Gray,
            modifier = Modifier.padding(vertical = 4.dp),
        )
    } else {
        CompositionLocalProvider(LocalInspectorImagesCollapsed provides !showImages) {
            Column(verticalArrangement = Arrangement.spacedBy(spacedBy)) {
                for ((turnIdx, turn) in displayTurns.withIndex()) {
                    when (turn) {
                        is ChatDisplayTurn.TextTurn -> {
                            val prevTurn = if (turnIdx > 0) displayTurns[turnIdx - 1] as? ChatDisplayTurn.TextTurn else null
                            val isSameSystem = prevTurn != null &&
                                !turn.log.systemPrompt.isNullOrBlank() &&
                                turn.log.systemPrompt == prevTurn.log.systemPrompt
                            val earlier = previousTextTurn(displayTurns, turnIdx)
                            NormalChatTurnItem(
                                log = turn.log,
                                hideThinkingTraces = hideThinkingTraces,
                                hideSystemPrompts = hideSystemPrompts,
                                ttsChunks = turn.ttsChunks,
                                precedingStt = turn.precedingStt,
                                showVoiceDetails = showVoiceDetails,
                                sessionId = sessionId,
                                sessionHeader = sessionHeader,
                                isSystemPromptSameAsPrevious = isSameSystem,
                                showRawTokens = showRawTokens,
                                hideUserBubble = hidesContinuationUser(
                                    earlier?.log?.promptText,
                                    turn.log.promptText,
                                ),
                            )
                        }

                        is ChatDisplayTurn.ToolTurn -> {
                            ToolAuditTurnItem(
                                log = turn.log,
                                sessionId = sessionId,
                                sessionHeader = sessionHeader,
                            )
                        }

                        is ChatDisplayTurn.VoiceTurn -> {
                            CompactVoiceTurnItem(
                                chunks = turn.chunks,
                                showVoiceDetails = showVoiceDetails,
                                sessionId = sessionId,
                                sessionHeader = sessionHeader,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun InspectorFiltersDrawerContent(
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
) {
    // Width follows filter chips; tip hard-wrapped to 2 lines so it does not widen the drawer.
    Column(
        modifier = Modifier
            .wrapContentWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Filters",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFF90A4AE),
        )
        Text(
            text = "Colorful = shown / ON\nmuted = off",
            fontSize = 10.sp,
            lineHeight = 12.sp,
            color = Color(0xFF78909C),
            textAlign = TextAlign.Start,
            modifier = Modifier.padding(bottom = 2.dp),
        )
        // Prior chip colors restored in the drawer (not plain list rows).
        ReadabilityCoreChips(
            hideThinkingTraces = hideThinkingTraces,
            onHideThinkingTracesChange = onHideThinkingTracesChange,
            hideSystemPrompts = hideSystemPrompts,
            onHideSystemPromptsChange = onHideSystemPromptsChange,
            hideVoiceModalities = hideVoiceModalities,
            onHideVoiceModalitiesChange = onHideVoiceModalitiesChange,
        )
        InspectorFilterChip(
            label = "Tools",
            selected = !hideToolCalls,
            icon = Icons.Default.Build,
            selectedContainer = Color(0xFF1A2430),
            selectedAccent = Color(0xFF4FC3F7),
            onClick = { onHideToolCallsChange(!hideToolCalls) },
        )
        InspectorFilterChip(
            label = "Tool Defs",
            selected = !hideToolDefinitions,
            icon = Icons.Default.Code,
            selectedContainer = Color(0xFF162628),
            selectedAccent = Color(0xFF80CBC4),
            onClick = { onHideToolDefinitionsChange(!hideToolDefinitions) },
        )
        InspectorFilterChip(
            label = "Images",
            selected = showImages,
            icon = Icons.Default.Image,
            selectedContainer = Color(0xFF241B2B),
            selectedAccent = Color(0xFFCE93D8),
            onClick = { onShowImagesChange(!showImages) },
        )
        InspectorFilterChip(
            label = "Fmt/Raw",
            selected = showRawTokens,
            icon = Icons.Default.Code,
            selectedContainer = Color(0xFF2A2012),
            selectedAccent = Color(0xFFFFB74D),
            onClick = { onShowRawTokensChange(!showRawTokens) },
        )
        InspectorFilterChip(
            label = "Silence",
            selected = !hideNonTurnStt,
            icon = Icons.Default.MicOff,
            selectedContainer = Color(0xFF2A1F14),
            selectedAccent = Color(0xFFFFB74D),
            onClick = { onHideNonTurnSttChange(!hideNonTurnStt) },
        )
    }
}

/** Shared filter chip: accent when ON (shown), muted grey when OFF. */
@Composable
private fun InspectorFilterChip(
    label: String,
    selected: Boolean,
    icon: ImageVector,
    selectedContainer: Color,
    selectedAccent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        label = { Text(label, fontSize = 10.sp, maxLines = 1) },
        leadingIcon = {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color(0xFF121922),
            labelColor = Color(0xFF90A4AE),
            iconColor = Color(0xFF90A4AE),
            selectedContainerColor = selectedContainer,
            selectedLabelColor = selectedAccent,
            selectedLeadingIconColor = selectedAccent,
        ),
    )
}

/** The Think, System and Voice chips shared by the filter row and the drawer. */
@Composable
private fun ReadabilityCoreChips(
    hideThinkingTraces: Boolean,
    onHideThinkingTracesChange: (Boolean) -> Unit,
    hideSystemPrompts: Boolean,
    onHideSystemPromptsChange: (Boolean) -> Unit,
    hideVoiceModalities: Boolean,
    onHideVoiceModalitiesChange: (Boolean) -> Unit,
) {
    InspectorFilterChip(
        label = "Think",
        selected = !hideThinkingTraces,
        icon = Icons.Default.Psychology,
        selectedContainer = Color(0xFF1E2830),
        selectedAccent = Color(0xFFFFD54F),
        onClick = { onHideThinkingTracesChange(!hideThinkingTraces) },
    )
    InspectorFilterChip(
        label = "System",
        selected = !hideSystemPrompts,
        icon = Icons.Default.Settings,
        selectedContainer = Color(0xFF1C2530),
        selectedAccent = Color(0xFF80D8FF),
        onClick = { onHideSystemPromptsChange(!hideSystemPrompts) },
    )
    InspectorFilterChip(
        label = "Voice",
        selected = !hideVoiceModalities,
        icon = Icons.Default.RecordVoiceOver,
        selectedContainer = Color(0xFF152019),
        selectedAccent = Color(0xFF81C784),
        onClick = { onHideVoiceModalitiesChange(!hideVoiceModalities) },
    )
}
