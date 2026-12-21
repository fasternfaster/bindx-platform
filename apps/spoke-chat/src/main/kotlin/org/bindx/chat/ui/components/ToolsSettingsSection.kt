package org.bindx.chat.ui.components

import org.bindx.chat.ui.theme.LocalSpokeColors

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.AndroidPhoneDataProviders
import org.bindx.chat.tools.ApiScopeToggle
import org.bindx.chat.tools.CostEstimate
import org.bindx.chat.tools.DynamicTool
import org.bindx.chat.tools.LocalScopeToggle
import org.bindx.chat.tools.OfferedTool
import org.bindx.chat.tools.PictureAvailability
import org.bindx.chat.tools.PlatformToolManager
import org.bindx.chat.tools.RememberedFact
import org.bindx.chat.tools.RememberedFactDraft
import org.bindx.chat.tools.SafWorkspace
import org.bindx.chat.tools.SchemaDelivery
import org.bindx.chat.tools.SpokeTool
import org.bindx.chat.tools.SpokeToolId
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.ToolDiscovery
import org.bindx.chat.tools.ToolTokenEstimator
import org.bindx.chat.tools.WebAddress
import org.bindx.chat.tools.WebSearchEngine
import org.bindx.chat.tools.WebTools
import org.bindx.chat.tools.mcp.McpAddressPolicy
import org.bindx.chat.tools.mcp.McpConnectionStatus
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.bindx.client.PlatformToolDescriptor
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator

internal enum class EffectiveToolState {
    ACTIVE,
    INACTIVE_OFF,
    INACTIVE_API_ONLY,
    INACTIVE_GATED,
}

internal fun resolveEffectiveToolState(
    mode: ApiScopeToggle,
    localModel: Boolean,
    gateActive: Boolean = true,
    toolsSupported: Boolean = true,
): EffectiveToolState = when {
    mode == ApiScopeToggle.OFF -> EffectiveToolState.INACTIVE_OFF
    mode == ApiScopeToggle.API && localModel -> EffectiveToolState.INACTIVE_API_ONLY
    !toolsSupported || !gateActive -> EffectiveToolState.INACTIVE_GATED
    else -> EffectiveToolState.ACTIVE
}

