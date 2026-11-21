package org.bindx.chat.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.data.CompactionSplit
import org.bindx.chat.tools.PictureAvailability
import org.bindx.chat.tools.RememberedFact
import org.bindx.chat.tools.RememberedFactDraft
import org.bindx.chat.tools.SpokeSkill
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.rememberMultiLineEntry
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

private val SETTINGS_TABS = listOf("Display", "Chat", "Tools", "Skills")

@Composable
internal fun ChatSettingsSheet(
    showMetrics: Boolean,
    onShowMetricsChange: (Boolean) -> Unit,
    backgroundAnimations: Boolean,
    onBackgroundAnimationsChange: (Boolean) -> Unit,
    autoCompress: Boolean,
    onAutoCompressChange: (Boolean) -> Unit,
    compactionPrompt: String,
    onCompactionPromptChange: (String) -> Unit,
    preservedSteps: Int,
    onPreservedStepsChange: (Int) -> Unit,
    includeTime: Boolean,
    onIncludeTimeChange: (Boolean) -> Unit,
    verboseTranscript: Boolean,
    onVerboseTranscriptChange: (Boolean) -> Unit,
    expandThinking: Boolean,
    onExpandThinkingChange: (Boolean) -> Unit,
    systemPrompt: String,
    onSystemPromptChange: (String) -> Unit,
    warnCloudSpeechFallback: Boolean = true,
    onWarnCloudSpeechFallbackChange: (Boolean) -> Unit = {},
    toolSettings: SpokeToolSettings,
    onToolSettingsChange: (SpokeToolSettings) -> Unit,
    toolsSupported: Boolean = true,
    toolsUnsupportedReason: String? = null,
    onReadRememberedFacts: () -> List<RememberedFact> = { emptyList() },
    onWriteRememberedFacts: (List<RememberedFactDraft>) -> Unit = {},
    onChooseWorkspace: () -> Unit = {},
    onClearWorkspace: () -> Unit = {},
    modelLoaded: Boolean = false,
    contextTokens: Int = 0,
    localModel: Boolean = false,
    factsInPrompt: Boolean = false,
    pictures: PictureAvailability = PictureAvailability(),
    documentsInChat: Boolean = false,
    skills: List<SpokeSkill> = emptyList(),
    onToggleSkill: (String, Boolean) -> Unit = { _, _ -> },
    onAddSkill: (String, String, String, String?) -> Result<SpokeSkill> = { _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
    onEditSkill: (String, String, String, String, String?) -> Result<SpokeSkill> = { _, _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
    onImportFolderSkills: (List<org.bindx.chat.tools.SpokeSkills.FolderSkillFile>) -> List<SpokeSkill> = { emptyList() },
    onRemoveSkill: (String) -> Unit = {},
    mcpServers: List<McpServerConfig> = emptyList(),
    mcpStates: Map<String, McpServerState> = emptyMap(),
    onAddMcpServer: (String, String) -> Result<Unit> = { _, _ -> Result.success(Unit) },
    onUpdateMcpServer: (String, String, String) -> Result<Unit> = { _, _, _ -> Result.success(Unit) },
    onRemoveMcpServer: (String) -> Unit = {},
    onConnectMcpServer: (String) -> Unit = {},
    onDisconnectMcpServer: (String) -> Unit = {},
    onToggleMcpTool: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    var tab by rememberSaveable { mutableStateOf(0) }
    val scroll = rememberScrollState()
    LaunchedEffect(tab) { scroll.scrollTo(0) }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(Color(0xFF121212))
                .pointerInput(Unit) { detectTapGestures(onTap = {}) },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.ime)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Settings",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) {
                    Text("Back", color = Color(0xFFB0BEC5), fontWeight = FontWeight.SemiBold)
                }
            }
            TabRow(
                selectedTabIndex = tab,
                containerColor = Color(0xFF121212),
                contentColor = Color.White,
                indicator = { positions ->
                    if (tab < positions.size) {
                        TabRowDefaults.SecondaryIndicator(
                            Modifier.tabIndicatorOffset(positions[tab]),
                            color = Color(0xFF64B5F6),
                        )
                    }
                },
                divider = { HorizontalDivider(color = Color(0xFF333333)) },
            ) {
                SETTINGS_TABS.forEachIndexed { index, label ->
                    Tab(
                        selected = tab == index,
                        onClick = { tab = index },
                        text = {
                            Text(
                                label,
                                fontWeight = if (tab == index) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        selectedContentColor = Color.White,
                        unselectedContentColor = Color(0xFF9E9E9E),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScrollWithIndicator(scroll)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                when (tab) {
                    0 -> DisplaySettings(
                        showMetrics = showMetrics,
                        onShowMetricsChange = onShowMetricsChange,
                        backgroundAnimations = backgroundAnimations,
                        onBackgroundAnimationsChange = onBackgroundAnimationsChange,
                        warnCloudSpeechFallback = warnCloudSpeechFallback,
                        onWarnCloudSpeechFallbackChange = onWarnCloudSpeechFallbackChange,
                    )
                    1 -> ChatBehaviorSettings(
                        autoCompress = autoCompress,
                        onAutoCompressChange = onAutoCompressChange,
                        compactionPrompt = compactionPrompt,
                        onCompactionPromptChange = onCompactionPromptChange,
                        preservedSteps = preservedSteps,
                        onPreservedStepsChange = onPreservedStepsChange,
                        includeTime = includeTime,
                        onIncludeTimeChange = onIncludeTimeChange,
                        verboseTranscript = verboseTranscript,
                        onVerboseTranscriptChange = onVerboseTranscriptChange,
                        expandThinking = expandThinking,
                        onExpandThinkingChange = onExpandThinkingChange,
                        systemPrompt = systemPrompt,
                        onSystemPromptChange = onSystemPromptChange,
                    )
                    2 -> ToolsSettingsSection(
                        settings = toolSettings,
                        onSettingsChange = onToolSettingsChange,
                        toolsSupported = toolsSupported,
                        toolsUnsupportedReason = toolsUnsupportedReason,
                        onReadRememberedFacts = onReadRememberedFacts,
                        onWriteRememberedFacts = onWriteRememberedFacts,
                        onChooseWorkspace = onChooseWorkspace,
                        onClearWorkspace = onClearWorkspace,
                        modelLoaded = modelLoaded,
                        contextTokens = contextTokens,
                        localModel = localModel,
                        factsInPrompt = factsInPrompt,
                        pictures = pictures,
                        documentsInChat = documentsInChat,
                        mcpServers = mcpServers,
                        mcpStates = mcpStates,
                        onAddMcpServer = onAddMcpServer,
                        onUpdateMcpServer = onUpdateMcpServer,
                        onRemoveMcpServer = onRemoveMcpServer,
                        onConnectMcpServer = onConnectMcpServer,
                        onDisconnectMcpServer = onDisconnectMcpServer,
                        onToggleMcpTool = onToggleMcpTool,
                    )
                    else -> SkillsSettingsSection(
                        skills = skills,
                        toolsMasterOn = toolSettings.master,
                        onToggleSkill = onToggleSkill,
                        onAddSkill = onAddSkill,
                        onEditSkill = onEditSkill,
                        onImportFolderSkills = onImportFolderSkills,
                        onRemoveSkill = onRemoveSkill,
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun DisplaySettings(
    showMetrics: Boolean,
    onShowMetricsChange: (Boolean) -> Unit,
    backgroundAnimations: Boolean,
    onBackgroundAnimationsChange: (Boolean) -> Unit,
    warnCloudSpeechFallback: Boolean,
    onWarnCloudSpeechFallbackChange: (Boolean) -> Unit,
) {
    SwitchRow(
        title = "Show Performance Metrics",
        subtitle = "Display response latency (ms/s) and generation speed (t/s) below responses.",
        checked = showMetrics,
        onCheckedChange = onShowMetricsChange,
    )
    SwitchRow(
        title = "Background animations",
        subtitle = null,
        checked = backgroundAnimations,
        onCheckedChange = onBackgroundAnimationsChange,
    )
    SwitchRow(
        title = "Warn on Cloud Speech Fallback",
        subtitle = "Prompt for privacy confirmation when audio recording/TTS falls back to device cloud services.",
        checked = warnCloudSpeechFallback,
        onCheckedChange = onWarnCloudSpeechFallbackChange,
    )
}

@Composable
private fun ChatBehaviorSettings(
    autoCompress: Boolean,
    onAutoCompressChange: (Boolean) -> Unit,
    compactionPrompt: String,
    onCompactionPromptChange: (String) -> Unit,
    preservedSteps: Int,
    onPreservedStepsChange: (Int) -> Unit,
    includeTime: Boolean,
    onIncludeTimeChange: (Boolean) -> Unit,
    verboseTranscript: Boolean,
    onVerboseTranscriptChange: (Boolean) -> Unit,
    expandThinking: Boolean,
    onExpandThinkingChange: (Boolean) -> Unit,
    systemPrompt: String,
    onSystemPromptChange: (String) -> Unit,
) {
    var contextExpanded by rememberSaveable { mutableStateOf(true) }
    var toolExecutionExpanded by rememberSaveable { mutableStateOf(true) }

    CollapsibleSettingsSection(
        title = "Context",
        expanded = contextExpanded,
        onToggle = { contextExpanded = !contextExpanded },
    ) {
        SwitchRow(
            title = "Auto-Compress Context",
            subtitle = "Automatically compacts historical turns into a memory anchor when approaching context limits.",
            checked = autoCompress,
            onCheckedChange = onAutoCompressChange,
        )
        Column(modifier = Modifier.fillMaxWidth()) {
            Text("Compaction prompt", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(
                "One prompt for this app. A blank value uses the standard prompt when compacting.",
                color = Color.Gray,
                fontSize = 12.sp,
            )
            Spacer(modifier = Modifier.height(8.dp))
            val promptEntry = rememberMultiLineEntry(
                maxLines = 8,
                minHeight = 90.dp,
                maxHeight = 150.dp,
                shape = OutlinedTextFieldDefaults.shape,
                focusedBorderColor = Color(0xFF4285F4),
                unfocusedBorderColor = Color(0xFF444444),
            )
            OutlinedTextField(
                value = compactionPrompt,
                onValueChange = onCompactionPromptChange,
                modifier = Modifier.fillMaxWidth().then(promptEntry.modifier),
                interactionSource = promptEntry.interactionSource,
                maxLines = promptEntry.fieldMaxLines,
                placeholder = { Text(CompactionSplit.DEFAULT_PROMPT) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                ),
            )
        }
        Column(modifier = Modifier.fillMaxWidth()) {
            Text("Preserved steps", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(
                "Recent messages left verbatim under the anchor, from 0 to 32. The unanswered user turn is kept either way.",
                color = Color.Gray,
                fontSize = 12.sp,
            )
            Spacer(modifier = Modifier.height(8.dp))
            var stepsText by remember(preservedSteps) { mutableStateOf(preservedSteps.toString()) }
            OutlinedTextField(
                value = stepsText,
                onValueChange = { raw ->
                    val digits = raw.filter { it.isDigit() }
                    if (digits.isEmpty()) {
                        stepsText = ""
                    } else {
                        val parsed = CompactionSplit.parsePreserved(digits)
                        if (parsed != null) {
                            stepsText = parsed.toString()
                            if (parsed != preservedSteps) onPreservedStepsChange(parsed)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                placeholder = { Text("0") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color(0xFF4285F4),
                    unfocusedBorderColor = Color(0xFF444444),
                ),
            )
        }
    }

    CollapsibleSettingsSection(
        title = "Tool Execution",
        expanded = toolExecutionExpanded,
        onToggle = { toolExecutionExpanded = !toolExecutionExpanded },
    ) {
        SwitchRow(
            title = "Verbose transcript",
            subtitle = "Shows each thought and tool step. Off keeps a short Working line and the answer.",
            checked = verboseTranscript,
            onCheckedChange = onVerboseTranscriptChange,
        )
        SwitchRow(
            title = "Expand thinking",
            subtitle = "Opens each thought and leaves it open. Off shows a short line until you open it.",
            checked = expandThinking,
            onCheckedChange = onExpandThinkingChange,
        )
    }

    SwitchRow(
        title = "Include time",
        subtitle = "Puts the device time at the end of each message the model sees. A later message shows that time moved.",
        checked = includeTime,
        onCheckedChange = onIncludeTimeChange,
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        Text("Custom System Instructions", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
        Text("Persona and rules applied to every inference turn.", color = Color.Gray, fontSize = 12.sp)
        Spacer(modifier = Modifier.height(8.dp))
        val entry = rememberMultiLineEntry(
            maxLines = 8,
            minHeight = 90.dp,
            maxHeight = 150.dp,
            shape = OutlinedTextFieldDefaults.shape,
            focusedBorderColor = Color(0xFF4285F4),
            unfocusedBorderColor = Color(0xFF444444),
        )
        OutlinedTextField(
            value = systemPrompt,
            onValueChange = onSystemPromptChange,
            modifier = Modifier.fillMaxWidth().then(entry.modifier),
            interactionSource = entry.interactionSource,
            maxLines = entry.fieldMaxLines,
            placeholder = { Text("E.g. You are a helpful, concise AI assistant...") },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
internal fun CollapsibleSettingsSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    summary: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = Color(0xFF181B20),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, Color(0xFF2B3038)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                if (summary != null) {
                    Text(
                        text = summary,
                        color = Color(0xFF9E9E9E),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = Color(0xFFB0BEC5),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            if (subtitle != null) {
                Text(subtitle, color = Color.Gray, fontSize = 12.sp)
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        CompactSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
