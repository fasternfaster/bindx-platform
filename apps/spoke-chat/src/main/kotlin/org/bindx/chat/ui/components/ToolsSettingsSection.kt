package org.bindx.chat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.RememberedFact
import org.bindx.chat.tools.RememberedFactDraft
import org.bindx.chat.tools.SpokeTool
import org.bindx.chat.tools.SpokeToolId
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

/**
 * Tools block in Chat & Model Settings. Each tool is a name, an info icon, and a switch.
 * The row has no subtitle. The info icon holds what the tool does.
 */
@Composable
internal fun ToolsSettingsSection(
    settings: SpokeToolSettings,
    onSettingsChange: (SpokeToolSettings) -> Unit,
    toolsSupported: Boolean,
    onReadRememberedFacts: () -> List<RememberedFact>,
    onWriteRememberedFacts: (List<RememberedFactDraft>) -> Unit,
    onChooseWorkspace: () -> Unit,
    onClearWorkspace: () -> Unit,
) {
    var infoTitle by remember { mutableStateOf<String?>(null) }
    var infoBody by remember { mutableStateOf("") }
    var roundsText by remember(settings.maxRounds) { mutableStateOf(settings.maxRounds.toString()) }
    var editingFacts by remember { mutableStateOf(false) }
    var explainingWeb by remember { mutableStateOf(false) }
    var factRows by remember { mutableStateOf<List<FactEditorRow>>(emptyList()) }
    var nextFactId by remember { mutableStateOf(0L) }
    var factsError by remember { mutableStateOf<String?>(null) }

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
            Text(SpokeTools.UNSUPPORTED_REASON, color = Color(0xFFFFB74D), fontSize = 12.sp)
        }
        RoundsRow(
            roundsText = roundsText,
            enabled = toolsSupported,
            onInfo = {
                infoTitle = "Max tool rounds"
                infoBody = SpokeTools.ROUNDS_INFO
            },
            onRoundsText = { digits ->
                roundsText = digits
                val parsed = digits.toIntOrNull() ?: return@RoundsRow
                onSettingsChange(settings.copy(maxRounds = SpokeTools.clampRounds(parsed)))
            },
        )
        SpokeTools.CATALOG.filter { !it.leavesPhone && !it.needsWorkspace }.forEach { tool ->
            ToolRow(
                tool = tool,
                checked = SpokeTools.enabled(settings, tool.id),
                enabled = toolsSupported,
                onCheckedChange = { onSettingsChange(SpokeTools.withEnabled(settings, tool.id, it)) },
                onInfo = {
                    infoTitle = tool.title
                    infoBody = tool.infoBody()
                },
                onEditFacts = if (tool.id == SpokeToolId.REMEMBER) {
                    {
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
                } else {
                    null
                },
            )
        }
        WorkspaceRow(
            name = settings.workspaceName,
            onChoose = onChooseWorkspace,
            onClear = if (settings.workspaceUri.isBlank()) null else onClearWorkspace,
            onInfo = {
                infoTitle = "Workspace"
                infoBody = SpokeTools.WORKSPACE_INFO
            },
        )
        SpokeTools.CATALOG.filter { it.needsWorkspace }.forEach { tool ->
            ToolRow(
                tool = tool,
                checked = SpokeTools.saved(settings, tool.id),
                enabled = toolsSupported && settings.workspaceUri.isNotBlank(),
                onCheckedChange = { onSettingsChange(SpokeTools.withEnabled(settings, tool.id, it)) },
                onInfo = {
                    infoTitle = tool.title
                    infoBody = tool.infoBody()
                },
            )
        }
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
            onInfo = {
                infoTitle = "Web access"
                infoBody = SpokeTools.WEB_ACCESS_INFO
            },
        )
        SpokeTools.CATALOG.filter { it.leavesPhone }.forEach { tool ->
            ToolRow(
                tool = tool,
                checked = SpokeTools.saved(settings, tool.id),
                enabled = toolsSupported && settings.webAccess,
                onCheckedChange = { onSettingsChange(SpokeTools.withEnabled(settings, tool.id, it)) },
                onInfo = {
                    infoTitle = tool.title
                    infoBody = tool.infoBody()
                },
            )
        }
    }

    if (explainingWeb) {
        AlertDialog(
            onDismissRequest = { explainingWeb = false },
            containerColor = Color(0xFF2A2A2A),
            title = { Text("Web access", color = Color.White, fontWeight = FontWeight.Medium) },
            text = { Text(SpokeTools.WEB_ACCESS_EXPLAINER, color = Color(0xFFDDDDDD), fontSize = 14.sp) },
            confirmButton = {
                TextButton(
                    onClick = {
                        explainingWeb = false
                        onSettingsChange(settings.copy(webAccess = true, webAccessExplained = true))
                    },
                ) {
                    Text("Enable", color = Color(0xFF64B5F6))
                }
            },
            dismissButton = {
                TextButton(onClick = { explainingWeb = false }) {
                    Text("Not now", color = Color(0xFF9E9E9E))
                }
            },
        )
    }

    val title = infoTitle
    if (title != null) {
        AlertDialog(
            onDismissRequest = { infoTitle = null },
            containerColor = Color(0xFF2A2A2A),
            title = { Text(title, color = Color.White, fontWeight = FontWeight.Medium) },
            text = { Text(infoBody, color = Color(0xFFDDDDDD), fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = { infoTitle = null }) {
                    Text("Close", color = Color(0xFF64B5F6))
                }
            },
        )
    }

    if (editingFacts) {
        FactsEditorDialog(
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
private fun RoundsRow(
    roundsText: String,
    enabled: Boolean,
    onInfo: () -> Unit,
    onRoundsText: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Max tool rounds",
            color = Color.White,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
        )
        InfoIcon(contentDescription = "About max tool rounds", onClick = onInfo)
        Spacer(modifier = Modifier.width(8.dp))
        OutlinedTextField(
            value = roundsText,
            onValueChange = { raw -> onRoundsText(raw.filter { it.isDigit() }.take(2)) },
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(72.dp),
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

@Composable
private fun WorkspaceRow(
    name: String,
    onChoose: () -> Unit,
    onClear: (() -> Unit)?,
    onInfo: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Workspace",
                color = Color.White,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            InfoIcon(contentDescription = "About the workspace", onClick = onInfo)
        }
        Text(
            text = name.ifBlank { "No folder" },
            color = Color(0xFF9E9E9E),
            fontSize = 12.sp,
            maxLines = 1,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onChoose) {
                Text(if (name.isBlank()) "Choose folder" else "Change folder", color = Color(0xFF64B5F6))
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
        Text(
            "Web access",
            color = Color.White,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
        )
        InfoIcon(contentDescription = "About web access", onClick = onInfo)
        Spacer(modifier = Modifier.width(4.dp))
        CompactSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

@Composable
private fun ToolRow(
    tool: SpokeTool,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onInfo: () -> Unit,
    onEditFacts: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            tool.title,
            color = Color.White,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
        )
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
        InfoIcon(contentDescription = "About ${tool.title}", onClick = onInfo)
        Spacer(modifier = Modifier.width(4.dp))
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
private fun FactsEditorDialog(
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
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF2A2A2A),
        title = { Text("Remembered facts", color = Color.White, fontWeight = FontWeight.Medium) },
        text = {
            Column {
                Text(
                    "Each row is a name and a fact. The saved day updates when a row changes. This table is shared by every chat.",
                    color = Color(0xFFDDDDDD),
                    fontSize = 14.sp,
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Name", color = Color(0xFF9E9E9E), fontSize = 12.sp, modifier = Modifier.weight(0.4f))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Fact", color = Color(0xFF9E9E9E), fontSize = 12.sp, modifier = Modifier.weight(0.6f))
                    Spacer(modifier = Modifier.width(32.dp))
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .verticalScrollWithIndicator(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rows.forEachIndexed { index, row ->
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
                TextButton(onClick = onAdd) {
                    Text("Add row", color = Color(0xFF64B5F6))
                }
                if (error != null) {
                    Text(error, color = Color(0xFFFFB74D), fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSave) {
                Text("Save", color = Color(0xFF64B5F6))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color(0xFF9E9E9E))
            }
        },
    )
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