@Composable
internal fun EffectiveStateBadge(state: EffectiveToolState) {
    val spoke = LocalSpokeColors.current
    val (label, bg, border, tint) = when (state) {
        EffectiveToolState.ACTIVE -> listOf(
            "ON",
            spoke.accentGreenContainer,
            spoke.accentGreen,
            spoke.accentGreen,
        )
        EffectiveToolState.INACTIVE_API_ONLY -> listOf(
            "API only",
            spoke.accentAmberContainer,
            spoke.accentAmber,
            spoke.accentAmber,
        )
        EffectiveToolState.INACTIVE_OFF -> listOf(
            "OFF",
            spoke.surfaceChip,
            spoke.borderStrong,
            spoke.textMuted,
        )
        EffectiveToolState.INACTIVE_GATED -> listOf(
            "OFF",
            spoke.surfaceChip,
            spoke.accentAmber.copy(alpha = 0.55f),
            spoke.accentAmber,
        )
    }
    Surface(
        color = bg as Color,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, border as Color),
    ) {
        Text(
            text = label as String,
            color = tint as Color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/**
 * Tools block in Chat & Model Settings. Each tool is a name, an info icon, and a switch.
 * The row has no subtitle. The info icon holds what the tool does, and how this model receives it.
 * An amber mark appears when the loaded model does not get the full schema.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ToolsSettingsSection(
    settings: SpokeToolSettings,
    onSettingsChange: (SpokeToolSettings) -> Unit,
    toolsSupported: Boolean,
    toolsUnsupportedReason: String? = null,
    onOpenRememberedFacts: () -> Unit = {},
    onChooseWorkspace: () -> Unit,
    onClearWorkspace: () -> Unit,
    modelLoaded: Boolean = false,
    activeModelName: String? = null,
    contextTokens: Int = 0,
    localModel: Boolean = false,
    factsInPrompt: Boolean = false,
    pictures: PictureAvailability = PictureAvailability(),
    documentsInChat: Boolean = false,
    mcpServers: List<McpServerConfig> = emptyList(),
    mcpStates: Map<String, McpServerState> = emptyMap(),
    onAddMcpServer: (String, String, Map<String, String>, Boolean) -> Result<Unit> = { _, _, _, _ -> Result.success(Unit) },
    onUpdateMcpServer: (String, String, String, Map<String, String>, Boolean) -> Result<Unit> = { _, _, _, _, _ -> Result.success(Unit) },
    onRemoveMcpServer: (String) -> Unit = {},
    onConnectMcpServer: (String) -> Unit = {},
    onDisconnectMcpServer: (String) -> Unit = {},
    onToggleMcpTool: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onToggleAllMcpTools: (String, Boolean) -> Unit = { _, _ -> },
    hasWebApiEndpoints: Boolean = false,
    onToggleMcpToolMode: (String, String, ApiScopeToggle) -> Unit = { s, t, m -> onToggleMcpTool(s, t, m.isEnabled()) },
    onToggleAllMcpToolsMode: (String, ApiScopeToggle) -> Unit = { s, m -> onToggleAllMcpTools(s, m.isEnabled()) },
    platformTools: List<PlatformToolDescriptor> = emptyList(),
    platformToolModes: Map<String, ApiScopeToggle> = emptyMap(),
    platformToolOptions: Map<String, Map<String, String>> = emptyMap(),
    onTogglePlatformToolMode: (String, ApiScopeToggle) -> Unit = { _, _ -> },
    onSetPlatformToolOption: (String, String, String) -> Unit = { _, _, _ -> },
    onRefreshPlatformTools: () -> Unit = {},
    searchQuery: String = "",
    highlightChooseWorkspace: Boolean = false,
    onClearWorkspaceHighlight: () -> Unit = {},
) {
    var infoTitle by remember { mutableStateOf<String?>(null) }
    var infoBody by remember { mutableStateOf("") }
    var infoReason by remember { mutableStateOf<String?>(null) }
    val capabilityOverlaps = remember(settings, platformTools, platformToolModes) {
        PlatformToolManager.findCapabilityOverlaps(settings, platformTools, platformToolModes)
    }
    LaunchedEffect(Unit) {
        onRefreshPlatformTools()
    }
    val isUnlimitedRounds = settings.maxRounds <= SpokeTools.UNLIMITED_ROUNDS
    var lastFiniteRounds by remember {
        mutableStateOf(
            if (isUnlimitedRounds) SpokeTools.DEFAULT_MAX_ROUNDS
            else SpokeTools.clampRounds(settings.maxRounds),
        )
    }
    var roundsText by remember(settings.maxRounds) {
        mutableStateOf(if (isUnlimitedRounds) "" else settings.maxRounds.toString())
    }
    val trimmedQuery = searchQuery.trim()
    val isSearching = trimmedQuery.isNotEmpty()
    var generalExpanded by rememberSaveable { mutableStateOf(false) }
    var memoryExpanded by rememberSaveable { mutableStateOf(false) }
    var visionExpanded by rememberSaveable { mutableStateOf(false) }
    var workspaceExpanded by rememberSaveable { mutableStateOf(false) }
    var webAccessExpanded by rememberSaveable { mutableStateOf(false) }
    var codeExpanded by rememberSaveable { mutableStateOf(false) }
    var mcpExpanded by rememberSaveable { mutableStateOf(false) }
    var platformToolsExpanded by rememberSaveable { mutableStateOf(false) }
    var searchGeneralExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    var searchMemoryExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    var searchVisionExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    var searchWorkspaceExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    var searchWebAccessExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    var searchCodeExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    var searchMcpExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    var searchPlatformToolsExpanded by remember(trimmedQuery) { mutableStateOf(true) }
    val workspaceBringIntoViewRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(highlightChooseWorkspace) {
        if (highlightChooseWorkspace) {
            workspaceExpanded = true
            withFrameNanos { }
            workspaceBringIntoViewRequester.bringIntoView()
        }
    }
    var pendingWebAccessMode by remember { mutableStateOf<ApiScopeToggle?>(null) }
    var editingCustomSearch by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val locationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val allowed = grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (!allowed) {
            Toast.makeText(context, "Location permission is not granted", Toast.LENGTH_SHORT).show()
        }
    }
    val contactsPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            Toast.makeText(context, "Contacts permission is not granted", Toast.LENGTH_SHORT).show()
        }
    }
    val calendarPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            Toast.makeText(context, "Calendar permission is not granted", Toast.LENGTH_SHORT).show()
        }
    }

    val generalTools = remember { SettingsSearch.generalTools() }
    val memoryTools = remember { SettingsSearch.memoryTools() }
    val visionTools = remember { SettingsSearch.visionTools() }
    val workspaceTools = remember { SettingsSearch.workspaceTools() }
    val webTools = remember { SettingsSearch.webTools() }
    val codeTools = remember { SettingsSearch.codeTools() }
    val matches = remember(trimmedQuery, settings, mcpServers, mcpStates) {
        SettingsSearch.matchTools(trimmedQuery, settings, mcpServers, mcpStates)
    }

    val showInfo: (String, String, String?) -> Unit = { title, body, reason ->
        infoTitle = title
        infoBody = body
        infoReason = reason
    }

    val openFactsEditor: () -> Unit = onOpenRememberedFacts

    val allExpanded = generalExpanded && memoryExpanded && visionExpanded && workspaceExpanded && webAccessExpanded && codeExpanded && mcpExpanded && platformToolsExpanded

    var showEffective by rememberSaveable { mutableStateOf(false) }
    val effectiveActive = showEffective && modelLoaded
    val effectiveLocalModel: Boolean? = if (effectiveActive) localModel else null
    val masterEffective = !effectiveActive || (toolsSupported && SpokeTools.isMasterActive(settings, localModel))
    val workspaceAccessEffective = if (effectiveActive) {
        masterEffective && SpokeTools.isWorkspaceAccessActive(settings, localModel)
    } else {
        settings.workspaceAccess
    }
    val webAccessEffective = if (effectiveActive) {
        masterEffective && SpokeTools.isWebAccessActive(settings, localModel)
    } else {
        settings.webAccess
    }
    val codeAccessEffective = if (effectiveActive) {
        masterEffective && SpokeTools.isCodeAccessActive(settings, localModel)
    } else {
        settings.codeAccess
    }

    val totalToolsCost = remember(settings, mcpServers, mcpStates, effectiveLocalModel, toolsSupported) {
        if (effectiveActive && !toolsSupported) {
            CostEstimate.ZERO
        } else {
            ToolTokenEstimator.totalEnabledToolsCost(settings, mcpServers, mcpStates, effectiveLocalModel)
        }
    }
    val spoke = LocalSpokeColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (!isSearching) {
            Surface(
                color = spoke.surfaceCard,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, spoke.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (modelLoaded) {
                            Surface(
                                color = if (localModel) spoke.accentGreenContainer else spoke.accentBlueContainer,
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = if (localModel) "LOCAL" else "API",
                                    color = if (localModel) spoke.accentGreen else spoke.accentBlue,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = activeModelName?.takeIf { it.isNotBlank() }
                                    ?: if (localModel) "Local model" else "Web API model",
                                color = spoke.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Text(
                                text = "No model loaded",
                                color = spoke.textMuted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Effective",
                            color = if (modelLoaded) spoke.textSecondary else spoke.textMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        CompactSwitch(
                            checked = showEffective,
                            onCheckedChange = { showEffective = it },
                            enabled = modelLoaded,
                        )
                    }
                }
            }
        }
        if (!isSearching || matches.master) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Tools",
                        color = spoke.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    )
                    InfoIcon(
                        contentDescription = "About tools",
                        onClick = { showInfo("Tools", ToolTokenEstimator.TOOLS_MASTER_INFO, null) },
                    )
                    Text(
                        text = ToolTokenEstimator.formatTokens(totalToolsCost.tokens),
                        color = if (masterEffective && totalToolsCost.tokens > 0) spoke.accentBlue else spoke.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
                if (effectiveActive) {
                    EffectiveStateBadge(
                        resolveEffectiveToolState(
                            mode = SpokeTools.masterMode(settings),
                            localModel = localModel,
                            gateActive = true,
                            toolsSupported = toolsSupported,
                        ),
                    )
                } else {
                    ApiScopeSwitch(
                        value = SpokeTools.masterMode(settings),
                        onValueChange = { onSettingsChange(SpokeTools.withMasterMode(settings, it)) },
                        showThreeState = hasWebApiEndpoints,
                        enabled = toolsSupported,
                    )
                }
            }
        }
        if (!toolsSupported && (!isSearching || matches.any)) {
            Text(
                toolsUnsupportedReason ?: SpokeTools.TEMPLATE_REASON,
                color = Color(0xFFFFB74D),
                fontSize = 12.sp,
            )
        }
        if (!isSearching || matches.maxRounds) {
            RoundsRow(
                roundsText = roundsText,
                unlimited = isUnlimitedRounds,
                enabled = toolsSupported,
                onInfo = { showInfo("Max tool rounds", SpokeTools.ROUNDS_INFO, null) },
                onToggleUnlimited = {
                    if (isUnlimitedRounds) {
                        onSettingsChange(settings.copy(maxRounds = lastFiniteRounds))
                    } else {
                        lastFiniteRounds = SpokeTools.clampRounds(settings.maxRounds)
                        onSettingsChange(settings.copy(maxRounds = SpokeTools.UNLIMITED_ROUNDS))
                    }
                },
                onRoundsText = { digits ->
                    roundsText = digits
                    val parsed = digits.toIntOrNull() ?: return@RoundsRow
                    val clamped = SpokeTools.clampRounds(parsed)
                    if (clamped > SpokeTools.UNLIMITED_ROUNDS) {
                        lastFiniteRounds = clamped
                    }
                    onSettingsChange(settings.copy(maxRounds = clamped))
                },
            )
        }
        if (!isSearching) {
            DeferredDiscoveryRow(
                mode = settings.deferredDiscovery,
                showThreeState = hasWebApiEndpoints,
                enabled = toolsSupported,
                onInfo = {
                    showInfo("Deferred tool discovery", ToolTokenEstimator.DEFERRED_DISCOVERY_INFO, null)
                },
                onModeChange = {
                    onSettingsChange(SpokeTools.withDeferredDiscoveryMode(settings, it))
                },
            )
        }
        if (!isSearching) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Tool sections",
                    color = spoke.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                TextButton(
                    onClick = {
                        val next = !allExpanded
                        generalExpanded = next
                        memoryExpanded = next
                        visionExpanded = next
                        workspaceExpanded = next
                        webAccessExpanded = next
                        codeExpanded = next
                        mcpExpanded = next
                        platformToolsExpanded = next
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        if (allExpanded) "Collapse all" else "Expand all",
                        color = spoke.accentBlue,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        if (!isSearching && settings.alwaysApprovedTools.isNotEmpty()) {
            SavedToolApprovalsCard(
                approvedTools = settings.alwaysApprovedTools,
                onResetTool = { fn ->
                    onSettingsChange(SpokeTools.withAlwaysApproved(settings, fn, approved = false))
                },
                onResetAll = {
                    onSettingsChange(settings.copy(alwaysApprovedTools = emptySet()))
                },
            )
        }

        val shownGeneralTools = if (isSearching) matches.generalTools else generalTools
        val showDocuments = !isSearching || matches.documents
        val showCanvas = !isSearching || matches.canvas
        if (!isSearching || matches.generalAny) {
            val generalOnCount = if (effectiveActive) {
                generalTools.count { masterEffective && SpokeTools.enabledForModel(settings, it.id, localModel) } +
                    (if (masterEffective && SpokeTools.isDocumentsActive(settings, localModel)) 1 else 0) +
                    (if (masterEffective && SpokeTools.isCanvasActive(settings, localModel)) 1 else 0)
            } else {
                generalTools.count { SpokeTools.enabled(settings, it.id) } +
                    (if (settings.documents) 1 else 0) +
                    (if (settings.canvas) 1 else 0)
            }
            val generalCost = remember(settings, generalTools, effectiveLocalModel, toolsSupported) {
                if (effectiveActive && !toolsSupported) {
                    CostEstimate.ZERO
                } else {
                    ToolTokenEstimator.sectionEnabledCost(
                        settings,
                        generalTools,
                        includeDocuments = true,
                        localModel = effectiveLocalModel,
                    )
                }
            }
            CollapsibleSettingsSection(
                title = "General",
                expanded = if (isSearching) searchGeneralExpanded else generalExpanded,
                onToggle = {
                    if (isSearching) {
                        searchGeneralExpanded = !searchGeneralExpanded
                    } else {
                        generalExpanded = !generalExpanded
                    }
                },
                summary = "$generalOnCount/${generalTools.size + 2} on",
                costSummary = ToolTokenEstimator.formatSectionCost(generalCost),
                onInfo = { showInfo("General tools", ToolTokenEstimator.GENERAL_SECTION_INFO, null) },
            ) {
                var documentsRendered = false
                shownGeneralTools.forEach { tool ->
                    CatalogToolRow(
                        tool = tool,
                        mode = SpokeTools.savedMode(settings, tool.id),
                        showThreeState = hasWebApiEndpoints,
                        enabled = toolsSupported,
                        indent = false,
                        settings = settings,
                        toolsSupported = toolsSupported,
                        modelLoaded = modelLoaded,
                        contextTokens = contextTokens,
                        localModel = localModel,
                        factsInPrompt = factsInPrompt,
                        pictures = pictures,
                        documentsInChat = documentsInChat,
                        searchCaption = if (isSearching) SettingsSearch.toolSearchCaption(tool) else null,
                        effectiveActive = effectiveActive,
                        effectiveGateActive = masterEffective,
                        onModeChange = { mode ->
                            onSettingsChange(SpokeTools.withMode(settings, tool.id, mode))
                            if (mode.isEnabled()) {
                                when (tool.id) {
                                    SpokeToolId.GET_LOCATION -> locationPermission.launch(
                                        arrayOf(
                                            Manifest.permission.ACCESS_COARSE_LOCATION,
                                            Manifest.permission.ACCESS_FINE_LOCATION,
                                        ),
                                    )
                                    SpokeToolId.SEARCH_CONTACTS ->
                                        contactsPermission.launch(Manifest.permission.READ_CONTACTS)
                                    SpokeToolId.SEARCH_CALENDAR ->
                                        calendarPermission.launch(Manifest.permission.READ_CALENDAR)
                                    else -> Unit
                                }
                            }
                        },
                        onShowInfo = showInfo,
                    )
                    if ((tool.id == SpokeToolId.SEARCH_CONTACTS || tool.id == SpokeToolId.SEARCH_CALENDAR) &&
                        (SpokeTools.savedMode(settings, tool.id).isEnabled() ||
                            SpokeTools.isAlwaysApproved(settings, tool.functionName))
                    ) {
                        PhoneDataApprovalRow(
                            alwaysApproved = SpokeTools.isAlwaysApproved(settings, tool.functionName),
                            onAlwaysChange = { always ->
                                onSettingsChange(SpokeTools.withAlwaysApproved(settings, tool.functionName, always))
                            },
                        )
                    }
                    if (tool.id == SpokeToolId.ASK_USER && (showDocuments || showCanvas)) {
                        documentsRendered = true
                        if (showDocuments) {
                            DocumentsCatalogRow(
                                settings = settings,
                                hasWebApiEndpoints = hasWebApiEndpoints,
                                toolsSupported = toolsSupported,
                                modelLoaded = modelLoaded,
                                contextTokens = contextTokens,
                                localModel = localModel,
                                factsInPrompt = factsInPrompt,
                                pictures = pictures,
                                documentsInChat = documentsInChat,
                                searchCaption = if (isSearching) SettingsSearch.documentsSearchCaption() else null,
                                effectiveActive = effectiveActive,
                                effectiveGateActive = masterEffective,
                                onSettingsChange = onSettingsChange,
                                onShowInfo = showInfo,
                            )
                        }
                        if (showCanvas) {
                            val canvasMode = SpokeTools.canvasMode(settings)
                            CanvasRow(
                                mode = canvasMode,
                                showThreeState = hasWebApiEndpoints,
                                enabled = toolsSupported,
                                searchCaption = if (isSearching) SettingsSearch.canvasSearchCaption() else null,
                                effectiveState = if (effectiveActive) {
                                    resolveEffectiveToolState(
                                        mode = canvasMode,
                                        localModel = localModel,
                                        gateActive = masterEffective,
                                        toolsSupported = toolsSupported,
                                    )
                                } else {
                                    null
                                },
                                onModeChange = { onSettingsChange(SpokeTools.withCanvasMode(settings, it)) },
                                onInfo = { showInfo("Interactive canvas", SpokeTools.CANVAS_INFO, null) },
                            )
                        }
                    }
                }
                if ((showDocuments || showCanvas) && !documentsRendered) {
                    if (showDocuments) {
                        DocumentsCatalogRow(
                            settings = settings,
                            hasWebApiEndpoints = hasWebApiEndpoints,
                            toolsSupported = toolsSupported,
                            modelLoaded = modelLoaded,
                            contextTokens = contextTokens,
                            localModel = localModel,
                            factsInPrompt = factsInPrompt,
                            pictures = pictures,
                            documentsInChat = documentsInChat,
                            searchCaption = if (isSearching) SettingsSearch.documentsSearchCaption() else null,
                            effectiveActive = effectiveActive,
                            effectiveGateActive = masterEffective,
                            onSettingsChange = onSettingsChange,
                            onShowInfo = showInfo,
                        )
                    }
                    if (showCanvas) {
                        val canvasMode = SpokeTools.canvasMode(settings)
                        CanvasRow(
                            mode = canvasMode,
                            showThreeState = hasWebApiEndpoints,
                            enabled = toolsSupported,
                            searchCaption = if (isSearching) SettingsSearch.canvasSearchCaption() else null,
                            effectiveState = if (effectiveActive) {
                                resolveEffectiveToolState(
                                    mode = canvasMode,
                                    localModel = localModel,
                                    gateActive = masterEffective,
                                    toolsSupported = toolsSupported,
                                )
                            } else {
                                null
                            },
                            onModeChange = { onSettingsChange(SpokeTools.withCanvasMode(settings, it)) },
                            onInfo = { showInfo("Interactive canvas", SpokeTools.CANVAS_INFO, null) },
                        )
                    }
                }
            }
        }

        val shownMemoryTools = if (isSearching) matches.memoryTools else memoryTools
        if (!isSearching || matches.memoryAny) {
            val memoryOnCount = if (effectiveActive) {
                memoryTools.count { masterEffective && SpokeTools.enabledForModel(settings, it.id, localModel) }
            } else {
                memoryTools.count { SpokeTools.enabled(settings, it.id) }
            }
            val memoryCost = remember(settings, memoryTools, effectiveLocalModel, toolsSupported) {
                if (effectiveActive && !toolsSupported) {
                    CostEstimate.ZERO
                } else {
                    ToolTokenEstimator.sectionEnabledCost(settings, memoryTools, localModel = effectiveLocalModel)
                }
            }
            CollapsibleSettingsSection(
                title = "Memory",
                expanded = if (isSearching) searchMemoryExpanded else memoryExpanded,
                onToggle = {
                    if (isSearching) {
                        searchMemoryExpanded = !searchMemoryExpanded
                    } else {
                        memoryExpanded = !memoryExpanded
                    }
                },
                summary = "$memoryOnCount/${memoryTools.size} on",
                costSummary = ToolTokenEstimator.formatSectionCost(memoryCost),
                onInfo = { showInfo("Memory tools", ToolTokenEstimator.MEMORY_SECTION_INFO, null) },
            ) {
                shownMemoryTools.forEach { tool ->
                    CatalogToolRow(
                        tool = tool,
                        mode = SpokeTools.savedMode(settings, tool.id),
                        showThreeState = hasWebApiEndpoints,
                        enabled = toolsSupported,
                        indent = false,
                        settings = settings,
                        toolsSupported = toolsSupported,
                        modelLoaded = modelLoaded,
                        contextTokens = contextTokens,
                        localModel = localModel,
                        factsInPrompt = factsInPrompt,
                        pictures = pictures,
                        documentsInChat = documentsInChat,
                        searchCaption = if (isSearching) SettingsSearch.toolSearchCaption(tool) else null,
                        effectiveActive = effectiveActive,
                        effectiveGateActive = masterEffective,
                        onModeChange = { mode ->
                            onSettingsChange(SpokeTools.withMode(settings, tool.id, mode))
                        },
                        onShowInfo = showInfo,
                        onEditFacts = if (tool.id == SpokeToolId.REMEMBER) openFactsEditor else null,
                    )
                }
            }
        }

        val shownVisionTools = if (isSearching) matches.visionTools else visionTools
        if (!isSearching || matches.visionAny) {
            val visionOnCount = if (effectiveActive) {
                visionTools.count { masterEffective && SpokeTools.enabledForModel(settings, it.id, localModel) }
            } else {
                visionTools.count { SpokeTools.enabled(settings, it.id) }
            }
            val visionCost = remember(settings, visionTools, effectiveLocalModel, toolsSupported) {
                if (effectiveActive && !toolsSupported) {
                    CostEstimate.ZERO
                } else {
                    ToolTokenEstimator.sectionEnabledCost(settings, visionTools, localModel = effectiveLocalModel)
                }
            }
            CollapsibleSettingsSection(
                title = "Vision",
                expanded = if (isSearching) searchVisionExpanded else visionExpanded,
                onToggle = {
                    if (isSearching) {
                        searchVisionExpanded = !searchVisionExpanded
                    } else {
                        visionExpanded = !visionExpanded
                    }
                },
                summary = "$visionOnCount/${visionTools.size} on",
                costSummary = ToolTokenEstimator.formatSectionCost(visionCost),
                onInfo = {
                    showInfo(
                        "Vision tools",
                        "Tools for inspecting attached pictures at higher detail, asking a separate vision model, or generating images.",
                        null,
                    )
                },
            ) {
                shownVisionTools.forEach { tool ->
                    CatalogToolRow(
                        tool = tool,
                        mode = SpokeTools.savedMode(settings, tool.id),
                        showThreeState = hasWebApiEndpoints,
                        enabled = toolsSupported,
                        indent = false,
                        settings = settings,
                        toolsSupported = toolsSupported,
                        modelLoaded = modelLoaded,
                        contextTokens = contextTokens,
                        localModel = localModel,
                        factsInPrompt = factsInPrompt,
                        pictures = pictures,
                        documentsInChat = documentsInChat,
                        searchCaption = if (isSearching) SettingsSearch.toolSearchCaption(tool) else null,
                        effectiveActive = effectiveActive,
                        effectiveGateActive = masterEffective,
                        onModeChange = { mode ->
                            onSettingsChange(SpokeTools.withMode(settings, tool.id, mode))
                        },
                        onShowInfo = showInfo,
                    )
                }
            }
        }

        val shownWorkspaceTools = if (isSearching) matches.workspaceTools else workspaceTools
        val showWorkspaceFolder = !isSearching || matches.workspaceFolder
        if (!isSearching || matches.workspaceAny) {
            val workspaceOnCount = if (effectiveActive) {
                workspaceTools.count { masterEffective && SpokeTools.enabledForModel(settings, it.id, localModel) }
            } else {
                workspaceTools.count { SpokeTools.saved(settings, it.id) }
            }
            val workspaceSummary = if (effectiveActive) {
                when {
                    !masterEffective -> "Off"
                    SpokeTools.workspaceAccessMode(settings) == ApiScopeToggle.API && localModel -> "API only"
                    !workspaceAccessEffective -> "Off"
                    settings.workspaceUri.isBlank() -> "No folder"
                    else -> "$workspaceOnCount/${workspaceTools.size} on"
                }
            } else if (!settings.workspaceAccess) {
                "Off"
            } else if (settings.workspaceUri.isBlank()) {
                "No folder"
            } else {
                "$workspaceOnCount/${workspaceTools.size} on"
            }
            val workspaceCost = remember(settings, workspaceTools, effectiveLocalModel, toolsSupported) {
                if (effectiveActive && !toolsSupported) {
                    CostEstimate.ZERO
                } else {
                    ToolTokenEstimator.sectionEnabledCost(
                        settings,
                        workspaceTools,
                        requireWorkspace = true,
                        localModel = effectiveLocalModel,
                    )
                }
            }
            CollapsibleSettingsSection(
                title = "Workspace",
                expanded = if (isSearching) searchWorkspaceExpanded else workspaceExpanded,
                onToggle = {
                    if (isSearching) {
                        searchWorkspaceExpanded = !searchWorkspaceExpanded
                    } else {
                        workspaceExpanded = !workspaceExpanded
                    }
                },
                summary = workspaceSummary,
                costSummary = ToolTokenEstimator.formatSectionCost(workspaceCost),
                onInfo = { showInfo("Workspace tools", ToolTokenEstimator.WORKSPACE_SECTION_INFO, null) },
            ) {
                if (showWorkspaceFolder) {
                    WorkspaceRow(
                        mode = SpokeTools.workspaceAccessMode(settings),
                        showThreeState = hasWebApiEndpoints,
                        enabled = toolsSupported,
                        effectiveState = if (effectiveActive) {
                            resolveEffectiveToolState(
                                mode = SpokeTools.workspaceAccessMode(settings),
                                localModel = localModel,
                                gateActive = masterEffective,
                                toolsSupported = toolsSupported,
                            )
                        } else {
                            null
                        },
                        path = workspaceFolderPath(settings),
                        chosen = settings.workspaceUri.isNotBlank(),
                        highlightChoose = highlightChooseWorkspace,
                        onModeChange = { onSettingsChange(SpokeTools.withWorkspaceAccessMode(settings, it)) },
                        onChoose = {
                            onClearWorkspaceHighlight()
                            onChooseWorkspace()
                        },
                        onClear = if (settings.workspaceUri.isBlank()) null else onClearWorkspace,
                        onInfo = { showInfo("Workspace", SpokeTools.WORKSPACE_INFO, null) },
                        modifier = Modifier.bringIntoViewRequester(workspaceBringIntoViewRequester),
                    )
                }
                shownWorkspaceTools.forEach { tool ->
                    CatalogToolRow(
                        tool = tool,
                        mode = SpokeTools.savedMode(settings, tool.id),
                        showThreeState = hasWebApiEndpoints,
                        enabled = toolsSupported && settings.workspaceAccess && settings.workspaceUri.isNotBlank(),
                        indent = showWorkspaceFolder,
                        settings = settings,
                        toolsSupported = toolsSupported,
                        modelLoaded = modelLoaded,
                        contextTokens = contextTokens,
                        localModel = localModel,
                        factsInPrompt = factsInPrompt,
                        pictures = pictures,
                        documentsInChat = documentsInChat,
                        searchCaption = if (isSearching) SettingsSearch.toolSearchCaption(tool) else null,
                        effectiveActive = effectiveActive,
                        effectiveGateActive = workspaceAccessEffective && settings.workspaceUri.isNotBlank(),
                        onModeChange = { onSettingsChange(SpokeTools.withMode(settings, tool.id, it)) },
                        onShowInfo = showInfo,
                    )
                }
            }
        }

        val shownWebTools = if (isSearching) matches.webTools else webTools
        val showWebAccessGate = !isSearching || matches.webAccessGate
        if (!isSearching || matches.webAny) {
            val webOnCount = if (effectiveActive) {
                webTools.count { masterEffective && SpokeTools.enabledForModel(settings, it.id, localModel) }
            } else {
                webTools.count { SpokeTools.saved(settings, it.id) }
            }
            val webSummary = if (effectiveActive) {
                when {
                    !masterEffective -> "Off"
                    SpokeTools.webAccessMode(settings) == ApiScopeToggle.API && localModel -> "API only"
                    !webAccessEffective -> "Off"
                    else -> "$webOnCount/${webTools.size} on"
                }
            } else if (!settings.webAccess) {
                "Off"
            } else {
                "$webOnCount/${webTools.size} on"
            }
            val webCost = remember(settings, webTools, effectiveLocalModel, toolsSupported) {
                if (effectiveActive && !toolsSupported) {
                    CostEstimate.ZERO
                } else {
                    ToolTokenEstimator.sectionEnabledCost(
                        settings,
                        webTools,
                        requireWebAccess = true,
                        localModel = effectiveLocalModel,
                    )
                }
            }
            CollapsibleSettingsSection(
                title = "Web Access",
                expanded = if (isSearching) searchWebAccessExpanded else webAccessExpanded,
                onToggle = {
                    if (isSearching) {
                        searchWebAccessExpanded = !searchWebAccessExpanded
                    } else {
                        webAccessExpanded = !webAccessExpanded
                    }
                },
                summary = webSummary,
                costSummary = ToolTokenEstimator.formatSectionCost(webCost),
                onInfo = { showInfo("Web access tools", ToolTokenEstimator.WEB_SECTION_INFO, null) },
            ) {
                if (showWebAccessGate) {
                    WebAccessRow(
                        mode = SpokeTools.webAccessMode(settings),
                        showThreeState = hasWebApiEndpoints,
                        enabled = toolsSupported,
                        effectiveState = if (effectiveActive) {
                            resolveEffectiveToolState(
                                mode = SpokeTools.webAccessMode(settings),
                                localModel = localModel,
                                gateActive = masterEffective,
                                toolsSupported = toolsSupported,
                            )
                        } else {
                            null
                        },
                        onModeChange = { want ->
                            if (!want.isEnabled()) {
                                onSettingsChange(SpokeTools.withWebAccessMode(settings, ApiScopeToggle.OFF))
                            } else if (settings.webAccessExplained) {
                                onSettingsChange(SpokeTools.withWebAccessMode(settings, want))
                            } else {
                                pendingWebAccessMode = want
                            }
                        },
                        onInfo = { showInfo("Web access", SpokeTools.WEB_ACCESS_INFO, null) },
                    )
                }
                shownWebTools.forEach { tool ->
                    val overlapKey = when (tool.id) {
                        SpokeToolId.WEB_SEARCH -> PlatformToolManager.KEY_BUILTIN_WEB_SEARCH
                        SpokeToolId.OPEN_PAGE -> PlatformToolManager.KEY_BUILTIN_OPEN_PAGE
                        else -> null
                    }
                    val overlapNames = overlapKey?.let { capabilityOverlaps[it] }.orEmpty()
                    val overlapText = if (overlapNames.isNotEmpty()) {
                        "Duplicates functionality with ${overlapNames.joinToString(", ")}. Enabling multiple similar tools can confuse the model and adds extra prompt tokens."
                    } else {
                        null
                    }
                    CatalogToolRow(
                        tool = tool,
                        mode = SpokeTools.savedMode(settings, tool.id),
                        showThreeState = hasWebApiEndpoints,
                        enabled = toolsSupported && settings.webAccess,
                        indent = showWebAccessGate,
                        settings = settings,
                        toolsSupported = toolsSupported,
                        modelLoaded = modelLoaded,
                        contextTokens = contextTokens,
                        localModel = localModel,
                        factsInPrompt = factsInPrompt,
                        pictures = pictures,
                        documentsInChat = documentsInChat,
                        searchCaption = if (isSearching) SettingsSearch.toolSearchCaption(tool) else null,
                        effectiveActive = effectiveActive,
                        effectiveGateActive = webAccessEffective,
                        overlapWarning = overlapText,
                        onOverlapInfo = overlapText?.let { msg ->
                            { showInfo("${tool.title} overlap", msg, null) }
                        },
                        onModeChange = { onSettingsChange(SpokeTools.withMode(settings, tool.id, it)) },
                        onShowInfo = showInfo,
                    )
                    if (tool.id == SpokeToolId.WEB_SEARCH) {
                        WebSearchOptionsBlock(
                            settings = settings,
                            indent = showWebAccessGate,
                            enabled = toolsSupported && settings.webAccess && settings.webSearch,
                            contextTokens = contextTokens,
                            onSelectEngine = { engine ->
                                onSettingsChange(settings.copy(webSearchEngine = engine))
                            },
                            onResultsChange = { nextCount ->
                                onSettingsChange(
                                    settings.copy(webSearchMaxResults = WebTools.clampResults(nextCount)),
                                )
                            },
                            onConfigureCustom = { editingCustomSearch = true },
                        )
                    }
                }
            }
        }

        val shownCodeTools = if (isSearching) matches.codeTools else codeTools
        val showCodeAccessGate = !isSearching || matches.codeAccessGate
        if (!isSearching || matches.codeAny) {
            val codeOnCount = if (effectiveActive) {
                codeTools.count { masterEffective && SpokeTools.enabledForModel(settings, it.id, localModel) }
            } else {
                codeTools.count { SpokeTools.saved(settings, it.id) }
            }
            val codeSummary = if (effectiveActive) {
                when {
                    !masterEffective -> "Off"
                    SpokeTools.codeAccessMode(settings) == ApiScopeToggle.API && localModel -> "API only"
                    !codeAccessEffective -> "Off"
                    else -> "$codeOnCount/${codeTools.size} on"
                }
            } else if (!settings.codeAccess) {
                "Off"
            } else {
                "$codeOnCount/${codeTools.size} on"
            }
            val codeCost = remember(settings, codeTools, effectiveLocalModel, toolsSupported) {
                if (effectiveActive && !toolsSupported) {
                    CostEstimate.ZERO
                } else {
                    ToolTokenEstimator.sectionEnabledCost(
                        settings,
                        codeTools,
                        requireCodeAccess = true,
                        localModel = effectiveLocalModel,
                    )
                }
            }
            CollapsibleSettingsSection(
                title = "Code",
                expanded = if (isSearching) searchCodeExpanded else codeExpanded,
                onToggle = {
                    if (isSearching) {
                        searchCodeExpanded = !searchCodeExpanded
                    } else {
                        codeExpanded = !codeExpanded
                    }
                },
                summary = codeSummary,
                costSummary = ToolTokenEstimator.formatSectionCost(codeCost),
                onInfo = { showInfo("Code tools", ToolTokenEstimator.CODE_SECTION_INFO, null) },
            ) {
                if (showCodeAccessGate) {
                    CodeAccessRow(
                        mode = SpokeTools.codeAccessMode(settings),
                        showThreeState = hasWebApiEndpoints,
                        enabled = toolsSupported,
                        effectiveState = if (effectiveActive) {
                            resolveEffectiveToolState(
                                mode = SpokeTools.codeAccessMode(settings),
                                localModel = localModel,
                                gateActive = masterEffective,
                                toolsSupported = toolsSupported,
                            )
                        } else {
                            null
                        },
                        onModeChange = { onSettingsChange(SpokeTools.withCodeAccessMode(settings, it)) },
                        onInfo = { showInfo("Code", SpokeTools.CODE_ACCESS_INFO, null) },
                    )
                }
                shownCodeTools.forEach { tool ->
                    CatalogToolRow(
                        tool = tool,
                        mode = SpokeTools.savedMode(settings, tool.id),
                        showThreeState = hasWebApiEndpoints,
                        enabled = toolsSupported && settings.codeAccess,
                        indent = showCodeAccessGate,
                        settings = settings,
                        toolsSupported = toolsSupported,
                        modelLoaded = modelLoaded,
                        contextTokens = contextTokens,
                        localModel = localModel,
                        factsInPrompt = factsInPrompt,
                        pictures = pictures,
                        documentsInChat = documentsInChat,
                        searchCaption = if (isSearching) SettingsSearch.toolSearchCaption(tool) else null,
                        effectiveActive = effectiveActive,
                        effectiveGateActive = codeAccessEffective,
                        onModeChange = { onSettingsChange(SpokeTools.withMode(settings, tool.id, it)) },
                        onShowInfo = showInfo,
                    )
                }
            }
        }

        if (!isSearching || matches.showMcpSection) {
            val mcpTotalTools = remember(mcpServers, mcpStates) {
                mcpServers.sumOf { server ->
                    val state = mcpStates[server.id]
                    if (state?.status == McpConnectionStatus.CONNECTED) state.tools.size else 0
                }
            }
            val mcpOnTools = remember(
                mcpServers,
                mcpStates,
                effectiveActive,
                masterEffective,
                webAccessEffective,
                localModel,
            ) {
                mcpServers.sumOf { server ->
                    val state = mcpStates[server.id]
                    if (state?.status != McpConnectionStatus.CONNECTED) {
                        0
                    } else if (effectiveActive) {
                        if (!masterEffective || !McpAddressPolicy.isAllowedNow(server.url, webAccessEffective)) {
                            0
                        } else {
                            state.tools.count { server.toolMode(it.remoteName).isActive(localModel) }
                        }
                    } else {
                        state.tools.count { it.remoteName in server.enabledTools }
                    }
                }
            }
            val mcpCost = remember(
                mcpServers,
                mcpStates,
                effectiveActive,
                toolsSupported,
                masterEffective,
                webAccessEffective,
                effectiveLocalModel,
            ) {
                if (effectiveActive && (!toolsSupported || !masterEffective)) {
                    CostEstimate.ZERO
                } else {
                    var totalChars = 0
                    for (server in mcpServers) {
                        if (!McpAddressPolicy.isAllowedNow(server.url, webAccessEffective)) continue
                        val state = mcpStates[server.id] ?: continue
                        totalChars += ToolTokenEstimator.mcpServerEnabledCost(
                            server,
                            state,
                            effectiveLocalModel,
                        ).chars
                    }
                    CostEstimate.fromChars(totalChars)
                }
            }
            CollapsibleSettingsSection(
                title = "MCP Servers",
                expanded = if (isSearching) searchMcpExpanded else mcpExpanded,
                onToggle = {
                    if (isSearching) {
                        searchMcpExpanded = !searchMcpExpanded
                    } else {
                        mcpExpanded = !mcpExpanded
                    }
                },
                summary = "$mcpOnTools/$mcpTotalTools on",
                costSummary = ToolTokenEstimator.formatSectionCost(mcpCost),
            ) {
                McpSettingsSection(
                    servers = mcpServers,
                    states = mcpStates,
                    webAccess = webAccessEffective,
                    toolsSupported = toolsSupported,
                    hasWebApiEndpoints = hasWebApiEndpoints,
                    onAddServer = onAddMcpServer,
                    onUpdateServer = onUpdateMcpServer,
                    onRemoveServer = onRemoveMcpServer,
                    onConnectServer = onConnectMcpServer,
                    onDisconnectServer = onDisconnectMcpServer,
                    onToggleTool = onToggleMcpTool,
                    onToggleAllTools = onToggleAllMcpTools,
                    onToggleToolMode = onToggleMcpToolMode,
                    onToggleAllToolsMode = onToggleAllMcpToolsMode,
                    searchQuery = trimmedQuery,
                    showTopDivider = false,
                    showSectionHeader = false,
                    effectiveLocalModel = effectiveLocalModel,
                    masterEffective = masterEffective,
                )
            }
        }

        PlatformToolsSettingsSection(
            tools = platformTools,
            modes = platformToolModes,
            options = platformToolOptions,
            overlaps = capabilityOverlaps,
            webAccess = webAccessEffective,
            toolsSupported = toolsSupported,
            hasWebApiEndpoints = hasWebApiEndpoints,
            effectiveActive = effectiveActive,
            localModel = localModel,
            masterEffective = masterEffective,
            expanded = if (isSearching) searchPlatformToolsExpanded else platformToolsExpanded,
            onToggle = {
                if (isSearching) {
                    searchPlatformToolsExpanded = !searchPlatformToolsExpanded
                } else {
                    platformToolsExpanded = !platformToolsExpanded
                }
            },
            searchQuery = trimmedQuery,
            onToggleMode = onTogglePlatformToolMode,
            onSetOption = onSetPlatformToolOption,
            onRefresh = onRefreshPlatformTools,
            onShowInfo = showInfo,
        )
    }

    val pendingWebMode = pendingWebAccessMode
    if (pendingWebMode != null) {
        WebAccessExplainerDialog(
            onEnable = {
                pendingWebAccessMode = null
                onSettingsChange(
                    SpokeTools.withWebAccessMode(settings, pendingWebMode).copy(webAccessExplained = true),
                )
            },
            onDismiss = { pendingWebAccessMode = null },
        )
    }

    if (editingCustomSearch) {
        CustomSearchEngineDialog(
            initialUrl = settings.webSearchCustomUrl,
            initialHeaders = settings.webSearchCustomHeaders,
            onDismiss = { editingCustomSearch = false },
            onSave = { url, headers ->
                onSettingsChange(
                    settings.copy(
                        webSearchEngine = WebSearchEngine.CUSTOM,
                        webSearchCustomUrl = url,
                        webSearchCustomHeaders = headers,
                    ),
                )
                editingCustomSearch = false
            },
        )
    }

    val title = infoTitle
    if (title != null) {
        AlertDialog(
            onDismissRequest = { infoTitle = null },
            containerColor = spoke.surfaceOverlay,
            title = { Text(title, color = spoke.textPrimary, fontWeight = FontWeight.Medium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(infoBody, color = spoke.textSecondary, fontSize = 14.sp)
                    val reason = infoReason
                    if (reason != null) {
                        Text(reason, color = spoke.accentAmber, fontSize = 14.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { infoTitle = null }) {
                    Text("Close", color = spoke.accentBlue)
                }
            },
        )
    }
}

@Composable
private fun CatalogToolRow(
    tool: SpokeTool,
    mode: ApiScopeToggle,
    showThreeState: Boolean,
    enabled: Boolean,
    indent: Boolean,
    settings: SpokeToolSettings,
    toolsSupported: Boolean,
    modelLoaded: Boolean,
    contextTokens: Int,
    localModel: Boolean,
    factsInPrompt: Boolean,
    pictures: PictureAvailability,
    documentsInChat: Boolean,
    searchCaption: String? = null,
    effectiveActive: Boolean = false,
    effectiveGateActive: Boolean = true,
    overlapWarning: String? = null,
    onOverlapInfo: (() -> Unit)? = null,
    onModeChange: (ApiScopeToggle) -> Unit,
    onShowInfo: (String, String, String?) -> Unit,
    onEditFacts: (() -> Unit)? = null,
) {
    val delivery = contextDelivery(
        tool,
        settings,
        toolsSupported,
        modelLoaded,
        contextTokens,
        localModel,
        factsInPrompt,
        pictures,
        documentsInChat,
    )
    ToolRow(
        tool = tool,
        mode = mode,
        showThreeState = showThreeState,
        enabled = enabled,
        indent = indent,
        contextMark = contextMarkLabel(delivery),
        searchCaption = searchCaption,
        effectiveState = if (effectiveActive) {
            resolveEffectiveToolState(
                mode = mode,
                localModel = localModel,
                gateActive = effectiveGateActive,
                toolsSupported = toolsSupported,
            )
        } else {
            null
        },
        onModeChange = onModeChange,
        overlapWarning = overlapWarning,
        onOverlapInfo = onOverlapInfo,
        onInfo = {
            onShowInfo(
                tool.title,
                SpokeTools.infoWithContext(tool, delivery),
                omissionNote(tool, settings, delivery, factsInPrompt, contextTokens, localModel),
            )
        },
        onEditFacts = onEditFacts,
    )
}

@Composable
private fun DocumentsCatalogRow(
    settings: SpokeToolSettings,
    hasWebApiEndpoints: Boolean,
    toolsSupported: Boolean,
    modelLoaded: Boolean,
    contextTokens: Int,
    localModel: Boolean,
    factsInPrompt: Boolean,
    pictures: PictureAvailability,
    documentsInChat: Boolean,
    searchCaption: String? = null,
    effectiveActive: Boolean = false,
    effectiveGateActive: Boolean = true,
    onSettingsChange: (SpokeToolSettings) -> Unit,
    onShowInfo: (String, String, String?) -> Unit,
) {
    val documentTool = SpokeTools.READ_DOCUMENT
    val documentDelivery = contextDelivery(
        documentTool,
        settings,
        toolsSupported,
        modelLoaded,
        contextTokens,
        localModel,
        factsInPrompt,
        pictures,
        documentsInChat,
    )
    val documentsMode = SpokeTools.documentsMode(settings)
    DocumentsRow(
        mode = documentsMode,
        showThreeState = hasWebApiEndpoints,
        enabled = toolsSupported,
        contextMark = contextMarkLabel(documentDelivery),
        searchCaption = searchCaption,
        effectiveState = if (effectiveActive) {
            resolveEffectiveToolState(
                mode = documentsMode,
                localModel = localModel,
                gateActive = effectiveGateActive,
                toolsSupported = toolsSupported,
            )
        } else {
            null
        },
        onModeChange = { onSettingsChange(SpokeTools.withDocumentsMode(settings, it)) },
        onInfo = {
            val body = if (documentDelivery == null) {
                SpokeTools.DOCUMENTS_INFO
            } else {
                SpokeTools.DOCUMENTS_INFO + "\n\n" + SpokeTools.contextMark(documentDelivery)
            }
            onShowInfo("Documents", body, null)
        },
    )
}

@Composable
private fun RoundsRow(
    roundsText: String,
    unlimited: Boolean,
    enabled: Boolean,
    onInfo: () -> Unit,
    onToggleUnlimited: () -> Unit,
    onRoundsText: (String) -> Unit,
) {
    val spoke = LocalSpokeColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InfoLabel("Max tool rounds", "About max tool rounds", onInfo)
        Spacer(modifier = Modifier.weight(1f))
        Surface(
            color = if (unlimited) spoke.accentBlueContainer else spoke.surfaceChip,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(
                1.dp,
                if (unlimited) spoke.accentBlue else spoke.borderStrong,
            ),
            modifier = Modifier
                .padding(end = 8.dp)
                .clickable(enabled = enabled, onClick = onToggleUnlimited),
        ) {
            Text(
                text = "Unlimited",
                color = if (!enabled) spoke.textMuted else if (unlimited) spoke.accentBlue else spoke.textSecondary,
                fontSize = 12.sp,
                fontWeight = if (unlimited) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        OutlinedTextField(
            value = if (unlimited) "∞" else roundsText,
            onValueChange = { raw -> onRoundsText(raw.filter { it.isDigit() }.take(2)) },
            enabled = enabled && !unlimited,
            singleLine = true,
            textStyle = TextStyle(color = spoke.textPrimary, fontSize = 14.sp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(64.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = spoke.textPrimary,
                unfocusedTextColor = spoke.textPrimary,
                disabledTextColor = spoke.textMuted,
                focusedBorderColor = spoke.accentBlue,
                unfocusedBorderColor = spoke.borderStrong,
                disabledBorderColor = spoke.borderSubtle,
                cursorColor = spoke.textPrimary,
            ),
        )
    }
}

private fun workspaceFolderPath(settings: SpokeToolSettings): String {
    val decoded = SafWorkspace.folderPath(settings.workspaceUri)
    return decoded.ifBlank { settings.workspaceName }
}

@Composable
private fun WorkspaceRow(
    mode: ApiScopeToggle,
    showThreeState: Boolean,
    enabled: Boolean,
    effectiveState: EffectiveToolState? = null,
    path: String,
    chosen: Boolean,
    highlightChoose: Boolean = false,
    onModeChange: (ApiScopeToggle) -> Unit,
    onChoose: () -> Unit,
    onClear: (() -> Unit)?,
    onInfo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InfoLabel("Workspace", "About the workspace", onInfo)
            Spacer(modifier = Modifier.weight(1f))
            if (effectiveState != null) {
                EffectiveStateBadge(effectiveState)
            } else {
                ApiScopeSwitch(
                    value = mode,
                    onValueChange = onModeChange,
                    showThreeState = showThreeState,
                    enabled = enabled,
                )
            }
        }
        Text(
            text = path.ifBlank { "No folder" }.replace("/", "/\u200b"),
            color = if (mode.isEnabled() && !chosen) spoke.accentAmber else spoke.textSecondary,
            fontSize = 13.sp,
        )
        if (mode.isEnabled() && !chosen) {
            Text(
                text = "No folder selected — choose a folder to use workspace tools.",
                color = spoke.accentAmber,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 4.dp),
        ) {
            if (highlightChoose && !chosen) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = spoke.accentAmberContainer,
                    border = BorderStroke(1.5.dp, spoke.accentAmber),
                    modifier = Modifier.clickable(onClick = onChoose),
                ) {
                    Text(
                        text = "Choose folder",
                        color = spoke.accentAmber,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            } else {
                TextButton(
                    onClick = onChoose,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 8.dp),
                ) {
                    Text(if (chosen) "Change folder" else "Choose folder", color = spoke.accentBlue)
                }
            }
            if (onClear != null) {
                TextButton(onClick = onClear) {
                    Text("Clear", color = spoke.textMuted)
                }
            }
        }
    }
}

@Composable
private fun CodeAccessRow(
    mode: ApiScopeToggle,
    showThreeState: Boolean,
    enabled: Boolean,
    effectiveState: EffectiveToolState? = null,
    onModeChange: (ApiScopeToggle) -> Unit,
    onInfo: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InfoLabel("Code", "About code tools", onInfo)
        Spacer(modifier = Modifier.weight(1f))
        if (effectiveState != null) {
            EffectiveStateBadge(effectiveState)
        } else {
            ApiScopeSwitch(
                value = mode,
                onValueChange = onModeChange,
                showThreeState = showThreeState,
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun WebAccessRow(
    mode: ApiScopeToggle,
    showThreeState: Boolean,
    enabled: Boolean,
    effectiveState: EffectiveToolState? = null,
    onModeChange: (ApiScopeToggle) -> Unit,
    onInfo: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InfoLabel("Web access", "About web access", onInfo)
        Spacer(modifier = Modifier.weight(1f))
        if (effectiveState != null) {
            EffectiveStateBadge(effectiveState)
        } else {
            ApiScopeSwitch(
                value = mode,
                onValueChange = onModeChange,
                showThreeState = showThreeState,
                enabled = enabled,
            )
        }
    }
}

private fun contextDelivery(
    tool: SpokeTool,
    settings: SpokeToolSettings,
    toolsSupported: Boolean,
    modelLoaded: Boolean,
    contextTokens: Int,
    localModel: Boolean,
    factsInPrompt: Boolean,
    pictures: PictureAvailability,
    documentsInChat: Boolean = false,
): SchemaDelivery? {
    val compactNames = if (modelLoaded && toolsSupported && settings.deferredDiscovery.isActive(localModel)) {
        val enabledBuiltIns = SpokeTools.offered(
            settings = settings,
            templateSupportsTools = true,
            pictures = pictures,
            factsInPrompt = factsInPrompt,
            contextTokens = contextTokens,
            localModel = localModel,
            documentsInChat = documentsInChat,
        )
        ToolDiscovery.partition(enabledBuiltIns, discoveryEnabled = true)
            .deferredTools
            .mapTo(HashSet()) { it.functionName }
    } else {
        emptySet()
    }
    return SpokeTools.contextDelivery(
        tool,
        settings,
        toolsSupported,
        pictures,
        factsInPrompt,
        contextTokens,
        localModel,
        modelLoaded,
        compactNames = compactNames,
        documentsInChat = documentsInChat,
    )
}

@Composable
private fun DeferredDiscoveryRow(
    mode: LocalScopeToggle,
    showThreeState: Boolean,
    enabled: Boolean,
    onInfo: () -> Unit,
    onModeChange: (LocalScopeToggle) -> Unit,
) {
    val spoke = LocalSpokeColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Deferred tool discovery",
                color = if (enabled) spoke.textPrimary else spoke.textMuted,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            InfoIcon(
                contentDescription = "About deferred tool discovery",
                onClick = onInfo,
            )
        }
        LocalScopeSwitch(
            value = mode,
            onValueChange = onModeChange,
            showThreeState = showThreeState,
            enabled = enabled,
        )
    }
}

private fun omissionNote(
    tool: SpokeTool,
    settings: SpokeToolSettings,
    delivery: SchemaDelivery?,
    factsInPrompt: Boolean,
    contextTokens: Int,
    localModel: Boolean,
): String? {
    if (delivery != SchemaDelivery.OMITTED) return null
    return SpokeTools.omissionReason(tool, settings, factsInPrompt, contextTokens, localModel)
}

@Composable
private fun DocumentsRow(
    mode: ApiScopeToggle,
    showThreeState: Boolean,
    enabled: Boolean,
    onModeChange: (ApiScopeToggle) -> Unit,
    onInfo: () -> Unit,
    contextMark: String? = null,
    searchCaption: String? = null,
    effectiveState: EffectiveToolState? = null,
) {
    val costText = remember { ToolTokenEstimator.formatTokens(ToolTokenEstimator.documentsToolCost().tokens) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InfoLabel("Documents", "About documents", onInfo, modifier = Modifier.weight(1f, fill = false))
                if (contextMark != null) {
                    IconButton(onClick = onInfo, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = contextMark,
                            tint = Color(0xFFFFB74D),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            if (!searchCaption.isNullOrBlank()) {
                Text(
                    text = searchCaption,
                    color = Color(0xFF9E9E9E),
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }
        Text(
            text = costText,
            color = Color(0xFF9E9E9E),
            fontSize = 11.sp,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        if (effectiveState != null) {
            EffectiveStateBadge(effectiveState)
        } else {
            ApiScopeSwitch(
                value = mode,
                onValueChange = onModeChange,
                showThreeState = showThreeState,
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun CanvasRow(
    mode: ApiScopeToggle,
    showThreeState: Boolean,
    enabled: Boolean,
    onModeChange: (ApiScopeToggle) -> Unit,
    onInfo: () -> Unit,
    searchCaption: String? = null,
    effectiveState: EffectiveToolState? = null,
) {
    val costText = remember { ToolTokenEstimator.formatTokens(ToolTokenEstimator.canvasToolCost().tokens) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            InfoLabel("Interactive canvas", "About interactive canvas", onInfo)
            if (!searchCaption.isNullOrBlank()) {
                Text(
                    text = searchCaption,
                    color = Color(0xFF9E9E9E),
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }
        Text(
            text = costText,
            color = Color(0xFF9E9E9E),
            fontSize = 11.sp,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        if (effectiveState != null) {
            EffectiveStateBadge(effectiveState)
        } else {
            ApiScopeSwitch(
                value = mode,
                onValueChange = onModeChange,
                showThreeState = showThreeState,
                enabled = enabled,
            )
        }
    }
}

private fun contextMarkLabel(delivery: SchemaDelivery?): String? =
    delivery?.takeIf { SpokeTools.showsContextMark(it) }?.let { SpokeTools.contextMark(it) }

@Composable
private fun ToolRow(
    tool: SpokeTool,
    mode: ApiScopeToggle,
    showThreeState: Boolean,
    enabled: Boolean,
    onModeChange: (ApiScopeToggle) -> Unit,
    onInfo: () -> Unit,
    indent: Boolean = false,
    contextMark: String? = null,
    searchCaption: String? = null,
    effectiveState: EffectiveToolState? = null,
    overlapWarning: String? = null,
    onOverlapInfo: (() -> Unit)? = null,
    onEditFacts: (() -> Unit)? = null,
) {
    val costText = remember(tool.id) {
        ToolTokenEstimator.formatTokens(ToolTokenEstimator.settingsToolCost(tool.id).tokens)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (indent) 24.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InfoLabel(tool.title, "About ${tool.title}", onInfo, modifier = Modifier.weight(1f, fill = false))
                if (contextMark != null) {
                    IconButton(onClick = onInfo, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = contextMark,
                            tint = Color(0xFFFFB74D),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (overlapWarning != null && onOverlapInfo != null) {
                    IconButton(onClick = onOverlapInfo, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = overlapWarning,
                            tint = Color(0xFFFFB74D),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (onEditFacts != null) {
                    IconButton(onClick = onEditFacts, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Filled.Edit,
                            contentDescription = "Edit remembered facts",
                            tint = Color(0xFF64B5F6),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            if (!searchCaption.isNullOrBlank()) {
                Text(
                    text = searchCaption,
                    color = Color(0xFF9E9E9E),
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }
        Text(
            text = costText,
            color = Color(0xFF9E9E9E),
            fontSize = 11.sp,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        if (effectiveState != null) {
            EffectiveStateBadge(effectiveState)
        } else {
            ApiScopeSwitch(
                value = mode,
                onValueChange = onModeChange,
                showThreeState = showThreeState,
                enabled = enabled,
            )
        }
    }
}

private data class FactEditorRow(
    val id: Long,
    val name: String = "",
    val fact: String = "",
    val savedOn: String = "",
    val originalName: String = "",
    val originalFact: String = "",
)

@Composable
internal fun FactsEditorOverlay(
    onReadRememberedFacts: () -> List<RememberedFact>,
    onWriteRememberedFacts: (List<RememberedFactDraft>) -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    var nextFactId by remember { mutableStateOf(0L) }
    var rows by remember {
        mutableStateOf(
            onReadRememberedFacts().map { row ->
                FactEditorRow(
                    id = nextFactId++,
                    name = row.name,
                    fact = row.fact,
                    savedOn = row.savedOn,
                    originalName = row.name,
                    originalFact = row.fact,
                )
            },
        )
    }
    var error by remember { mutableStateOf<String?>(null) }

    val onName: (Int, String) -> Unit = { index, value ->
        error = null
        rows = rows.mapIndexed { i, row -> if (i == index) row.copy(name = value) else row }
    }
    val onFact: (Int, String) -> Unit = { index, value ->
        error = null
        rows = rows.mapIndexed { i, row -> if (i == index) row.copy(fact = value) else row }
    }
    val onDelete: (Int) -> Unit = { index ->
        error = null
        rows = rows.filterIndexed { i, _ -> i != index }
    }
    val onAdd: () -> Unit = {
        error = null
        rows = rows + FactEditorRow(id = nextFactId++)
    }
    val onSave: () -> Unit = {
        try {
            onWriteRememberedFacts(
                rows.map { row ->
                    RememberedFactDraft(
                        name = row.name,
                        fact = row.fact,
                        savedOn = row.savedOn,
                        originalName = row.originalName,
                        originalFact = row.originalFact,
                    )
                },
            )
            onDismiss()
        } catch (e: Exception) {
            error = e.message ?: "Could not update saved facts."
        }
    }

    val spoke = LocalSpokeColors.current
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = spoke.textPrimary,
        unfocusedTextColor = spoke.textPrimary,
        focusedBorderColor = spoke.accentBlue,
        unfocusedBorderColor = spoke.borderStrong,
        cursorColor = spoke.textPrimary,
    )
    val listState = rememberLazyListState()
    var previousCount by remember { mutableIntStateOf(rows.size) }
    LaunchedEffect(rows.size) {
        if (rows.size > previousCount && rows.isNotEmpty()) {
            listState.animateScrollToItem(rows.lastIndex)
        }
        previousCount = rows.size
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(spoke.surfaceSheet)
            .pointerInput(Unit) { detectTapGestures(onTap = {}) }
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Remembered facts",
                color = spoke.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onSave) {
                Text("Save", color = spoke.accentBlue, fontWeight = FontWeight.SemiBold)
            }
            TextButton(onClick = onDismiss) {
                Text("Back", color = spoke.textSecondary, fontWeight = FontWeight.SemiBold)
            }
        }
        Text(
            "Each row is a name and a fact. The saved day updates when a row changes. This table is shared by every chat.",
            color = spoke.textSecondary,
            fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.Start,
        ) {
            Surface(
                onClick = onAdd,
                color = spoke.accentBlueContainer,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, spoke.accentBlue.copy(alpha = 0.45f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = null,
                        tint = spoke.accentBlue,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        "Add fact",
                        color = spoke.accentBlue,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Name", color = spoke.textMuted, fontSize = 12.sp, modifier = Modifier.weight(0.4f))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Fact", color = spoke.textMuted, fontSize = 12.sp, modifier = Modifier.weight(0.6f))
            Spacer(modifier = Modifier.width(32.dp))
        }
        Spacer(modifier = Modifier.height(8.dp))
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .lazyScrollPositionIndicator(listState),
            contentPadding = PaddingValues(start = 20.dp, end = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (rows.isEmpty()) {
                item(key = "empty_facts") {
                    Surface(
                        color = spoke.surfaceCard,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, spoke.borderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "No saved facts yet. Tap Add fact to add one manually.",
                            color = spoke.textSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            } else {
                itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = row.name,
                            onValueChange = { onName(index, it) },
                            placeholder = { Text("Name", color = spoke.textMuted, fontSize = 13.sp) },
                            singleLine = true,
                            textStyle = TextStyle(color = spoke.textPrimary, fontSize = 14.sp),
                            modifier = Modifier.weight(0.4f),
                            colors = fieldColors,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedTextField(
                            value = row.fact,
                            onValueChange = { onFact(index, it) },
                            placeholder = { Text("Fact", color = spoke.textMuted, fontSize = 13.sp) },
                            singleLine = true,
                            textStyle = TextStyle(color = spoke.textPrimary, fontSize = 14.sp),
                            modifier = Modifier.weight(0.6f),
                            colors = fieldColors,
                        )
                        IconButton(onClick = { onDelete(index) }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "Delete row",
                                tint = spoke.iconMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
        val currentError = error
        if (currentError != null) {
            Text(
                currentError,
                color = spoke.accentAmber,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun InfoLabel(
    text: String,
    contentDescription: String,
    onInfo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            color = spoke.textPrimary,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f, fill = false)
                .clickable(onClick = onInfo)
                .padding(vertical = 8.dp),
        )
        InfoIcon(contentDescription = contentDescription, onClick = onInfo)
    }
}

@Composable
private fun InfoIcon(contentDescription: String, onClick: () -> Unit) {
    val spoke = LocalSpokeColors.current
    IconButton(onClick = onClick, modifier = Modifier.size(32.dp)) {
        Icon(
            Icons.Filled.Info,
            contentDescription = contentDescription,
            tint = spoke.accentBlue,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** Confirmation dialog explaining external network calls before enabling Web access. */
@Composable
internal fun WebAccessExplainerDialog(
    onEnable: () -> Unit,
    onDismiss: () -> Unit,
) {
    val spoke = LocalSpokeColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = spoke.surfaceOverlay,
        title = { Text("Web access", color = spoke.textPrimary, fontWeight = FontWeight.Medium) },
        text = { Text(SpokeTools.WEB_ACCESS_EXPLAINER, color = spoke.textSecondary, fontSize = 14.sp) },
        confirmButton = {
            TextButton(onClick = onEnable) {
                Text("Enable", color = spoke.accentBlue)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Not now", color = spoke.textMuted)
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WebSearchOptionsBlock(
    settings: SpokeToolSettings,
    indent: Boolean,
    enabled: Boolean,
    contextTokens: Int,
    onSelectEngine: (WebSearchEngine) -> Unit,
    onResultsChange: (Int) -> Unit,
    onConfigureCustom: () -> Unit,
) {
    val startPad = if (indent) 14.dp else 0.dp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = startPad, top = 4.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val spoke = LocalSpokeColors.current
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Search engine",
                color = if (enabled) spoke.textSecondary else spoke.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                WebSearchEngine.entries.forEach { engine ->
                    val selected = settings.webSearchEngine == engine
                    Surface(
                        onClick = { onSelectEngine(engine) },
                        enabled = enabled,
                        shape = RoundedCornerShape(14.dp),
                        color = when {
                            !enabled -> spoke.surfaceCard
                            selected -> spoke.accentBlueContainer
                            else -> spoke.surfaceChip
                        },
                        border = BorderStroke(
                            1.dp,
                            when {
                                !enabled -> spoke.borderSubtle
                                selected -> spoke.accentBlue
                                else -> spoke.borderStrong
                            },
                        ),
                    ) {
                        Text(
                            text = engine.label,
                            color = when {
                                !enabled -> spoke.textMuted
                                selected -> spoke.accentBlue
                                else -> spoke.textPrimary
                            },
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Results per search",
                color = if (enabled) spoke.textSecondary else spoke.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(modifier = Modifier.weight(1f))
            val count = WebTools.clampResults(settings.webSearchMaxResults)
            Surface(
                onClick = { onResultsChange(count - 1) },
                enabled = enabled && count > WebTools.MIN_RESULTS,
                shape = RoundedCornerShape(8.dp),
                color = spoke.surfaceChip,
                border = BorderStroke(1.dp, spoke.borderStrong),
            ) {
                Text(
                    text = "−",
                    color = if (enabled && count > WebTools.MIN_RESULTS) spoke.textPrimary else spoke.textMuted,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
            Text(
                text = count.toString(),
                color = if (enabled) spoke.textPrimary else spoke.textMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            Surface(
                onClick = { onResultsChange(count + 1) },
                enabled = enabled && count < WebTools.MAX_RESULTS_SETTING,
                shape = RoundedCornerShape(8.dp),
                color = spoke.surfaceChip,
                border = BorderStroke(1.dp, spoke.borderStrong),
            ) {
                Text(
                    text = "+",
                    color = if (enabled && count < WebTools.MAX_RESULTS_SETTING) spoke.textPrimary else spoke.textMuted,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
        }
        val configuredCount = WebTools.clampResults(settings.webSearchMaxResults)
        val effectiveCount = org.bindx.chat.tools.ResultCaps.effectiveWebSearchResults(configuredCount, contextTokens)
        if (contextTokens > 0 && effectiveCount < configuredCount) {
            val ctxLabel = if (contextTokens % 1024 == 0) "${contextTokens / 1024}K" else "$contextTokens"
            Text(
                text = "Capped to $effectiveCount ${if (effectiveCount == 1) "result" else "results"} for current model ($ctxLabel context)",
                color = spoke.accentAmber,
                fontSize = 11.sp,
            )
        }

        if (settings.webSearchEngine == WebSearchEngine.CUSTOM) {
            Surface(
                color = spoke.surfaceCard,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, spoke.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = settings.webSearchCustomUrl.ifBlank { "No custom search URL configured" },
                            color = if (settings.webSearchCustomUrl.isBlank()) spoke.accentAmber else spoke.textPrimary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val headerCount = settings.webSearchCustomHeaders.size
                        if (headerCount > 0) {
                            Text(
                                text = if (headerCount == 1) "1 custom header" else "$headerCount custom headers",
                                color = spoke.textMuted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                    TextButton(
                        onClick = onConfigureCustom,
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text(
                            text = "Configure",
                            color = if (enabled) spoke.accentBlue else spoke.textMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomSearchEngineDialog(
    initialUrl: String,
    initialHeaders: Map<String, String>,
    onDismiss: () -> Unit,
    onSave: (url: String, headers: Map<String, String>) -> Unit,
) {
    var url by remember { mutableStateOf(initialUrl) }
    val headerRows = remember {
        mutableStateListOf<Pair<String, String>>().apply {
            initialHeaders.forEach { (k, v) -> add(k to v) }
        }
    }
    var revealValues by remember { mutableStateOf(false) }
    var submitError by remember { mutableStateOf<String?>(null) }

    val spoke = LocalSpokeColors.current
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = spoke.textPrimary,
        unfocusedTextColor = spoke.textPrimary,
        focusedBorderColor = spoke.accentBlue,
        unfocusedBorderColor = spoke.borderStrong,
        cursorColor = spoke.accentBlue,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = spoke.surfaceOverlay,
        title = {
            Text("Custom search engine", color = spoke.textPrimary, fontWeight = FontWeight.Medium)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = {
                        url = it
                        submitError = null
                    },
                    label = { Text("Search URL template", color = spoke.textMuted) },
                    placeholder = { Text("https://searx.example/search?q={query}&format=json", color = spoke.textMuted) },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Supports {query}, {count}, {offset}, and {page} placeholders. If {query} is omitted, ?q=... is appended.",
                    color = spoke.textMuted,
                    fontSize = 11.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "HTTP headers",
                        color = spoke.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (headerRows.isNotEmpty()) {
                            TextButton(onClick = { revealValues = !revealValues }) {
                                Text(
                                    text = if (revealValues) "Hide" else "Show",
                                    color = spoke.textSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        TextButton(
                            onClick = {
                                headerRows.add("" to "")
                                submitError = null
                            },
                        ) {
                            Text("+ Add header", color = spoke.accentBlue, fontSize = 12.sp)
                        }
                    }
                }
                if (headerRows.isEmpty()) {
                    Text(
                        text = "Add custom HTTP headers for auth (e.g. Authorization, X-API-Key).",
                        color = spoke.textMuted,
                        fontSize = 12.sp,
                    )
                } else {
                    headerRows.forEachIndexed { index, (headerKey, headerValue) ->
                        Surface(
                            color = spoke.surfaceCard,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, spoke.borderSubtle),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OutlinedTextField(
                                        value = headerKey,
                                        onValueChange = { nextKey ->
                                            headerRows[index] = nextKey to headerRows[index].second
                                            submitError = null
                                        },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true,
                                        placeholder = { Text("Header name", color = spoke.textMuted) },
                                        colors = fieldColors,
                                    )
                                    IconButton(
                                        onClick = {
                                            headerRows.removeAt(index)
                                            submitError = null
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Remove header",
                                            tint = spoke.accentRed,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = headerValue,
                                    onValueChange = { nextVal ->
                                        headerRows[index] = headerRows[index].first to nextVal
                                        submitError = null
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    placeholder = { Text("Value", color = spoke.textMuted) },
                                    visualTransformation = if (revealValues) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                    colors = fieldColors,
                                )
                            }
                        }
                    }
                }
                if (submitError != null) {
                    Text(
                        text = submitError.orEmpty(),
                        color = Color(0xFFFFB74D),
                        fontSize = 12.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmedUrl = url.trim()
                    val testUrl = trimmedUrl
                        .replace("{query}", "test")
                        .replace("{count}", "5")
                        .replace("{offset}", "0")
                        .replace("{page}", "1")
                    val refusal = WebAddress.refusal(testUrl)
                    if (refusal != null) {
                        submitError = refusal
                        return@TextButton
                    }
                    val headersMap = LinkedHashMap<String, String>(headerRows.size)
                    val seenLower = HashSet<String>(headerRows.size)
                    for ((rawKey, rawVal) in headerRows) {
                        val key = rawKey.trim()
                        val value = rawVal.trim()
                        if (key.isEmpty() && value.isEmpty()) continue
                        if (key.isEmpty()) {
                            submitError = "Header name is required."
                            return@TextButton
                        }
                        if (!seenLower.add(key.lowercase())) {
                            submitError = "Duplicate header name '$key'."
                            return@TextButton
                        }
                        headersMap[key] = value
                    }
                    onSave(trimmedUrl, headersMap)
                },
            ) {
                Text("Save", color = Color(0xFF64B5F6), fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color(0xFF9E9E9E))
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlatformToolsSettingsSection(
    tools: List<PlatformToolDescriptor>,
    modes: Map<String, ApiScopeToggle>,
    options: Map<String, Map<String, String>>,
    overlaps: Map<String, List<String>>,
    webAccess: Boolean,
    toolsSupported: Boolean,
    hasWebApiEndpoints: Boolean,
    effectiveActive: Boolean,
    localModel: Boolean,
    masterEffective: Boolean = true,
    expanded: Boolean,
    onToggle: () -> Unit,
    searchQuery: String,
    onToggleMode: (String, ApiScopeToggle) -> Unit,
    onSetOption: (String, String, String) -> Unit,
    onRefresh: () -> Unit,
    onShowInfo: (String, String, String?) -> Unit,
) {
    val shown = remember(tools, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            tools
        } else {
            tools.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.providerLabel.contains(q, ignoreCase = true) ||
                    it.description.contains(q, ignoreCase = true)
            }
        }
    }
    if (searchQuery.isNotBlank() && shown.isEmpty()) return

    val platformOnCount = remember(tools, modes, effectiveActive, masterEffective, webAccess, localModel) {
        tools.count { tool ->
            val mode = modes[tool.toolName] ?: ApiScopeToggle.OFF
            if (effectiveActive) {
                masterEffective && (!tool.leavesPhone || webAccess) && mode.isActive(localModel)
            } else {
                mode.isEnabled()
            }
        }
    }
    val platformCost = remember(
        tools,
        modes,
        effectiveActive,
        toolsSupported,
        masterEffective,
        webAccess,
        localModel,
    ) {
        if (effectiveActive && (!toolsSupported || !masterEffective)) {
            CostEstimate.ZERO
        } else {
            var totalChars = 0
            for (tool in tools) {
                val mode = modes[tool.toolName] ?: ApiScopeToggle.OFF
                val active = if (effectiveActive) {
                    (!tool.leavesPhone || webAccess) && mode.isActive(localModel)
                } else {
                    (!tool.leavesPhone || webAccess) && mode.isEnabled()
                }
                if (active) {
                    val dyn = DynamicTool(
                        functionName = tool.toolName,
                        title = tool.title,
                        modelDescription = tool.description,
                        parametersJson = tool.parametersSchemaJson,
                        leavesPhone = tool.leavesPhone,
                    )
                    totalChars += ToolTokenEstimator.offeredToolCost(dyn).chars
                }
            }
            CostEstimate.fromChars(totalChars)
        }
    }

    CollapsibleSettingsSection(
        title = "BindX Manager Tools",
        expanded = expanded,
        onToggle = onToggle,
        summary = "$platformOnCount/${tools.size} on",
        costSummary = ToolTokenEstimator.formatSectionCost(platformCost),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = onRefresh,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Refresh BindX Manager Tools",
                    tint = Color(0xFF64B5F6),
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Refresh",
                    color = Color(0xFF64B5F6),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (shown.isEmpty()) {
            Text(
                text = "No platform tools exposed. Configure search engine BYO keys in BindX Manager Settings and ensure Web API access is allowed for Spoke Chat in BindX Hub.",
                color = Color(0xFF9E9E9E),
                fontSize = 12.sp,
            )
        } else {
            shown.forEach { tool ->
                val mode = modes[tool.toolName] ?: ApiScopeToggle.OFF
                val overlapNames = overlaps[PlatformToolManager.platformKey(tool.toolName)].orEmpty()
                val overlapText = if (overlapNames.isNotEmpty()) {
                    "Duplicates functionality with ${overlapNames.joinToString(", ")}. Enabling multiple similar tools can confuse the model and adds extra prompt tokens."
                } else {
                    null
                }
                val costTokens = remember(tool.toolName, tool.parametersSchemaJson, tool.description) {
                    val dyn = DynamicTool(
                        functionName = tool.toolName,
                        title = tool.title,
                        modelDescription = tool.description,
                        parametersJson = tool.parametersSchemaJson,
                        leavesPhone = tool.leavesPhone,
                    )
                    ToolTokenEstimator.formatTokens(ToolTokenEstimator.offeredToolCost(dyn).tokens)
                }
                val gateAllowed = !tool.leavesPhone || webAccess

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                InfoLabel(
                                    text = tool.title,
                                    contentDescription = "About ${tool.title}",
                                    onInfo = {
                                        onShowInfo(
                                            tool.title,
                                            buildString {
                                                append(tool.description)
                                                if (tool.providerLabel.isNotBlank()) {
                                                    append("\n\nProvider: ${tool.providerLabel}")
                                                }
                                                if (tool.capability.isNotBlank()) {
                                                    append("\nCapability: ${tool.capability}")
                                                }
                                            },
                                            null,
                                        )
                                    },
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (overlapText != null) {
                                    IconButton(
                                        onClick = { onShowInfo("${tool.title} overlap", overlapText, null) },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.Warning,
                                            contentDescription = overlapText,
                                            tint = Color(0xFFFFB74D),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            text = costTokens,
                            color = Color(0xFF9E9E9E),
                            fontSize = 11.sp,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                        if (effectiveActive) {
                            EffectiveStateBadge(
                                resolveEffectiveToolState(
                                    mode = mode,
                                    localModel = localModel,
                                    gateActive = gateAllowed,
                                    toolsSupported = toolsSupported,
                                ),
                            )
                        } else {
                            ApiScopeSwitch(
                                value = mode,
                                onValueChange = { onToggleMode(tool.toolName, it) },
                                showThreeState = hasWebApiEndpoints,
                                enabled = toolsSupported && gateAllowed,
                            )
                        }
                    }

                    if (tool.options.isNotEmpty() && mode != ApiScopeToggle.OFF) {
                        val savedOpts = options[tool.toolName].orEmpty()
                        tool.options.forEach { opt ->
                            val currentVal = savedOpts[opt.key]?.ifBlank { opt.defaultValue } ?: opt.defaultValue
                            if (opt.type.equals("int", ignoreCase = true)) {
                                val minVal = opt.min ?: 1
                                val maxVal = (opt.max ?: 20).coerceAtLeast(minVal)
                                val defaultInt = opt.defaultValue.toIntOrNull() ?: minVal
                                val count = (currentVal.toIntOrNull() ?: defaultInt).coerceIn(minVal, maxVal)
                                val spoke = LocalSpokeColors.current
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = opt.label,
                                        color = spoke.textSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    Surface(
                                        onClick = { onSetOption(tool.toolName, opt.key, (count - 1).toString()) },
                                        enabled = count > minVal,
                                        shape = RoundedCornerShape(8.dp),
                                        color = spoke.surfaceChip,
                                        border = BorderStroke(1.dp, spoke.borderStrong),
                                    ) {
                                        Text(
                                            text = "−",
                                            color = if (count > minVal) spoke.textPrimary else spoke.textMuted,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                        )
                                    }
                                    Text(
                                        text = count.toString(),
                                        color = spoke.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                    )
                                    Surface(
                                        onClick = { onSetOption(tool.toolName, opt.key, (count + 1).toString()) },
                                        enabled = count < maxVal,
                                        shape = RoundedCornerShape(8.dp),
                                        color = spoke.surfaceChip,
                                        border = BorderStroke(1.dp, spoke.borderStrong),
                                    ) {
                                        Text(
                                            text = "+",
                                            color = if (count < maxVal) spoke.textPrimary else spoke.textMuted,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            } else {
                                val spoke = LocalSpokeColors.current
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "${opt.label}:",
                                        color = spoke.textMuted,
                                        fontSize = 11.sp,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        opt.choices.forEach { choice ->
                                            val selected = choice == currentVal
                                            Surface(
                                                color = if (selected) spoke.accentBlueContainer else spoke.surfaceChip,
                                                shape = RoundedCornerShape(12.dp),
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (selected) spoke.accentBlue else spoke.borderStrong,
                                                ),
                                                modifier = Modifier.clickable {
                                                    onSetOption(tool.toolName, opt.key, choice)
                                                },
                                            ) {
                                                Text(
                                                    text = choice,
                                                    color = if (selected) spoke.accentBlue else spoke.textSecondary,
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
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
        }
    }
}

@Composable
private fun SavedToolApprovalsCard(
    approvedTools: Set<String>,
    onResetTool: (String) -> Unit,
    onResetAll: () -> Unit,
) {
    val spoke = LocalSpokeColors.current
    Surface(
        color = spoke.surfaceCard,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, spoke.borderSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Saved tool approvals (Always)",
                    color = spoke.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (approvedTools.size > 1) {
                    TextButton(
                        onClick = onResetAll,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text("Reset all", color = spoke.accentBlue, fontSize = 12.sp)
                    }
                }
            }
            approvedTools.sorted().forEach { fn ->
                val label = SpokeTools.byFunction(fn)?.title ?: fn
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = label,
                        color = spoke.textSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(
                        onClick = { onResetTool(fn) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("Reset to Ask", color = spoke.accentBlue, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneDataApprovalRow(
    alwaysApproved: Boolean,
    onAlwaysChange: (Boolean) -> Unit,
) {
    val spoke = LocalSpokeColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Approval:",
            color = spoke.textMuted,
            fontSize = 11.sp,
        )
        ApprovalChoiceChip(
            label = "Ask",
            selected = !alwaysApproved,
            onClick = { onAlwaysChange(false) },
        )
        ApprovalChoiceChip(
            label = "Always",
            selected = alwaysApproved,
            onClick = { onAlwaysChange(true) },
        )
    }
}

@Composable
private fun ApprovalChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val spoke = LocalSpokeColors.current
    Surface(
        color = if (selected) spoke.accentBlueContainer else spoke.surfaceChip,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (selected) spoke.accentBlue else spoke.borderStrong),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (selected) spoke.accentBlue else spoke.textSecondary,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}
