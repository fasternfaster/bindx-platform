package org.bindx.runtime.ui.inspector

import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
        FilterChip(
            selected = !hideThinkingTraces,
            onClick = { onHideThinkingTracesChange(!hideThinkingTraces) },
            label = { Text("Think", fontSize = 10.sp, maxLines = 1) },
            leadingIcon = {
                Icon(
                    Icons.Default.Psychology,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            },
            colors = FilterChipDefaults.filterChipColors(
                containerColor = Color(0xFF121922),
                labelColor = Color(0xFF90A4AE),
                iconColor = Color(0xFF90A4AE),
                selectedContainerColor = Color(0xFF1E2830),
                selectedLabelColor = Color(0xFFFFD54F),
                selectedLeadingIconColor = Color(0xFFFFD54F),
            ),
        )
        FilterChip(
            selected = !hideSystemPrompts,
            onClick = { onHideSystemPromptsChange(!hideSystemPrompts) },
            label = { Text("System", fontSize = 10.sp, maxLines = 1) },
            leadingIcon = {
                Icon(
                    Icons.Default.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            },
            colors = FilterChipDefaults.filterChipColors(
                containerColor = Color(0xFF121922),
                labelColor = Color(0xFF90A4AE),
                iconColor = Color(0xFF90A4AE),
                selectedContainerColor = Color(0xFF1C2530),
                selectedLabelColor = Color(0xFF80D8FF),
                selectedLeadingIconColor = Color(0xFF80D8FF),
            ),
        )
        FilterChip(
            selected = !hideVoiceModalities,
            onClick = { onHideVoiceModalitiesChange(!hideVoiceModalities) },
            label = { Text("Voice", fontSize = 10.sp, maxLines = 1) },
            leadingIcon = {
                Icon(
                    Icons.Default.RecordVoiceOver,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            },
            colors = FilterChipDefaults.filterChipColors(
                containerColor = Color(0xFF121922),
                labelColor = Color(0xFF90A4AE),
                iconColor = Color(0xFF90A4AE),
                selectedContainerColor = Color(0xFF152019),
                selectedLabelColor = Color(0xFF81C784),
                selectedLeadingIconColor = Color(0xFF81C784),
            ),
        )
        FilterChip(
            selected = !hideNonTurnStt,
            onClick = { onHideNonTurnSttChange(!hideNonTurnStt) },
            label = { Text("Silence/test", fontSize = 10.sp, maxLines = 1) },
            leadingIcon = {
                Icon(
                    Icons.Default.MicOff,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            },
            colors = FilterChipDefaults.filterChipColors(
                containerColor = Color(0xFF121922),
                labelColor = Color(0xFF90A4AE),
                iconColor = Color(0xFF90A4AE),
                selectedContainerColor = Color(0xFF2A1F14),
                selectedLabelColor = Color(0xFFFFB74D),
                selectedLeadingIconColor = Color(0xFFFFB74D),
            ),
        )
        FilterChip(
            selected = showRawTokens,
            onClick = { onShowRawTokensChange(!showRawTokens) },
            label = { Text("Raw", fontSize = 10.sp, maxLines = 1) },
            leadingIcon = {
                Icon(
                    Icons.Default.Code,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            },
            colors = FilterChipDefaults.filterChipColors(
                containerColor = Color(0xFF121922),
                labelColor = Color(0xFF90A4AE),
                iconColor = Color(0xFF90A4AE),
                selectedContainerColor = Color(0xFF2A2012),
                selectedLabelColor = Color(0xFFFFB74D),
                selectedLeadingIconColor = Color(0xFFFFB74D),
            ),
        )
        FilterChip(
            selected = showImages,
            onClick = { onShowImagesChange(!showImages) },
            label = { Text("Images", fontSize = 10.sp, maxLines = 1) },
            leadingIcon = {
                Icon(
                    Icons.Default.Image,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            },
            colors = FilterChipDefaults.filterChipColors(
                containerColor = Color(0xFF121922),
                labelColor = Color(0xFF90A4AE),
                iconColor = Color(0xFF90A4AE),
                selectedContainerColor = Color(0xFF241B2B),
                selectedLabelColor = Color(0xFFCE93D8),
                selectedLeadingIconColor = Color(0xFFCE93D8),
            ),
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
    val displayTurns = remember(logs) {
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
) {
    Column(
        modifier = Modifier
            .width(220.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = "Filters",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFF90A4AE),
            modifier = Modifier.padding(bottom = 4.dp),
        )
        InspectorFilterToggleRow(
            label = "Think",
            selected = !hideThinkingTraces,
            selectedColor = Color(0xFFFFD54F),
            onToggle = { onHideThinkingTracesChange(!hideThinkingTraces) },
        )
        InspectorFilterToggleRow(
            label = "System",
            selected = !hideSystemPrompts,
            selectedColor = Color(0xFF80D8FF),
            onToggle = { onHideSystemPromptsChange(!hideSystemPrompts) },
        )
        InspectorFilterToggleRow(
            label = "Voice",
            selected = !hideVoiceModalities,
            selectedColor = Color(0xFF81C784),
            onToggle = { onHideVoiceModalitiesChange(!hideVoiceModalities) },
        )
        InspectorFilterToggleRow(
            label = "Images",
            selected = showImages,
            selectedColor = Color(0xFFCE93D8),
            onToggle = { onShowImagesChange(!showImages) },
        )
        InspectorFilterToggleRow(
            label = "Fmt/Raw",
            selected = showRawTokens,
            selectedColor = Color(0xFFFFB74D),
            subtitle = if (showRawTokens) "Raw" else "Fmt",
            onToggle = { onShowRawTokensChange(!showRawTokens) },
        )
        InspectorFilterToggleRow(
            label = "Silence",
            selected = !hideNonTurnStt,
            selectedColor = Color(0xFFFFB74D),
            onToggle = { onHideNonTurnSttChange(!hideNonTurnStt) },
        )
    }
}

@Composable
private fun InspectorFilterToggleRow(
    label: String,
    selected: Boolean,
    selectedColor: Color,
    onToggle: () -> Unit,
    subtitle: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(text = label, fontSize = 13.sp, color = Color.White)
            if (subtitle != null) {
                Text(text = subtitle, fontSize = 10.sp, color = selectedColor)
            }
        }
        Surface(
            shape = RoundedCornerShape(50),
            color = if (selected) selectedColor.copy(alpha = 0.25f) else Color(0xFF1E2836),
            border = BorderStroke(1.dp, if (selected) selectedColor else Color(0xFF2C3847)),
            modifier = Modifier.size(18.dp),
        ) {}
    }
}

