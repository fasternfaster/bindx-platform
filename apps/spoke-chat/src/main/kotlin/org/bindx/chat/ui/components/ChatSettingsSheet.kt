package org.bindx.chat.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import org.bindx.chat.data.ChatBackupManager
import org.bindx.chat.data.CompactionSplit
import org.bindx.chat.notifications.BackgroundBatteryHelper
import org.bindx.chat.tools.ApiScopeToggle
import org.bindx.chat.tools.LocalScopeToggle
import org.bindx.chat.tools.PictureAvailability
import org.bindx.chat.tools.RememberedFact
import org.bindx.chat.tools.RememberedFactDraft
import org.bindx.chat.tools.SpokeSkill
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.ToolTokenEstimator
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.bindx.client.PlatformToolDescriptor
import org.bindx.chat.viewmodel.coordinators.PersonaPreset
import org.bindx.chat.viewmodel.coordinators.PersonaPresets
import org.bindx.runtime.common.ui.BindXAboutCard
import org.bindx.chat.ui.theme.AtmosphericBackground
import org.bindx.chat.ui.theme.ChatTheme
import org.bindx.chat.ui.theme.AtmosphericBackground
import org.bindx.chat.ui.theme.ChatThemes
import org.bindx.chat.ui.theme.LocalSpokeColors
import org.bindx.chat.ui.theme.ThemePickerSettingsSection
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.DismissKeyboardOnChange
import org.bindx.runtime.common.ui.InfoIconButton
import org.bindx.runtime.common.ui.rememberMultiLineEntry
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

private val SETTINGS_TABS = listOf("Display", "Chat", "Tools", "Skills")

