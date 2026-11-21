package org.bindx.chat.ui.components

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.bindx.chat.tools.PictureAvailability
import org.bindx.chat.tools.RememberedFact
import org.bindx.chat.tools.RememberedFactDraft
import org.bindx.chat.tools.SafWorkspace
import org.bindx.chat.tools.SchemaDelivery
import org.bindx.chat.tools.SpokeTool
import org.bindx.chat.tools.SpokeToolId
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.mcp.McpServerConfig
import org.bindx.chat.tools.mcp.McpServerState
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator

private val MEMORY_TOOL_IDS = setOf(
    SpokeToolId.SEARCH_CHAT,
    SpokeToolId.REMEMBER,
    SpokeToolId.RECALL_ALL,
    SpokeToolId.RECALL_ITEM,
    SpokeToolId.FORGET,
)

/**
 * Tools block in Chat & Model Settings. Each tool is a name, an info icon, and a switch.
 * The row has no subtitle. The info icon holds what the tool does, and how this model receives it.
 * An amber mark appears when the loaded model does not get the full schema.
 */
@Composable
internal fun ToolsSettingsSection(
    settings: SpokeToolSettings,
    onSettingsChange: (SpokeToolSettings) -> Unit,
    toolsSupported: Boolean,
    toolsUnsupportedReason: String? = null,
    onReadRememberedFacts: () -> List<RememberedFact>,
    onWriteRememberedFacts: (List<RememberedFactDraft>) -> Unit,
    onChooseWorkspace: () -> Unit,
    onClearWorkspace: () -> Unit,
    modelLoaded: Boolean = false,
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
) {
    var infoTitle by remember { mutableStateOf<String?>(null) }
    var infoBody by remember { mutableStateOf("") }
    var infoReason by remember { mutableStateOf<String?>(null) }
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
    var generalExpanded by rememberSaveable { mutableStateOf(false) }
    var memoryExpanded by rememberSaveable { mutableStateOf(false) }
    var workspaceExpanded by rememberSaveable { mutableStateOf(false) }
    var webAccessExpanded by rememberSaveable { mutableStateOf(false) }
    var editingFacts by remember { mutableStateOf(false) }
    var explainingWeb by remember { mutableStateOf(false) }
    var factRows by remember { mutableStateOf<List<FactEditorRow>>(emptyList()) }
    var nextFactId by remember { mutableStateOf(0L) }
    var factsError by remember { mutableStateOf<String?>(null) }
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

    val generalTools = remember {
        SpokeTools.CATALOG.filter {
            !it.leavesPhone && !it.needsWorkspace && !it.documentReader && it.inSettings && it.id !in MEMORY_TOOL_IDS
        }
    }
    val memoryTools = remember { SpokeTools.CATALOG.filter { it.id in MEMORY_TOOL_IDS } }
    val workspaceTools = remember { SpokeTools.CATALOG.filter { it.needsWorkspace } }
    val webTools = remember { SpokeTools.CATALOG.filter { it.leavesPhone } }

    val showInfo: (String, String, String?) -> Unit = { title, body, reason ->
        infoTitle = title
        infoBody = body
        infoReason = reason
    }

    val openFactsEditor: () -> Unit = {
        factRows = onReadRememberedFacts().map { row ->
            FactEditorRow(
                id = nextFactId++,
                name = row.name,
                fact = row.fact,
                savedOn = row.savedOn,
                originalName = row.name,
                originalFact = row.fact,
            )
        }
        factsError = null
        editingFacts = true
    }

    val allExpanded = generalExpanded && memoryExpanded && workspaceExpanded && webAccessExpanded

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Tools",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.weight(1f),
            )
            CompactSwitch(
                checked = settings.master,
                onCheckedChange = { onSettingsChange(settings.copy(master = it)) },
                enabled = toolsSupported,
            )
        }
        if (!toolsSupported) {
            Text(
                toolsUnsupportedReason ?: SpokeTools.TEMPLATE_REASON,
                color = Color(0xFFFFB74D),
                fontSize = 12.sp,
            )
        }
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Tool sections",
                color = Color(0xFFB0BEC5),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            TextButton(
                onClick = {
                    val next = !allExpanded
                    generalExpanded = next
                    memoryExpanded = next
                    workspaceExpanded = next
                    webAccessExpanded = next
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    if (allExpanded) "Collapse all" else "Expand all",
                    color = Color(0xFF64B5F6),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        val generalOnCount = generalTools.count { SpokeTools.enabled(settings, it.id) } + if (settings.documents) 1 else 0
        CollapsibleSettingsSection(
            title = "General",
            expanded = generalExpanded,
            onToggle = { generalExpanded = !generalExpanded },
            summary = "$generalOnCount/${generalTools.size + 1} on",
        ) {
            generalTools.forEach { tool ->
                CatalogToolRow(
                    tool = tool,
                    checked = SpokeTools.enabled(settings, tool.id),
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
                    onCheckedChange = { enabled ->
                        onSettingsChange(SpokeTools.withEnabled(settings, tool.id, enabled))
                        if (enabled && tool.id == SpokeToolId.GET_LOCATION) {
                            locationPermission.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                ),
                            )
                        }
                    },
                    onShowInfo = showInfo,
                )
                if (tool.id == SpokeToolId.ASK_USER) {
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
                    DocumentsRow(
                        checked = settings.documents,
                        enabled = toolsSupported,
                        contextMark = contextMarkLabel(documentDelivery),
                        onCheckedChange = { onSettingsChange(settings.copy(documents = it)) },
                        onInfo = {
                            val body = if (documentDelivery == null) {
                                SpokeTools.DOCUMENTS_INFO
                            } else {
                                SpokeTools.DOCUMENTS_INFO + "\n\n" + SpokeTools.contextMark(documentDelivery)
                            }
                            showInfo("Documents", body, null)
                        },
                    )
                }
            }
        }

        val memoryOnCount = memoryTools.count { SpokeTools.enabled(settings, it.id) }
        CollapsibleSettingsSection(
            title = "Memory",
            expanded = memoryExpanded,
            onToggle = { memoryExpanded = !memoryExpanded },
            summary = "$memoryOnCount/${memoryTools.size} on",
        ) {
            memoryTools.forEach { tool ->
                CatalogToolRow(
                    tool = tool,
                    checked = SpokeTools.enabled(settings, tool.id),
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
                    onCheckedChange = { enabled ->
                        onSettingsChange(SpokeTools.withEnabled(settings, tool.id, enabled))
                    },
                    onShowInfo = showInfo,
                    onEditFacts = if (tool.id == SpokeToolId.REMEMBER) openFactsEditor else null,
                )
            }
        }

        val workspaceOnCount = workspaceTools.count { SpokeTools.saved(settings, it.id) }
        val workspaceSummary = if (settings.workspaceUri.isBlank()) {
            "No folder"
        } else {
            "$workspaceOnCount/${workspaceTools.size} on"
        }
        CollapsibleSettingsSection(
            title = "Workspace",
            expanded = workspaceExpanded,
            onToggle = { workspaceExpanded = !workspaceExpanded },
            summary = workspaceSummary,
        ) {
            WorkspaceRow(
                path = workspaceFolderPath(settings),
                chosen = settings.workspaceUri.isNotBlank(),
                onChoose = onChooseWorkspace,
                onClear = if (settings.workspaceUri.isBlank()) null else onClearWorkspace,
                onInfo = { showInfo("Workspace", SpokeTools.WORKSPACE_INFO, null) },
            )
            workspaceTools.forEach { tool ->
                CatalogToolRow(
                    tool = tool,
                    checked = SpokeTools.saved(settings, tool.id),
                    enabled = toolsSupported && settings.workspaceUri.isNotBlank(),
                    indent = true,
                    settings = settings,
                    toolsSupported = toolsSupported,
                    modelLoaded = modelLoaded,
                    contextTokens = contextTokens,
                    localModel = localModel,
                    factsInPrompt = factsInPrompt,
                    pictures = pictures,
                    documentsInChat = documentsInChat,
                    onCheckedChange = { onSettingsChange(SpokeTools.withEnabled(settings, tool.id, it)) },
                    onShowInfo = showInfo,
                )
            }
        }

        val webOnCount = webTools.count { SpokeTools.saved(settings, it.id) }
        val webSummary = if (!settings.webAccess) "Off" else "$webOnCount/${webTools.size} on"
        CollapsibleSettingsSection(
            title = "Web Access",
            expanded = webAccessExpanded,
            onToggle = { webAccessExpanded = !webAccessExpanded },
            summary = webSummary,
        ) {
            WebAccessRow(
                checked = settings.webAccess,
                enabled = toolsSupported,
                onCheckedChange = { want ->
                    if (!want) {
                        onSettingsChange(settings.copy(webAccess = false))
                    } else if (settings.webAccessExplained) {
                        onSettingsChange(settings.copy(webAccess = true))
                    } else {
                        explainingWeb = true
                    }
                },
                onInfo = { showInfo("Web access", SpokeTools.WEB_ACCESS_INFO, null) },
            )
            webTools.forEach { tool ->
                CatalogToolRow(
                    tool = tool,
                    checked = SpokeTools.saved(settings, tool.id),
                    enabled = toolsSupported && settings.webAccess,
                    indent = true,
                    settings = settings,
                    toolsSupported = toolsSupported,
                    modelLoaded = modelLoaded,
                    contextTokens = contextTokens,
                    localModel = localModel,
                    factsInPrompt = factsInPrompt,
                    pictures = pictures,
                    documentsInChat = documentsInChat,
                    onCheckedChange = { onSettingsChange(SpokeTools.withEnabled(settings, tool.id, it)) },
                    onShowInfo = showInfo,
                )
            }
        }

        McpSettingsSection(
            servers = mcpServers,
            states = mcpStates,
            webAccess = settings.webAccess,
            toolsSupported = toolsSupported,
            onAddServer = onAddMcpServer,
            onUpdateServer = onUpdateMcpServer,
            onRemoveServer = onRemoveMcpServer,
            onConnectServer = onConnectMcpServer,
            onDisconnectServer = onDisconnectMcpServer,
            onToggleTool = onToggleMcpTool,
            onToggleAllTools = onToggleAllMcpTools,
        )
    }

    if (explainingWeb) {
        WebAccessExplainerDialog(
            onEnable = {
                explainingWeb = false
                onSettingsChange(settings.copy(webAccess = true, webAccessExplained = true))
            },
            onDismiss = { explainingWeb = false },
        )
    }

    val title = infoTitle
    if (title != null) {
        AlertDialog(
            onDismissRequest = { infoTitle = null },
            containerColor = Color(0xFF2A2A2A),
            title = { Text(title, color = Color.White, fontWeight = FontWeight.Medium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(infoBody, color = Color(0xFFDDDDDD), fontSize = 14.sp)
                    val reason = infoReason
                    if (reason != null) {
                        Text(reason, color = Color(0xFFFFB74D), fontSize = 14.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { infoTitle = null }) {
                    Text("Close", color = Color(0xFF64B5F6))
                }
            },
        )
    }

    if (editingFacts) {
        FactsEditorScreen(
            rows = factRows,
            error = factsError,
            onName = { index, value ->
                factRows = factRows.mapIndexed { i, row -> if (i == index) row.copy(name = value) else row }
            },
            onFact = { index, value ->
                factRows = factRows.mapIndexed { i, row -> if (i == index) row.copy(fact = value) else row }
            },
            onDelete = { index -> factRows = factRows.filterIndexed { i, _ -> i != index } },
            onAdd = {
                factRows = factRows + FactEditorRow(id = nextFactId++)
            },
            onDismiss = { editingFacts = false },
            onSave = {
                try {
                    onWriteRememberedFacts(
                        factRows.map { row ->
                            RememberedFactDraft(
                                name = row.name,
                                fact = row.fact,
                                savedOn = row.savedOn,
                                originalName = row.originalName,
                                originalFact = row.originalFact,
                            )
                        },
                    )
                    editingFacts = false
                } catch (e: Exception) {
                    factsError = e.message ?: "Could not update saved facts."
                }
            },
        )
    }
}

@Composable
private fun CatalogToolRow(
    tool: SpokeTool,
    checked: Boolean,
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
    onCheckedChange: (Boolean) -> Unit,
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
        checked = checked,
        enabled = enabled,
        indent = indent,
        contextMark = contextMarkLabel(delivery),
        onCheckedChange = onCheckedChange,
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
private fun RoundsRow(
    roundsText: String,
    unlimited: Boolean,
    enabled: Boolean,
    onInfo: () -> Unit,
    onToggleUnlimited: () -> Unit,
    onRoundsText: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InfoLabel("Max tool rounds", "About max tool rounds", onInfo)
        Spacer(modifier = Modifier.weight(1f))
        Surface(
            color = if (unlimited) Color(0xFF1E3A5F) else Color(0xFF1F2329),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(
                1.dp,
                if (unlimited) Color(0xFF64B5F6) else Color(0xFF444444),
            ),
            modifier = Modifier
                .padding(end = 8.dp)
                .clickable(enabled = enabled, onClick = onToggleUnlimited),
        ) {
            Text(
                text = "Unlimited",
                color = if (!enabled) Color(0xFF757575) else if (unlimited) Color(0xFF90CAF9) else Color(0xFFB0BEC5),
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
            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(64.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                disabledTextColor = Color(0xFF9E9E9E),
                focusedBorderColor = Color(0xFF4285F4),
                unfocusedBorderColor = Color(0xFF444444),
                disabledBorderColor = Color(0xFF333333),
                cursorColor = Color.White,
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
    path: String,
    chosen: Boolean,
    onChoose: () -> Unit,
    onClear: (() -> Unit)?,
    onInfo: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InfoLabel("Workspace", "About the workspace", onInfo)
            Spacer(modifier = Modifier.weight(1f))
        }
        Text(
            text = path.ifBlank { "No folder" }.replace("/", "/\u200b"),
            color = Color(0xFFB0BEC5),
            fontSize = 13.sp,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = onChoose,
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 8.dp),
            ) {
                Text(if (chosen) "Change folder" else "Choose folder", color = Color(0xFF64B5F6))
            }
            if (onClear != null) {
                TextButton(onClick = onClear) {
                    Text("Clear", color = Color(0xFF9E9E9E))
                }
            }
        }
    }
}

@Composable
private fun WebAccessRow(
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onInfo: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InfoLabel("Web access", "About web access", onInfo)
        Spacer(modifier = Modifier.weight(1f))
        CompactSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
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
): SchemaDelivery? = SpokeTools.contextDelivery(
    tool,
    settings,
    toolsSupported,
    pictures,
    factsInPrompt,
    contextTokens,
    localModel,
    modelLoaded,
    documentsInChat = documentsInChat,
)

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
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onInfo: () -> Unit,
    contextMark: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InfoLabel("Documents", "About documents", onInfo)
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
        Spacer(modifier = Modifier.weight(1f))
        CompactSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

private fun contextMarkLabel(delivery: SchemaDelivery?): String? =
    delivery?.takeIf { SpokeTools.showsContextMark(it) }?.let { SpokeTools.contextMark(it) }

@Composable
private fun ToolRow(
    tool: SpokeTool,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onInfo: () -> Unit,
    indent: Boolean = false,
    contextMark: String? = null,
    onEditFacts: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (indent) 24.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InfoLabel(tool.title, "About ${tool.title}", onInfo)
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
        Spacer(modifier = Modifier.weight(1f))
        CompactSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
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
private fun FactsEditorScreen(
    rows: List<FactEditorRow>,
    error: String?,
    onName: (Int, String) -> Unit,
    onFact: (Int, String) -> Unit,
    onDelete: (Int) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedBorderColor = Color(0xFF4285F4),
        unfocusedBorderColor = Color(0xFF444444),
        cursorColor = Color.White,
    )
    val listState = rememberLazyListState()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF121212))
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.ime)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Remembered facts",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onSave) {
                    Text("Save", color = Color(0xFF64B5F6), fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = onDismiss) {
                    Text("Back", color = Color(0xFFB0BEC5), fontWeight = FontWeight.SemiBold)
                }
            }
            Text(
                "Each row is a name and a fact. The saved day updates when a row changes. This table is shared by every chat.",
                color = Color(0xFFDDDDDD),
                fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Name", color = Color(0xFF9E9E9E), fontSize = 12.sp, modifier = Modifier.weight(0.4f))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Fact", color = Color(0xFF9E9E9E), fontSize = 12.sp, modifier = Modifier.weight(0.6f))
                Spacer(modifier = Modifier.width(32.dp))
            }
            Spacer(modifier = Modifier.height(8.dp))
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .lazyScrollPositionIndicator(listState),
                contentPadding = PaddingValues(start = 20.dp, end = 12.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = row.name,
                            onValueChange = { onName(index, it) },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                            modifier = Modifier.weight(0.4f),
                            colors = fieldColors,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedTextField(
                            value = row.fact,
                            onValueChange = { onFact(index, it) },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                            modifier = Modifier.weight(0.6f),
                            colors = fieldColors,
                        )
                        IconButton(onClick = { onDelete(index) }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "Delete row",
                                tint = Color(0xFF9E9E9E),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
            TextButton(
                onClick = onAdd,
                modifier = Modifier.padding(horizontal = 12.dp),
            ) {
                Text("Add row", color = Color(0xFF64B5F6))
            }
            if (error != null) {
                Text(
                    error,
                    color = Color(0xFFFFB74D),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun InfoLabel(text: String, contentDescription: String, onInfo: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text,
            color = Color.White,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            modifier = Modifier
                .clickable(onClick = onInfo)
                .padding(vertical = 8.dp),
        )
        InfoIcon(contentDescription = contentDescription, onClick = onInfo)
    }
}

@Composable
private fun InfoIcon(contentDescription: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(32.dp)) {
        Icon(
            Icons.Filled.Info,
            contentDescription = contentDescription,
            tint = Color(0xFF64B5F6),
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
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF2A2A2A),
        title = { Text("Web access", color = Color.White, fontWeight = FontWeight.Medium) },
        text = { Text(SpokeTools.WEB_ACCESS_EXPLAINER, color = Color(0xFFDDDDDD), fontSize = 14.sp) },
        confirmButton = {
            TextButton(onClick = onEnable) {
                Text("Enable", color = Color(0xFF64B5F6))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Not now", color = Color(0xFF9E9E9E))
            }
        },
    )
}
