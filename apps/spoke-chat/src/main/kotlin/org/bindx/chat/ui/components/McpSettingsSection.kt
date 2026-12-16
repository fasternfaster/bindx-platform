package org.bindx.chat.ui.components

import org.bindx.chat.ui.theme.LocalSpokeColors

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.ApiScopeToggle
import org.bindx.chat.tools.CostEstimate
import org.bindx.chat.tools.ToolTokenEstimator
import org.bindx.chat.tools.mcp.McpAddressPolicy
import org.bindx.chat.tools.mcp.McpBoundTool
import org.bindx.chat.tools.mcp.McpConnectionStatus
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.bindx.runtime.common.ui.CompactSwitch

private sealed interface McpEditorState {
    data object Add : McpEditorState
    data class Edit(val server: McpServerConfig) : McpEditorState
}

/**
 * MCP Servers section rendered inside the Tools settings tab (`SPOKE-17`).
 * Stores named MCP HTTP endpoints, enforces loopback vs Web-access gating, and lists
 * discovered tools labeled with the server name (default OFF) while connected.
 */
@Composable
internal fun McpSettingsSection(
    servers: List<McpServerConfig>,
    states: Map<String, McpServerState>,
    webAccess: Boolean,
    toolsSupported: Boolean,
    onAddServer: (String, String, Map<String, String>, Boolean) -> Result<Unit>,
    onUpdateServer: (String, String, String, Map<String, String>, Boolean) -> Result<Unit>,
    onRemoveServer: (String) -> Unit,
    onConnectServer: (String) -> Unit,
    onDisconnectServer: (String) -> Unit,
    onToggleTool: (String, String, Boolean) -> Unit,
    onToggleAllTools: (String, Boolean) -> Unit = { _, _ -> },
    hasWebApiEndpoints: Boolean = false,
    onToggleToolMode: (String, String, ApiScopeToggle) -> Unit = { s, t, m -> onToggleTool(s, t, m.isEnabled()) },
    onToggleAllToolsMode: (String, ApiScopeToggle) -> Unit = { s, m -> onToggleAllTools(s, m.isEnabled()) },
    searchQuery: String = "",
    showTopDivider: Boolean = true,
    showSectionHeader: Boolean = true,
    effectiveLocalModel: Boolean? = null,
    masterEffective: Boolean = true,
) {
    var editorState by remember { mutableStateOf<McpEditorState?>(null) }
    var pendingDelete by remember { mutableStateOf<McpServerConfig?>(null) }
    var infoTool by remember { mutableStateOf<McpBoundTool?>(null) }
    val trimmedQuery = searchQuery.trim()
    val isSearching = trimmedQuery.isNotEmpty()
    val serverMatches = remember(trimmedQuery, servers, states) {
        SettingsSearch.filterMcpServers(trimmedQuery, servers, states)
    }
    val showAddButton = !isSearching || SettingsSearch.matchesMcpSectionHeader(trimmedQuery)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showSectionHeader) {
            val spoke = LocalSpokeColors.current
            if (showTopDivider) {
                HorizontalDivider(color = spoke.borderSubtle)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "MCP Servers",
                    color = spoke.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.weight(1f),
                )
                if (showAddButton) {
                    TextButton(onClick = { editorState = McpEditorState.Add }) {
                        Text(
                            text = "Add server",
                            color = spoke.accentBlue,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            if (!isSearching) {
                Text(
                    text = "Loopback servers connect locally without Web access. LAN and remote servers require Web access.",
                    color = spoke.textMuted,
                    fontSize = 12.sp,
                )
            }
        } else if (!isSearching || showAddButton) {
            val spoke = LocalSpokeColors.current
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isSearching) {
                    Text(
                        text = "Loopback servers connect locally without Web access. LAN and remote servers require Web access.",
                        color = spoke.textMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                if (showAddButton) {
                    TextButton(
                        onClick = { editorState = McpEditorState.Add },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "Add server",
                            color = spoke.accentBlue,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
        if (servers.isEmpty()) {
            val spoke = LocalSpokeColors.current
            Surface(
                color = spoke.surfaceCard,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, spoke.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "No MCP servers configured. Tap Add server to connect one.",
                    color = spoke.textSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            serverMatches.forEach { match ->
                val server = match.server
                McpServerCard(
                    server = server,
                    state = states[server.id] ?: McpServerState(),
                    toolsToShow = match.tools,
                    totalToolsCount = match.totalTools,
                    isSearching = isSearching,
                    isFilteredSubset = isSearching && !match.serverMatched,
                    searchKey = trimmedQuery,
                    webAccess = webAccess,
                    toolsSupported = toolsSupported,
                    hasWebApiEndpoints = hasWebApiEndpoints,
                    onConnect = { onConnectServer(server.id) },
                    onDisconnect = { onDisconnectServer(server.id) },
                    onEdit = { editorState = McpEditorState.Edit(server) },
                    onRemove = { pendingDelete = server },
                    onToggleToolMode = { remoteName, mode ->
                        onToggleToolMode(server.id, remoteName, mode)
                    },
                    onToggleAllToolsMode = { mode ->
                        onToggleAllToolsMode(server.id, mode)
                    },
                    onShowToolInfo = { tool -> infoTool = tool },
                    effectiveLocalModel = effectiveLocalModel,
                    masterEffective = masterEffective,
                )
            }
        }
    }

    val currentEditor = editorState
    if (currentEditor != null) {
        val editing = (currentEditor as? McpEditorState.Edit)?.server
        McpServerEditorDialog(
            editorKey = currentEditor,
            initialServer = editing,
            onDismiss = { editorState = null },
            onSave = { name, url, headers, allowSelfSigned ->
                if (editing == null) {
                    onAddServer(name, url, headers, allowSelfSigned)
                } else {
                    onUpdateServer(editing.id, name, url, headers, allowSelfSigned)
                }
            },
        )
    }

    val deleteTarget = pendingDelete
    if (deleteTarget != null) {
        val spoke = LocalSpokeColors.current
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = spoke.surfaceOverlay,
            title = {
                Text(
                    text = "Remove ${deleteTarget.name}?",
                    color = spoke.textPrimary,
                    fontWeight = FontWeight.Medium,
                )
            },
            text = {
                Text(
                    text = "This removes the MCP server and its saved tool switches.",
                    color = spoke.textSecondary,
                    fontSize = 14.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRemoveServer(deleteTarget.id)
                        pendingDelete = null
                    },
                ) {
                    Text("Remove", color = spoke.accentBlue, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = spoke.textMuted)
                }
            },
        )
    }

    val selectedTool = infoTool
    if (selectedTool != null) {
        val spoke = LocalSpokeColors.current
        val localityNote = if (selectedTool.leavesPhone) {
            "Sends tool call over the network to ${selectedTool.serverName}"
        } else {
            "Stays on this phone (loopback)"
        }
        val desc = selectedTool.description.ifBlank { "MCP tool exposed by ${selectedTool.serverName}." }
        AlertDialog(
            onDismissRequest = { infoTool = null },
            containerColor = spoke.surfaceOverlay,
            title = {
                Text(
                    text = "${selectedTool.remoteName} · ${selectedTool.serverName}",
                    color = spoke.textPrimary,
                    fontWeight = FontWeight.Medium,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(desc, color = spoke.textSecondary, fontSize = 14.sp)
                    Text("Server: ${selectedTool.serverName}", color = spoke.textMuted, fontSize = 13.sp)
                    Text(localityNote, color = spoke.accentBlue, fontSize = 13.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = { infoTool = null }) {
                    Text("Close", color = spoke.accentBlue)
                }
            },
        )
    }
}

@Composable
private fun McpServerCard(
    server: McpServerConfig,
    state: McpServerState,
    toolsToShow: List<McpBoundTool>,
    totalToolsCount: Int,
    isSearching: Boolean,
    isFilteredSubset: Boolean,
    searchKey: String,
    webAccess: Boolean,
    toolsSupported: Boolean,
    hasWebApiEndpoints: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    onToggleToolMode: (String, ApiScopeToggle) -> Unit,
    onToggleAllToolsMode: (ApiScopeToggle) -> Unit,
    onShowToolInfo: (McpBoundTool) -> Unit,
    effectiveLocalModel: Boolean? = null,
    masterEffective: Boolean = true,
) {
    val requiresWebAccess = McpAddressPolicy.validate(server.url).getOrNull()?.requiresWebAccess == true
    val blockedByWebAccess = requiresWebAccess && !webAccess
    val isConnected = state.status == McpConnectionStatus.CONNECTED
    var savedExpanded by rememberSaveable(server.id) { mutableStateOf(true) }
    var searchExpanded by remember(searchKey, server.id) { mutableStateOf(true) }
    val expanded = if (isSearching) searchExpanded else savedExpanded
    val toggleExpanded = {
        if (isSearching) {
            searchExpanded = !searchExpanded
        } else {
            savedExpanded = !savedExpanded
        }
    }

    val spoke = LocalSpokeColors.current
    Surface(
        color = spoke.surfaceCard,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, spoke.borderSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = toggleExpanded),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = server.name,
                        color = spoke.textPrimary,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    McpStatusPill(state.status)
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = "Edit ${server.name}",
                        tint = spoke.accentBlue,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onRemove, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Remove ${server.name}",
                        tint = spoke.iconMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = toggleExpanded, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expanded) "Collapse ${server.name}" else "Expand ${server.name}",
                        tint = Color(0xFFB0BEC5),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            if (isConnected && totalToolsCount > 0) {
                val serverGateActive = if (effectiveLocalModel != null) {
                    masterEffective && !blockedByWebAccess
                } else {
                    true
                }
                if (!isFilteredSubset) {
                    val enabledCount = if (effectiveLocalModel != null) {
                        if (serverGateActive) {
                            state.tools.count { server.toolMode(it.remoteName).isActive(effectiveLocalModel) }
                        } else {
                            0
                        }
                    } else {
                        state.tools.count { it.remoteName in server.enabledTools }
                    }
                    val serverCost = remember(server, state, effectiveLocalModel, serverGateActive) {
                        if (effectiveLocalModel != null && !serverGateActive) {
                            CostEstimate.ZERO
                        } else {
                            ToolTokenEstimator.mcpServerEnabledCost(server, state, effectiveLocalModel)
                        }
                    }
                    val allMode = when {
                        state.tools.all { server.toolMode(it.remoteName) == ApiScopeToggle.API } -> ApiScopeToggle.API
                        state.tools.all { it.remoteName in server.enabledTools } -> ApiScopeToggle.ON
                        else -> ApiScopeToggle.OFF
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "All tools ($enabledCount/$totalToolsCount)",
                                color = Color(0xFFB0BEC5),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = ToolTokenEstimator.formatSectionCost(serverCost),
                                color = if (serverCost.tokens > 0) Color(0xFF90CAF9) else Color(0xFF9E9E9E),
                                fontSize = 11.sp,
                            )
                        }
                        if (effectiveLocalModel != null) {
                            EffectiveStateBadge(
                                when {
                                    enabledCount > 0 -> EffectiveToolState.ACTIVE
                                    !serverGateActive -> EffectiveToolState.INACTIVE_GATED
                                    else -> EffectiveToolState.INACTIVE_OFF
                                },
                            )
                        } else {
                            ApiScopeSwitch(
                                value = allMode,
                                onValueChange = onToggleAllToolsMode,
                                showThreeState = hasWebApiEndpoints,
                                enabled = toolsSupported,
                            )
                        }
                    }
                } else {
                    Text(
                        text = "Showing ${toolsToShow.size} of $totalToolsCount matching tools",
                        color = Color(0xFF90CAF9),
                        fontSize = 11.sp,
                    )
                }
            }
            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!isFilteredSubset) {
                        Text(
                            text = server.url,
                            color = Color(0xFFB0BEC5),
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val statusNote = buildStatusNote(state, blockedByWebAccess)
                        if (statusNote != null) {
                            Text(
                                text = statusNote,
                                color = Color(0xFFFFB74D),
                                fontSize = 12.sp,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val actionLabel = when (state.status) {
                                McpConnectionStatus.CONNECTED -> "Disconnect"
                                McpConnectionStatus.CONNECTING -> "Connecting…"
                                McpConnectionStatus.ERROR -> "Retry"
                                McpConnectionStatus.DISCONNECTED -> "Connect"
                            }
                            TextButton(
                                onClick = if (isConnected) onDisconnect else onConnect,
                                enabled = state.status != McpConnectionStatus.CONNECTING,
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = actionLabel,
                                    color = if (state.status == McpConnectionStatus.CONNECTING) {
                                        LocalSpokeColors.current.textMuted
                                    } else {
                                        LocalSpokeColors.current.accentBlue
                                    },
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                    if (isConnected) {
                        HorizontalDivider(color = LocalSpokeColors.current.borderSubtle)
                        if (totalToolsCount == 0) {
                            Text(
                                text = "Connected. No tools exposed by this server.",
                                color = LocalSpokeColors.current.textMuted,
                                fontSize = 12.sp,
                            )
                        } else {
                            val serverGateActive = masterEffective && !blockedByWebAccess
                            toolsToShow.forEach { tool ->
                                McpToolRow(
                                    tool = tool,
                                    mode = server.toolMode(tool.remoteName),
                                    showThreeState = hasWebApiEndpoints,
                                    enabled = toolsSupported,
                                    showDescription = isSearching,
                                    effectiveState = if (effectiveLocalModel != null) {
                                        resolveEffectiveToolState(
                                            mode = server.toolMode(tool.remoteName),
                                            localModel = effectiveLocalModel,
                                            gateActive = serverGateActive,
                                            toolsSupported = toolsSupported,
                                        )
                                    } else {
                                        null
                                    },
                                    onModeChange = { mode -> onToggleToolMode(tool.remoteName, mode) },
                                    onInfo = { onShowToolInfo(tool) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildStatusNote(state: McpServerState, blockedByWebAccess: Boolean): String? {
    if (state.status == McpConnectionStatus.CONNECTED || state.status == McpConnectionStatus.CONNECTING) {
        return null
    }
    val detail = state.errorMessage?.trim().orEmpty()
    if (state.status == McpConnectionStatus.ERROR && detail.isNotEmpty()) {
        return "Disconnected — $detail"
    }
    if (blockedByWebAccess) {
        return "Requires Web access"
    }
    if (detail.isNotEmpty()) {
        return "Disconnected — $detail"
    }
    return null
}

@Composable
private fun McpStatusPill(status: McpConnectionStatus) {
    val spoke = LocalSpokeColors.current
    val (label, tint) = when (status) {
        McpConnectionStatus.CONNECTED -> "Connected" to spoke.accentGreen
        McpConnectionStatus.CONNECTING -> "Connecting…" to spoke.accentBlue
        McpConnectionStatus.DISCONNECTED,
        McpConnectionStatus.ERROR,
        -> "Disconnected" to spoke.textMuted
    }
    Surface(
        color = spoke.surfaceChip,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, spoke.borderSubtle),
    ) {
        Text(
            text = label,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun McpToolRow(
    tool: McpBoundTool,
    mode: ApiScopeToggle,
    showThreeState: Boolean,
    enabled: Boolean,
    showDescription: Boolean = false,
    effectiveState: EffectiveToolState? = null,
    onModeChange: (ApiScopeToggle) -> Unit,
    onInfo: () -> Unit,
) {
    val label = "${tool.remoteName} · ${tool.serverName}"
    val costText = remember(tool.serverName, tool.remoteName, tool.functionName, tool.description, tool.inputSchemaJson) {
        ToolTokenEstimator.formatTokens(ToolTokenEstimator.mcpToolCost(tool.serverName, tool).tokens)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val spoke = LocalSpokeColors.current
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    color = spoke.textPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                IconButton(onClick = onInfo, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = "About $label",
                        tint = spoke.accentBlue,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (showDescription && tool.description.isNotBlank()) {
                Text(
                    text = tool.description,
                    color = spoke.textMuted,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }
        Text(
            text = costText,
            color = spoke.textMuted,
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

/** Modal dialog for adding or editing a named MCP HTTP server endpoint. */
@Composable
private fun McpServerEditorDialog(
    editorKey: McpEditorState,
    initialServer: McpServerConfig?,
    onDismiss: () -> Unit,
    onSave: (String, String, Map<String, String>, Boolean) -> Result<Unit>,
) {
    var name by remember(editorKey) { mutableStateOf(initialServer?.name.orEmpty()) }
    var url by remember(editorKey) { mutableStateOf(initialServer?.url.orEmpty()) }
    var allowSelfSignedTls by remember(editorKey) { mutableStateOf(initialServer?.allowSelfSignedTls ?: false) }
    val headerRows = remember(editorKey) {
        mutableStateListOf<Pair<String, String>>().apply {
            initialServer?.headers?.forEach { (k, v) -> add(k to v) }
        }
    }
    var revealValues by remember(editorKey) { mutableStateOf(false) }
    var submitError by remember(editorKey) { mutableStateOf<String?>(null) }

    val urlValidation = remember(url) {
        if (url.isBlank()) null else McpAddressPolicy.validate(url)
    }
    val liveUrlError = urlValidation?.exceptionOrNull()?.message
    val urlCheck = urlValidation?.getOrNull()
    val canAllowSelfSigned = urlCheck != null &&
        urlCheck.isLocalOrLan &&
        urlCheck.normalizedUrl.startsWith("https://", ignoreCase = true)
    val displayedError = submitError ?: liveUrlError

    val spoke = LocalSpokeColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = spoke.surfaceOverlay,
        title = {
            Text(
                text = if (initialServer == null) "Add MCP server" else "Edit MCP server",
                color = spoke.textPrimary,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Name", color = spoke.textPrimary, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            name = it
                            submitError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("E.g. Termux Tools", color = spoke.textMuted) },
                        colors = mcpFieldColors(),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Base URL", color = spoke.textPrimary, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    OutlinedTextField(
                        value = url,
                        onValueChange = {
                            url = it
                            submitError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("E.g. http://127.0.0.1:8080/mcp", color = spoke.textMuted) },
                        colors = mcpFieldColors(),
                    )
                }
                if (canAllowSelfSigned) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Allow self-signed HTTPS",
                                color = spoke.textPrimary,
                                fontWeight = FontWeight.Medium,
                                fontSize = 13.sp,
                            )
                            Text(
                                text = "For local or LAN servers without a trusted CA cert.",
                                color = spoke.textMuted,
                                fontSize = 11.sp,
                            )
                        }
                        CompactSwitch(
                            checked = allowSelfSignedTls,
                            onCheckedChange = {
                                allowSelfSignedTls = it
                                submitError = null
                            },
                        )
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Headers (optional)",
                            color = spoke.textPrimary,
                            fontWeight = FontWeight.Medium,
                            fontSize = 13.sp,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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
                                            colors = mcpFieldColors(),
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
                                        colors = mcpFieldColors(),
                                    )
                                }
                            }
                        }
                    }
                }
                if (displayedError != null) {
                    Text(
                        text = displayedError,
                        color = spoke.accentAmber,
                        fontSize = 12.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmedName = name.trim()
                    if (trimmedName.isEmpty()) {
                        submitError = "Server name is required."
                        return@TextButton
                    }
                    val urlCheck = McpAddressPolicy.validate(url)
                    if (urlCheck.isFailure) {
                        submitError = urlCheck.exceptionOrNull()?.message
                            ?: McpAddressPolicy.PUBLIC_HTTPS_REQUIRED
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
                    onSave(trimmedName, url, headersMap, allowSelfSignedTls && canAllowSelfSigned)
                        .onSuccess { onDismiss() }
                        .onFailure { err -> submitError = err.message ?: "Could not save MCP server." }
                },
            ) {
                Text("Save", color = spoke.accentBlue, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = spoke.textMuted)
            }
        },
    )
}

@Composable
private fun mcpFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = LocalSpokeColors.current.textPrimary,
    unfocusedTextColor = LocalSpokeColors.current.textPrimary,
    focusedBorderColor = LocalSpokeColors.current.accentBlue,
    unfocusedBorderColor = LocalSpokeColors.current.borderStrong,
    cursorColor = LocalSpokeColors.current.textPrimary,
)