@Composable
internal fun ChatSettingsSheet(
    showMetrics: Boolean,
    onShowMetricsChange: (Boolean) -> Unit,
    backgroundAnimations: Boolean,
    onBackgroundAnimationsChange: (Boolean) -> Unit,
    activeTheme: ChatTheme = ChatThemes.Abyss,
    onSelectTheme: (ChatTheme) -> Unit = {},
    onShuffleTheme: () -> Unit = {},
    compactCodeBlocks: Boolean = true,
    onCompactCodeBlocksChange: (Boolean) -> Unit = {},
    codeBlockThemeMode: org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode =
        org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode.BACKGROUND,
    onCodeBlockThemeModeChange: (org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode) -> Unit = {},
    allowWebInCodePreview: Boolean = false,
    onAllowWebInCodePreviewChange: (Boolean) -> Unit = {},
    autoCompress: Boolean,
    onAutoCompressChange: (Boolean) -> Unit,
    compactionPrompt: String,
    onCompactionPromptChange: (String) -> Unit,
    preservedSteps: Int,
    onPreservedStepsChange: (Int) -> Unit,
    includeTime: Boolean,
    onIncludeTimeChange: (Boolean) -> Unit,
    autoNameChats: Boolean = true,
    onAutoNameChatsChange: (Boolean) -> Unit = {},
    finishInBackground: Boolean = false,
    onFinishInBackgroundChange: (Boolean) -> Unit = {},
    preservePriorThinkingMode: org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode =
        org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode.AUTO,
    onPreservePriorThinkingModeChange: (org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode) -> Unit = {},
    onExportBackup: (Uri) -> Unit = {},
    onRestoreBackup: (Uri) -> Unit = {},
    visionLocalTokenBudget: Int = 0,
    onVisionLocalTokenBudgetChange: (Int) -> Unit = {},
    visionCloudMaxEdge: Int = 2048,
    onVisionCloudMaxEdgeChange: (Int) -> Unit = {},
    verboseTranscript: LocalScopeToggle,
    onVerboseTranscriptChange: (LocalScopeToggle) -> Unit,
    expandThinking: LocalScopeToggle,
    onExpandThinkingChange: (LocalScopeToggle) -> Unit,
    hasWebApiEndpoints: Boolean = false,
    systemPrompt: String,
    onSystemPromptChange: (String) -> Unit,
    personaPresets: List<PersonaPreset> = PersonaPresets.DEFAULTS,
    onAddPersona: (String, String) -> Unit = { _, _ -> },
    onUpdatePersona: (String, String, String) -> Unit = { _, _, _ -> },
    onDeletePersona: (String) -> Unit = {},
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
    activeModelName: String? = null,
    contextTokens: Int = 0,
    localModel: Boolean = false,
    factsInPrompt: Boolean = false,
    pictures: PictureAvailability = PictureAvailability(),
    documentsInChat: Boolean = false,
    skills: List<SpokeSkill> = emptyList(),
    skillsMaster: Boolean = true,
    onSkillsMasterChange: (Boolean) -> Unit = {},
    onToggleSkill: (String, Boolean) -> Unit = { _, _ -> },
    skillsMasterMode: ApiScopeToggle = ApiScopeToggle.fromBoolean(skillsMaster),
    onSkillsMasterModeChange: (ApiScopeToggle) -> Unit = { onSkillsMasterChange(it.isEnabled()) },
    onToggleSkillMode: (String, ApiScopeToggle) -> Unit = { id, mode -> onToggleSkill(id, mode.isEnabled()) },
    onAddSkill: (String, String, String, String?) -> Result<SpokeSkill> = { _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
    onEditSkill: (String, String, String, String, String?) -> Result<SpokeSkill> = { _, _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
    onImportFolderSkills: (List<org.bindx.chat.tools.SpokeSkills.FolderSkillFile>) -> List<SpokeSkill> = { emptyList() },
    onRemoveSkill: (String) -> Unit = {},
    mcpServers: List<McpServerConfig> = emptyList(),
    mcpStates: Map<String, McpServerState> = emptyMap(),
    onAddMcpServer: (String, String, Map<String, String>, Boolean) -> Result<Unit> = { _, _, _, _ -> Result.success(Unit) },
    onUpdateMcpServer: (String, String, String, Map<String, String>, Boolean) -> Result<Unit> = { _, _, _, _, _ -> Result.success(Unit) },
    onRemoveMcpServer: (String) -> Unit = {},
    onConnectMcpServer: (String) -> Unit = {},
    onDisconnectMcpServer: (String) -> Unit = {},
    onToggleMcpTool: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onToggleAllMcpTools: (String, Boolean) -> Unit = { _, _ -> },
    onToggleMcpToolMode: (String, String, ApiScopeToggle) -> Unit = { s, t, m -> onToggleMcpTool(s, t, m.isEnabled()) },
    onToggleAllMcpToolsMode: (String, ApiScopeToggle) -> Unit = { s, m -> onToggleAllMcpTools(s, m.isEnabled()) },
    platformTools: List<PlatformToolDescriptor> = emptyList(),
    platformToolModes: Map<String, ApiScopeToggle> = emptyMap(),
    platformToolOptions: Map<String, Map<String, String>> = emptyMap(),
    onTogglePlatformToolMode: (String, ApiScopeToggle) -> Unit = { _, _ -> },
    onSetPlatformToolOption: (String, String, String) -> Unit = { _, _, _ -> },
    onRefreshPlatformTools: () -> Unit = {},
    initialTab: Int = 0,
    highlightChooseWorkspace: Boolean = false,
    onClearWorkspaceHighlight: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var editingFacts by remember { mutableStateOf(false) }
    var viewingSkill by remember { mutableStateOf<SpokeSkill?>(null) }
    var editSkillFromViewer by remember { mutableStateOf<SpokeSkill?>(null) }
    val searchFocusRequester = remember { FocusRequester() }
    val trimmedSearch = searchQuery.trim()
    val isSearching = trimmedSearch.isNotEmpty()
    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            searchFocusRequester.requestFocus()
        }
    }
    BackHandler(
        onBack = {
            if (searchQuery.isNotEmpty() || searchOpen) {
                searchQuery = ""
                searchOpen = false
            } else {
                onDismiss()
            }
        },
    )
    var tab by rememberSaveable(initialTab) { mutableStateOf(initialTab) }
    DismissKeyboardOnChange(tab, searchOpen)
    val scroll = rememberScrollState()
    LaunchedEffect(tab, trimmedSearch) { scroll.scrollTo(0) }
    val toolsBadgeCount = ToolTokenEstimator.countEnabledTools(toolSettings, mcpServers, mcpStates)
    val skillsBadgeCount = ToolTokenEstimator.countEnabledSkills(skills, skillsMasterMode.isEnabled())
    val displayMatches = remember(trimmedSearch) {
        if (isSearching) SettingsSearch.matchDisplay(trimmedSearch) else null
    }
    val chatMatches = remember(trimmedSearch, personaPresets, systemPrompt) {
        if (isSearching) SettingsSearch.matchChat(trimmedSearch, personaPresets, systemPrompt) else null
    }
    val toolsMatches = remember(trimmedSearch, toolSettings, mcpServers, mcpStates) {
        if (isSearching) SettingsSearch.matchTools(trimmedSearch, toolSettings, mcpServers, mcpStates) else null
    }
    val skillsMatches = remember(trimmedSearch, skills) {
        if (isSearching) SettingsSearch.matchSkills(trimmedSearch, skills) else null
    }
    val totalMatches = (displayMatches?.count ?: 0) +
        (chatMatches?.count ?: 0) +
        (toolsMatches?.count ?: 0) +
        (skillsMatches?.count ?: 0)

    val spoke = LocalSpokeColors.current
    Box(modifier = Modifier.fillMaxSize()) {
        AtmosphericBackground(
            theme = activeTheme,
            modifier = Modifier
                .matchParentSize()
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
                    color = spoke.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        if (searchOpen) {
                            searchQuery = ""
                            searchOpen = false
                        } else {
                            searchOpen = true
                        }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = if (searchOpen) "Close settings search" else "Search settings",
                        tint = if (searchOpen) spoke.accentCyan else spoke.iconSecondary,
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text("Back", color = spoke.textSecondary, fontWeight = FontWeight.SemiBold)
                }
            }
            AnimatedVisibility(visible = searchOpen) {
                SettingsSearchBar(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    focusRequester = searchFocusRequester,
                    onClose = {
                        searchQuery = ""
                        searchOpen = false
                    },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
            }
            if (!isSearching) {
                TabRow(
                    selectedTabIndex = tab,
                    containerColor = Color.Transparent,
                    contentColor = spoke.textPrimary,
                    indicator = { positions ->
                        if (tab < positions.size) {
                            TabRowDefaults.SecondaryIndicator(
                                Modifier.tabIndicatorOffset(positions[tab]),
                                color = spoke.accentBlue,
                            )
                        }
                    },
                    divider = { HorizontalDivider(color = spoke.borderSubtle) },
                ) {
                    SETTINGS_TABS.forEachIndexed { index, label ->
                        val badgeCount = when (index) {
                            2 -> toolsBadgeCount
                            3 -> skillsBadgeCount
                            else -> null
                        }
                        Tab(
                            selected = tab == index,
                            onClick = { tab = index },
                            selectedContentColor = spoke.textPrimary,
                            unselectedContentColor = spoke.textMuted,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    label,
                                    fontWeight = if (tab == index) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                if (badgeCount != null) {
                                    Surface(
                                        color = if (badgeCount > 0) spoke.accentBlueContainer else spoke.surfaceChip,
                                        shape = RoundedCornerShape(10.dp),
                                    ) {
                                        Text(
                                            text = badgeCount.toString(),
                                            color = if (badgeCount > 0) spoke.accentBlue else spoke.textMuted,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                HorizontalDivider(color = spoke.borderSubtle)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScrollWithIndicator(scroll)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                if (isSearching && totalMatches == 0) {
                    Surface(
                        color = spoke.surfaceCard,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, spoke.borderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "No settings match \"$trimmedSearch\".",
                                color = spoke.textSecondary,
                                fontSize = 14.sp,
                            )
                            TextButton(
                                onClick = { searchQuery = "" },
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Text(
                                    text = "Clear search",
                                    color = spoke.accentBlue,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                } else {
                    if (isSearching) {
                        Text(
                            text = "$totalMatches ${if (totalMatches == 1) "match" else "matches"}",
                            color = spoke.textMuted,
                            fontSize = 12.sp,
                        )
                    }
                    val showDisplay = if (isSearching) displayMatches?.any == true else tab == 0
                    val showChat = if (isSearching) chatMatches?.any == true else tab == 1
                    val showTools = if (isSearching) toolsMatches?.any == true else tab == 2
                    val showSkills = if (isSearching) skillsMatches?.any == true else tab == 3

                    if (showDisplay) {
                        if (isSearching) SettingsSearchGroupHeader("Display")
                        DisplaySettings(
                            showMetrics = showMetrics,
                            onShowMetricsChange = onShowMetricsChange,
                            backgroundAnimations = backgroundAnimations,
                            onBackgroundAnimationsChange = onBackgroundAnimationsChange,
                            activeTheme = activeTheme,
                            onSelectTheme = onSelectTheme,
                            onShuffleTheme = onShuffleTheme,
                            compactCodeBlocks = compactCodeBlocks,
                            onCompactCodeBlocksChange = onCompactCodeBlocksChange,
                            codeBlockThemeMode = codeBlockThemeMode,
                            onCodeBlockThemeModeChange = onCodeBlockThemeModeChange,
                            allowWebInCodePreview = allowWebInCodePreview,
                            onAllowWebInCodePreviewChange = onAllowWebInCodePreviewChange,
                            warnCloudSpeechFallback = warnCloudSpeechFallback,
                            onWarnCloudSpeechFallbackChange = onWarnCloudSpeechFallbackChange,
                            searchQuery = trimmedSearch,
                        )
                    }
                    if (showChat) {
                        if (isSearching) SettingsSearchGroupHeader("Chat")
                        ChatBehaviorSettings(
                            autoCompress = autoCompress,
                            onAutoCompressChange = onAutoCompressChange,
                            compactionPrompt = compactionPrompt,
                            onCompactionPromptChange = onCompactionPromptChange,
                            preservedSteps = preservedSteps,
                            onPreservedStepsChange = onPreservedStepsChange,
                            includeTime = includeTime,
                            onIncludeTimeChange = onIncludeTimeChange,
                            autoNameChats = autoNameChats,
                            onAutoNameChatsChange = onAutoNameChatsChange,
                            finishInBackground = finishInBackground,
                            onFinishInBackgroundChange = onFinishInBackgroundChange,
                            preservePriorThinkingMode = preservePriorThinkingMode,
                            onPreservePriorThinkingModeChange = onPreservePriorThinkingModeChange,
                            onExportBackup = onExportBackup,
                            onRestoreBackup = onRestoreBackup,
                            visionLocalTokenBudget = visionLocalTokenBudget,
                            onVisionLocalTokenBudgetChange = onVisionLocalTokenBudgetChange,
                            visionCloudMaxEdge = visionCloudMaxEdge,
                            onVisionCloudMaxEdgeChange = onVisionCloudMaxEdgeChange,
                            verboseTranscript = verboseTranscript,
                            onVerboseTranscriptChange = onVerboseTranscriptChange,
                            expandThinking = expandThinking,
                            onExpandThinkingChange = onExpandThinkingChange,
                            hasWebApiEndpoints = hasWebApiEndpoints,
                            systemPrompt = systemPrompt,
                            onSystemPromptChange = onSystemPromptChange,
                            personaPresets = personaPresets,
                            onAddPersona = onAddPersona,
                            onUpdatePersona = onUpdatePersona,
                            onDeletePersona = onDeletePersona,
                            searchQuery = trimmedSearch,
                        )
                    }
                    if (showTools) {
                        if (isSearching) SettingsSearchGroupHeader("Tools")
                        ToolsSettingsSection(
                            settings = toolSettings,
                            onSettingsChange = onToolSettingsChange,
                            toolsSupported = toolsSupported,
                            toolsUnsupportedReason = toolsUnsupportedReason,
                            onOpenRememberedFacts = { editingFacts = true },
                            onChooseWorkspace = onChooseWorkspace,
                            onClearWorkspace = onClearWorkspace,
                            modelLoaded = modelLoaded,
                            activeModelName = activeModelName,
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
                            onToggleAllMcpTools = onToggleAllMcpTools,
                            hasWebApiEndpoints = hasWebApiEndpoints,
                            onToggleMcpToolMode = onToggleMcpToolMode,
                            onToggleAllMcpToolsMode = onToggleAllMcpToolsMode,
                            platformTools = platformTools,
                            platformToolModes = platformToolModes,
                            platformToolOptions = platformToolOptions,
                            onTogglePlatformToolMode = onTogglePlatformToolMode,
                            onSetPlatformToolOption = onSetPlatformToolOption,
                            onRefreshPlatformTools = onRefreshPlatformTools,
                            searchQuery = trimmedSearch,
                            highlightChooseWorkspace = highlightChooseWorkspace,
                            onClearWorkspaceHighlight = onClearWorkspaceHighlight,
                        )
                    }
                    if (showSkills) {
                        if (isSearching) SettingsSearchGroupHeader("Skills")
                        SkillsSettingsSection(
                            skills = skills,
                            skillsMaster = skillsMaster,
                            onSkillsMasterChange = onSkillsMasterChange,
                            toolsMasterOn = toolSettings.master,
                            onToggleSkill = onToggleSkill,
                            onAddSkill = onAddSkill,
                            onEditSkill = onEditSkill,
                            onImportFolderSkills = onImportFolderSkills,
                            onRemoveSkill = onRemoveSkill,
                            searchQuery = trimmedSearch,
                            skillsMasterMode = skillsMasterMode,
                            onSkillsMasterModeChange = onSkillsMasterModeChange,
                            onToggleSkillMode = onToggleSkillMode,
                            hasWebApiEndpoints = hasWebApiEndpoints,
                            onViewSkill = { viewingSkill = it },
                            editSkillRequest = editSkillFromViewer,
                            onConsumeEditSkillRequest = { editSkillFromViewer = null },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }

        if (editingFacts) {
            FactsEditorOverlay(
                onReadRememberedFacts = onReadRememberedFacts,
                onWriteRememberedFacts = onWriteRememberedFacts,
                onDismiss = { editingFacts = false },
            )
        }

        val activeViewingSkill = viewingSkill
        if (activeViewingSkill != null) {
            SkillMarkdownViewerOverlay(
                skill = activeViewingSkill,
                onDismiss = { viewingSkill = null },
                onEdit = if (activeViewingSkill.isBuiltIn) {
                    null
                } else {
                    {
                        viewingSkill = null
                        editSkillFromViewer = activeViewingSkill
                    }
                },
            )
        }
    }
}

@Composable
private fun DisplaySettings(
    showMetrics: Boolean,
    onShowMetricsChange: (Boolean) -> Unit,
    backgroundAnimations: Boolean,
    onBackgroundAnimationsChange: (Boolean) -> Unit,
    activeTheme: ChatTheme,
    onSelectTheme: (ChatTheme) -> Unit,
    onShuffleTheme: () -> Unit,
    compactCodeBlocks: Boolean = true,
    onCompactCodeBlocksChange: (Boolean) -> Unit = {},
    codeBlockThemeMode: org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode =
        org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode.BACKGROUND,
    onCodeBlockThemeModeChange: (org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode) -> Unit = {},
    allowWebInCodePreview: Boolean = false,
    onAllowWebInCodePreviewChange: (Boolean) -> Unit = {},
    warnCloudSpeechFallback: Boolean,
    onWarnCloudSpeechFallbackChange: (Boolean) -> Unit,
    searchQuery: String = "",
) {
    val spoke = LocalSpokeColors.current
    val trimmedQuery = searchQuery.trim()
    val isSearching = trimmedQuery.isNotEmpty()
    val matches = remember(trimmedQuery) { SettingsSearch.matchDisplay(trimmedQuery) }

    if (!isSearching || matches.showMetrics) {
        SwitchRow(
            title = "Show Performance Metrics",
            subtitle = "Display response latency (ms/s) and generation speed (t/s) below responses.",
            checked = showMetrics,
            onCheckedChange = onShowMetricsChange,
        )
    }
    if (!isSearching || matches.backgroundTheme) {
        ThemePickerSettingsSection(
            activeTheme = activeTheme,
            onSelectTheme = onSelectTheme,
            onShuffle = onShuffleTheme,
        )
    }
    if (!isSearching || matches.backgroundAnimations) {
        SwitchRow(
            title = "Background animations",
            subtitle = null,
            checked = backgroundAnimations,
            onCheckedChange = onBackgroundAnimationsChange,
        )
    }
    if (!isSearching || matches.compactCodeBlocks) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Generated code",
                        color = spoke.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    InfoIconButton(
                        title = "Generated code",
                        infoText = "Compact mode shows long code blocks in an independently scrollable box with an Expand button at the bottom and a Fullscreen button in the header. Pinch out on a long code block to expand it, or pinch in to collapse it. Full mode shows entire code blocks inline.",
                    )
                }
                Text(
                    text = "Show long generated code blocks as compact scrollable boxes or full length.",
                    color = spoke.textMuted,
                    fontSize = 12.sp,
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(spoke.surfaceChip)
                    .border(1.dp, spoke.accentBlue.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(true to "Compact", false to "Full").forEach { (isCompact, label) ->
                    val isSelected = compactCodeBlocks == isCompact
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (isSelected) spoke.accentBlueContainer else Color.Transparent)
                            .semantics { selected = isSelected }
                            .clickable(role = Role.Tab) { onCompactCodeBlocksChange(isCompact) }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) spoke.accentBlue else spoke.textSecondary,
                        )
                    }
                }
            }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Code block theme",
            color = spoke.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode.entries.forEach { mode ->
                val isSelected = codeBlockThemeMode == mode
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isSelected) spoke.accentBlueContainer else spoke.surfaceCard,
                    border = BorderStroke(
                        1.dp,
                        if (isSelected) spoke.accentBlue else spoke.borderSubtle,
                    ),
                    modifier = Modifier.clickable { onCodeBlockThemeModeChange(mode) },
                ) {
                    Text(
                        text = mode.label,
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isSelected) spoke.accentBlue else spoke.textSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
    SwitchRow(
        title = "Allow web in code preview",
        subtitle = "Auto-load HTTPS scripts and assets inside sandboxed HTML/canvas previews without asking. Keeps opaque origin and blocks cookies/storage.",
        checked = allowWebInCodePreview,
        onCheckedChange = onAllowWebInCodePreviewChange,
    )
    if (!isSearching || matches.warnCloudSpeechFallback) {
        SwitchRow(
            title = "Warn on Cloud Speech Fallback",
            subtitle = "Prompt for privacy confirmation when audio recording/TTS falls back to device cloud services.",
            checked = warnCloudSpeechFallback,
            onCheckedChange = onWarnCloudSpeechFallbackChange,
        )
    }
    if (!isSearching || matches.about) {
        Spacer(modifier = Modifier.height(12.dp))
        BindXAboutCard(
            containerColor = spoke.surfaceCard,
            border = BorderStroke(1.dp, spoke.borderSubtle),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    autoNameChats: Boolean = true,
    onAutoNameChatsChange: (Boolean) -> Unit = {},
    finishInBackground: Boolean = false,
    onFinishInBackgroundChange: (Boolean) -> Unit = {},
    preservePriorThinkingMode: org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode =
        org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode.AUTO,
    onPreservePriorThinkingModeChange: (org.bindx.chat.engine.ConversationEngine.PreservePriorThinkingMode) -> Unit = {},
    onExportBackup: (Uri) -> Unit = {},
    onRestoreBackup: (Uri) -> Unit = {},
    visionLocalTokenBudget: Int = 0,
    onVisionLocalTokenBudgetChange: (Int) -> Unit = {},
    visionCloudMaxEdge: Int = 2048,
    onVisionCloudMaxEdgeChange: (Int) -> Unit = {},
    verboseTranscript: LocalScopeToggle,
    onVerboseTranscriptChange: (LocalScopeToggle) -> Unit,
    expandThinking: LocalScopeToggle,
    onExpandThinkingChange: (LocalScopeToggle) -> Unit,
    hasWebApiEndpoints: Boolean = false,
    systemPrompt: String,
    onSystemPromptChange: (String) -> Unit,
    personaPresets: List<PersonaPreset>,
    onAddPersona: (String, String) -> Unit,
    onUpdatePersona: (String, String, String) -> Unit,
    onDeletePersona: (String) -> Unit,
    searchQuery: String = "",
) {
    val trimmedQuery = searchQuery.trim()
    val isSearching = trimmedQuery.isNotEmpty()
    val matches = remember(trimmedQuery, personaPresets, systemPrompt) {
        SettingsSearch.matchChat(trimmedQuery, personaPresets, systemPrompt)
    }
    var contextExpanded by rememberSaveable { mutableStateOf(false) }
    var toolExecutionExpanded by rememberSaveable { mutableStateOf(false) }
    var visionResolutionExpanded by rememberSaveable { mutableStateOf(false) }
    var personaExpanded by rememberSaveable { mutableStateOf(false) }
    var searchContextExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    var searchToolExecutionExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    var searchVisionResolutionExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    var searchPersonaExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    var editingPersona by remember { mutableStateOf<PersonaPreset?>(null) }
    var addingPersona by remember { mutableStateOf(false) }

    val activePersona = personaPresets.firstOrNull { it.prompt.trim() == systemPrompt.trim() }
    if (!isSearching || matches.persona) {
        CollapsibleSettingsSection(
            title = "Persona",
            expanded = if (isSearching) searchPersonaExpanded else personaExpanded,
            onToggle = {
                if (isSearching) {
                    searchPersonaExpanded = !searchPersonaExpanded
                } else {
                    personaExpanded = !personaExpanded
                }
            },
            summary = activePersona?.name ?: "Custom",
        ) {
            val spoke = LocalSpokeColors.current
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Presets", color = spoke.textPrimary, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (activePersona != null) {
                        TextButton(
                            onClick = { editingPersona = activePersona },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("Edit", color = spoke.textSecondary, fontSize = 13.sp)
                        }
                    }
                    TextButton(
                        onClick = { addingPersona = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("+ Add", color = spoke.accentBlue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (personaPresets.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    personaPresets.forEach { preset ->
                        val selected = preset.id == activePersona?.id
                        Surface(
                            color = if (selected) spoke.accentBlueContainer else spoke.surfaceChip,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(
                                1.dp,
                                if (selected) spoke.accentBlue else spoke.borderStrong,
                            ),
                            modifier = Modifier.clickable { onSystemPromptChange(preset.prompt) },
                        ) {
                            Text(
                                text = preset.name,
                                color = if (selected) spoke.accentBlue else spoke.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                Text("Custom System Instructions", color = spoke.textPrimary, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text("Persona and rules applied to every inference turn.", color = spoke.textMuted, fontSize = 12.sp)
                Spacer(modifier = Modifier.height(8.dp))
                val entry = rememberMultiLineEntry(
                    maxLines = 8,
                    minHeight = 90.dp,
                    maxHeight = 150.dp,
                    shape = OutlinedTextFieldDefaults.shape,
                    focusedBorderColor = spoke.accentBlue,
                    unfocusedBorderColor = spoke.borderStrong,
                )
                OutlinedTextField(
                    value = systemPrompt,
                    onValueChange = onSystemPromptChange,
                    modifier = Modifier.fillMaxWidth().then(entry.modifier),
                    interactionSource = entry.interactionSource,
                    maxLines = entry.fieldMaxLines,
                    placeholder = { Text("E.g. You are a helpful, concise AI assistant...") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = spoke.textPrimary,
                        unfocusedTextColor = spoke.textPrimary,
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                    ),
                )
            }
        }
    }

    if (!isSearching || matches.contextAny) {
        CollapsibleSettingsSection(
            title = "Context",
            expanded = if (isSearching) searchContextExpanded else contextExpanded,
            onToggle = {
                if (isSearching) {
                    searchContextExpanded = !searchContextExpanded
                } else {
                    contextExpanded = !contextExpanded
                }
            },
        ) {
            if (!isSearching || matches.autoCompress) {
                SwitchRow(
                    title = "Auto-Compress Context",
                    subtitle = "Automatically compacts historical turns into a memory anchor when approaching context limits.",
                    checked = autoCompress,
                    onCheckedChange = onAutoCompressChange,
                )
            }
            if (!isSearching || matches.compactionPrompt) {
                val spoke = LocalSpokeColors.current
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("Compaction prompt", color = spoke.textPrimary, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    Text(
                        "One prompt for this app. A blank value uses the standard prompt when compacting.",
                        color = spoke.textMuted,
                        fontSize = 12.sp,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val promptEntry = rememberMultiLineEntry(
                        maxLines = 8,
                        minHeight = 90.dp,
                        maxHeight = 150.dp,
                        shape = OutlinedTextFieldDefaults.shape,
                        focusedBorderColor = spoke.accentBlue,
                        unfocusedBorderColor = spoke.borderStrong,
                    )
                    OutlinedTextField(
                        value = compactionPrompt,
                        onValueChange = onCompactionPromptChange,
                        modifier = Modifier.fillMaxWidth().then(promptEntry.modifier),
                        interactionSource = promptEntry.interactionSource,
                        maxLines = promptEntry.fieldMaxLines,
                        placeholder = { Text(CompactionSplit.DEFAULT_PROMPT) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = spoke.textPrimary,
                            unfocusedTextColor = spoke.textPrimary,
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                        ),
                    )
                }
            }
            if (!isSearching || matches.preservedSteps) {
                val spoke = LocalSpokeColors.current
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("Preserved steps", color = spoke.textPrimary, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    Text(
                        "Recent messages left verbatim under the anchor, from 0 to 32. The unanswered user turn is kept either way.",
                        color = spoke.textMuted,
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
                            focusedTextColor = spoke.textPrimary,
                            unfocusedTextColor = spoke.textPrimary,
                            focusedBorderColor = spoke.accentBlue,
                            unfocusedBorderColor = spoke.borderStrong,
                        ),
                    )
                }
            }
            if (!isSearching || matches.includeTime) {
                val spoke = LocalSpokeColors.current
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Include time",
                            color = spoke.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        InfoIconButton(
                            title = "Include time",
                            infoText = "Adds the current date and timezone to the system prompt, and notes the original date when resuming an older chat. Use the Clock tool for exact time.",
                        )
                    }
                    CompactSwitch(
                        checked = includeTime,
                        onCheckedChange = onIncludeTimeChange,
                    )
                }
            }
        }
    }

    if (!isSearching || matches.toolExecutionAny) {
        CollapsibleSettingsSection(
            title = "Tool Execution",
            expanded = if (isSearching) searchToolExecutionExpanded else toolExecutionExpanded,
            onToggle = {
                if (isSearching) {
                    searchToolExecutionExpanded = !searchToolExecutionExpanded
                } else {
                    toolExecutionExpanded = !toolExecutionExpanded
                }
            },
        ) {
            if (!isSearching || matches.verboseTranscript) {
                LocalScopeSwitchRow(
                    title = "Verbose transcript",
                    subtitle = "Shows each thought and tool step. Off keeps a short Working line and the answer.",
                    value = verboseTranscript,
                    onValueChange = onVerboseTranscriptChange,
                    showThreeState = hasWebApiEndpoints,
                )
            }
            if (!isSearching || matches.expandThinking) {
                LocalScopeSwitchRow(
                    title = "Expand thinking",
                    subtitle = "Opens each thought and leaves it open. Off shows a short line until you open it.",
                    value = expandThinking,
                    onValueChange = onExpandThinkingChange,
                    showThreeState = hasWebApiEndpoints,
                )
            }
        }
    }

    if (!isSearching || matches.visionResolution) {
        CollapsibleSettingsSection(
            title = "Vision Resolution",
            expanded = if (isSearching) searchVisionResolutionExpanded else visionResolutionExpanded,
            onToggle = {
                if (isSearching) {
                    searchVisionResolutionExpanded = !searchVisionResolutionExpanded
                } else {
                    visionResolutionExpanded = !visionResolutionExpanded
                }
            },
            summary = if (visionLocalTokenBudget == 0) {
                "Local: Default · API: ${visionCloudMaxEdge}px"
            } else {
                "Local: $visionLocalTokenBudget · API: ${visionCloudMaxEdge}px"
            },
        ) {
            val spoke = LocalSpokeColors.current
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    "On-Device Token Budget",
                    color = spoke.textPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                )
                InfoIconButton(
                    title = "On-Device Token Budget",
                    infoText = "Overrides the BindX default for dynamic-resolution local vision models (clamped to each model's weight metadata, capped at 1024 tokens for on-device performance; ignored when Hub Important! is locked).\n\nApproximate resolution (at 32×32 px/token):\n• 512 tokens ≈ 0.5 MP\n• 1024 tokens ≈ 1.0 MP\nExact megapixels vary slightly by each model's patch size.",
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(0, 512, 1024).forEach { preset ->
                    FilterChip(
                        selected = visionLocalTokenBudget == preset,
                        onClick = { onVisionLocalTokenBudgetChange(preset) },
                        label = {
                            Text(
                                if (preset == 0) "BindX Default" else "$preset",
                                fontSize = 12.sp,
                            )
                        },
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    "Web API Max Image Edge",
                    color = spoke.textPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                )
                InfoIconButton(
                    title = "Web API Max Image Edge",
                    infoText = "Maximum long-edge resolution sent to Web API / cloud vision models (ignored when Hub Important! is locked).",
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(1024, 2048, 4096).forEach { edge ->
                    FilterChip(
                        selected = visionCloudMaxEdge == edge,
                        onClick = { onVisionCloudMaxEdgeChange(edge) },
                        label = { Text("${edge}px", fontSize = 12.sp) },
                    )
                }
            }
        }
    }

    val settingsContext = LocalContext.current
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            Toast.makeText(
                settingsContext,
                "Notification permission denied; background replies will still run without alerts.",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
    val createBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) onExportBackup(uri)
    }
    val restoreBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onRestoreBackup(uri)
    }

    if (!isSearching || matches.autoNameChats) {
        val spoke = LocalSpokeColors.current
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (!isSearching) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "Preserve prior thinking",
                            color = spoke.textPrimary,
                            fontSize = 14.sp,
                        )
                        InfoIconButton(
                            title = "Preserve prior thinking",
                            infoText = "Auto keeps prior turns' thinking for Web API models (sent via reasoning_content / thought) and omits it on local models to save context. Switching models mid-chat re-wraps thinking into tags the active model understands.",
                        )
                    }
                    PreservePriorThinkingToggle(
                        value = preservePriorThinkingMode,
                        onValueChange = onPreservePriorThinkingModeChange,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = "Auto-name chats",
                        color = spoke.textPrimary,
                        fontSize = 14.sp,
                    )
                    InfoIconButton(
                        title = "Auto-name chats",
                        infoText = "Generates a short title from your opening message (or picture) in a separate one-shot turn before the main reply starts.",
                    )
                }
                CompactSwitch(
                    checked = autoNameChats,
                    onCheckedChange = onAutoNameChatsChange,
                )
            }

            if (!isSearching) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "Finish replies in background",
                            color = spoke.textPrimary,
                            fontSize = 14.sp,
                        )
                        InfoIconButton(
                            title = "Finish replies in background",
                            infoText = "Allows replies to continue after leaving the app via BACKGROUND_BATCH (no wake lock or daemon elevation). Raises a notification when a reply finishes or needs your input.",
                        )
                    }
                    CompactSwitch(
                        checked = finishInBackground,
                        onCheckedChange = { enabled ->
                            onFinishInBackgroundChange(enabled)
                            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                val granted = ContextCompat.checkSelfPermission(
                                    settingsContext,
                                    Manifest.permission.POST_NOTIFICATIONS,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!granted) {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    if (!isSearching) {
        val spoke = LocalSpokeColors.current

        if (finishInBackground) {
            val lifecycleOwner = LocalLifecycleOwner.current
            var batteryStatuses by remember {
                mutableStateOf(BackgroundBatteryHelper.inspect(settingsContext))
            }
            DisposableEffect(lifecycleOwner, settingsContext) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        batteryStatuses = BackgroundBatteryHelper.inspect(settingsContext)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            val needsUnrestricted = batteryStatuses.filter { !it.unrestricted }
            if (needsUnrestricted.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .background(spoke.surfaceCard, RoundedCornerShape(10.dp))
                        .border(1.dp, spoke.borderSubtle, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Prevent screen-off disconnects",
                        color = spoke.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Tap an app below, then tap Battery and select \"Unrestricted\" so Android doesn't drop active replies when the screen locks:",
                        color = spoke.textMuted,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        needsUnrestricted.forEach { app ->
                            OutlinedButton(
                                onClick = {
                                    BackgroundBatteryHelper.openAppBatterySettings(
                                        settingsContext,
                                        app.packageName,
                                    )
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = "${app.label} → Battery",
                                    fontSize = 11.sp,
                                    color = spoke.accentBlue,
                                )
                            }
                        }
                    }
                }
            } else if (batteryStatuses.isNotEmpty()) {
                Text(
                    text = "✓ All BindX apps set to Unrestricted battery",
                    color = Color(0xFF4CAF50),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }

        var backupExpanded by rememberSaveable { mutableStateOf(false) }
        var backupFileName by rememberSaveable { mutableStateOf(ChatBackupManager.defaultBackupFileName()) }
        CollapsibleSettingsSection(
            title = "Chat Backup & Restore",
            expanded = backupExpanded,
            onToggle = { backupExpanded = !backupExpanded },
        ) {
            Text(
                text = "Export all saved chats, branches, and local attachments to a .zip archive, or restore from one.",
                color = spoke.textMuted,
                fontSize = 12.sp,
            )
            OutlinedTextField(
                value = backupFileName,
                onValueChange = { backupFileName = it },
                label = { Text("Backup filename") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = spoke.accentBlue,
                    unfocusedBorderColor = spoke.borderStrong,
                    focusedTextColor = spoke.textPrimary,
                    unfocusedTextColor = spoke.textPrimary,
                    focusedLabelColor = spoke.accentBlue,
                    unfocusedLabelColor = spoke.textMuted,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val normalized = ChatBackupManager.normalizeBackupFileName(backupFileName)
                        backupFileName = normalized
                        createBackupLauncher.launch(normalized)
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.Archive,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export ZIP", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = {
                        restoreBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.Unarchive,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Restore ZIP", fontSize = 12.sp)
                }
            }
        }
    }

    if (addingPersona) {
        PersonaEditorDialog(
            title = "New persona",
            initialName = "",
            initialPrompt = if (activePersona == null && systemPrompt.isNotBlank()) systemPrompt else "",
            onSave = { name, prompt ->
                addingPersona = false
                onAddPersona(name, prompt)
            },
            onDelete = null,
            onDismiss = { addingPersona = false },
        )
    }

    val toEdit = editingPersona
    if (toEdit != null) {
        PersonaEditorDialog(
            title = "Edit persona",
            initialName = toEdit.name,
            initialPrompt = toEdit.prompt,
            onSave = { name, prompt ->
                editingPersona = null
                onUpdatePersona(toEdit.id, name, prompt)
            },
            onDelete = {
                editingPersona = null
                onDeletePersona(toEdit.id)
            },
            onDismiss = { editingPersona = null },
        )
    }
}

@Composable
private fun PersonaEditorDialog(
    title: String,
    initialName: String,
    initialPrompt: String,
    onSave: (String, String) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val spoke = LocalSpokeColors.current
    var name by remember { mutableStateOf(initialName) }
    var prompt by remember { mutableStateOf(initialPrompt) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = spoke.surfaceOverlay,
        title = { Text(title, color = spoke.textPrimary, fontWeight = FontWeight.Medium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = spoke.textPrimary,
                        unfocusedTextColor = spoke.textPrimary,
                        focusedBorderColor = spoke.accentBlue,
                        unfocusedBorderColor = spoke.borderStrong,
                        focusedLabelColor = spoke.accentBlue,
                        unfocusedLabelColor = spoke.textMuted,
                    ),
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text("Instructions") },
                    placeholder = { Text("Blank uses the default assistant prompt.") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = spoke.textPrimary,
                        unfocusedTextColor = spoke.textPrimary,
                        focusedBorderColor = spoke.accentBlue,
                        unfocusedBorderColor = spoke.borderStrong,
                        focusedLabelColor = spoke.accentBlue,
                        unfocusedLabelColor = spoke.textMuted,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name.trim(), prompt) },
                enabled = name.trim().isNotEmpty(),
            ) {
                Text("Save", color = if (name.trim().isNotEmpty()) spoke.accentBlue else spoke.textMuted)
            }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Text("Delete", color = spoke.accentRed)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = spoke.textSecondary)
                }
            }
        },
    )
}

@Composable
internal fun CollapsibleSettingsSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    summary: String? = null,
    costSummary: String? = null,
    onInfo: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val spoke = LocalSpokeColors.current
    Surface(
        color = spoke.surfaceCard,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, spoke.borderSubtle),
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
                    color = spoke.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
                if (onInfo != null) {
                    IconButton(onClick = onInfo, modifier = Modifier.size(28.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = "About $title",
                            tint = spoke.accentBlue,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                if (summary != null || costSummary != null) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        if (summary != null) {
                            Text(
                                text = summary,
                                color = spoke.textMuted,
                                fontSize = 12.sp,
                            )
                        }
                        if (costSummary != null) {
                            Text(
                                text = costSummary,
                                color = spoke.accentBlue,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = spoke.iconSecondary,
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
private fun SettingToggleRow(
    title: String,
    subtitle: String?,
    control: @Composable () -> Unit,
) {
    val spoke = LocalSpokeColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = spoke.textPrimary, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            if (subtitle != null) {
                Text(subtitle, color = spoke.textMuted, fontSize = 12.sp)
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        control()
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    SettingToggleRow(title = title, subtitle = subtitle) {
        CompactSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun LocalScopeSwitchRow(
    title: String,
    subtitle: String?,
    value: LocalScopeToggle,
    onValueChange: (LocalScopeToggle) -> Unit,
    showThreeState: Boolean,
) {
    SettingToggleRow(title = title, subtitle = subtitle) {
        LocalScopeSwitch(
            value = value,
            onValueChange = onValueChange,
            showThreeState = showThreeState,
        )
    }
}
