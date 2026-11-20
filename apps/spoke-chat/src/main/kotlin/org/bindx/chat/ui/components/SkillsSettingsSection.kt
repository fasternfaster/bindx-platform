package org.bindx.chat.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.bindx.chat.tools.SkillKind
import org.bindx.chat.tools.SpokeSkill
import org.bindx.chat.tools.SpokeSkills
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.rememberMultiLineEntry
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

private sealed interface SkillEditorState {
    data object Add : SkillEditorState
    data class Import(val parsed: SpokeSkills.ParsedMarkdownSkill) : SkillEditorState
    data class Edit(val skill: SpokeSkill) : SkillEditorState
}

/**
 * Skills tab in Spoke Chat settings (`SPOKE-16`), listing built-in (`Guide`, `Settings`) and
 * user-defined custom skills with enable switches, editing, and removal.
 */
@Composable
internal fun SkillsSettingsSection(
    skills: List<SpokeSkill>,
    toolsMasterOn: Boolean,
    onToggleSkill: (String, Boolean) -> Unit,
    onAddSkill: (String, String, String) -> Result<Unit>,
    onEditSkill: (String, String, String, String) -> Result<Unit>,
    onRemoveSkill: (String) -> Unit,
) {
    var editorState by remember { mutableStateOf<SkillEditorState?>(null) }
    var viewingSkill by remember { mutableStateOf<SpokeSkill?>(null) }
    var pendingDelete by remember { mutableStateOf<SpokeSkill?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                it.readText()
            } ?: error("Could not read file.")
        }.onSuccess { raw ->
            importError = null
            editorState = SkillEditorState.Import(SpokeSkills.parseMarkdownSkill(raw))
        }.onFailure { err ->
            importError = err.message ?: "Could not read markdown file."
        }
    }
    val safPrefs = remember { context.getSharedPreferences("spoke_skills_saf", Context.MODE_PRIVATE) }
    var skillsTreeUri by remember {
        mutableStateOf(safPrefs.getString("skills_saf_tree_uri", null)?.let(Uri::parse))
    }
    var showFolderPicker by remember { mutableStateOf(false) }
    val folderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        safPrefs.edit().putString("skills_saf_tree_uri", uri.toString()).apply()
        skillsTreeUri = uri
        importError = null
    }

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
                text = "Skills",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { importLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*")) },
            ) {
                Text(
                    text = "Import .md",
                    color = Color(0xFF64B5F6),
                    fontWeight = FontWeight.SemiBold,
                )
            }
            TextButton(onClick = { editorState = SkillEditorState.Add }) {
                Text(
                    text = "Add skill",
                    color = Color(0xFF64B5F6),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Text(
            text = "Skills run inside Spoke Chat through the tool loop when Tools are on.",
            color = Color.Gray,
            fontSize = 12.sp,
        )
        Surface(
            color = Color(0xFF1B1E23),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, Color(0xFF2B3038)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val folderName = skillsTreeUri?.let { uri ->
                    DocumentFile.fromTreeUri(context, uri)?.name ?: uri.lastPathSegment
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Skills folder",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = folderName ?: "Not set",
                        color = Color(0xFFB0BEC5),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (skillsTreeUri != null) {
                    TextButton(onClick = { showFolderPicker = true }) {
                        Text("Import", color = Color(0xFF64B5F6), fontSize = 12.sp)
                    }
                    TextButton(
                        onClick = {
                            safPrefs.edit().remove("skills_saf_tree_uri").apply()
                            skillsTreeUri = null
                        },
                    ) {
                        Text("Clear", color = Color(0xFFB0BEC5), fontSize = 12.sp)
                    }
                } else {
                    TextButton(onClick = { folderLauncher.launch(null) }) {
                        Text("Choose", color = Color(0xFF64B5F6), fontSize = 12.sp)
                    }
                }
            }
        }
        val errText = importError
        if (errText != null) {
            Text(
                text = errText,
                color = Color(0xFFFF8A80),
                fontSize = 12.sp,
            )
        }
        if (!toolsMasterOn) {
            Surface(
                color = Color(0xFF282012),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Color(0x66FFB74D)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Turn on the Tools master switch on the Tools tab to offer skills in chat.",
                    color = Color(0xFFFFB74D),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
        if (skills.isEmpty()) {
            Surface(
                color = Color(0xFF1B1E23),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Color(0xFF2B3038)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "No skills configured. Tap Add skill to create one.",
                    color = Color(0xFFB0BEC5),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            skills.forEach { skill ->
                SkillRow(
                    skill = skill,
                    onView = { viewingSkill = skill },
                    onToggle = { enabled -> onToggleSkill(skill.id, enabled) },
                    onEdit = { editorState = SkillEditorState.Edit(skill) },
                    onRemove = { pendingDelete = skill },
                )
            }
        }
    }

    val currentViewing = viewingSkill
    if (currentViewing != null) {
        SkillMarkdownViewerDialog(
            skill = currentViewing,
            onDismiss = { viewingSkill = null },
            onEdit = {
                viewingSkill = null
                editorState = SkillEditorState.Edit(currentViewing)
            },
        )
    }

    if (showFolderPicker && skillsTreeUri != null) {
        val mdFiles = remember(skillsTreeUri) {
            DocumentFile.fromTreeUri(context, skillsTreeUri!!)?.listFiles()
                ?.filter { it.isFile && (it.name?.endsWith(".md", ignoreCase = true) == true) }
                ?.sortedBy { it.name?.lowercase() }
                ?: emptyList()
        }
        AlertDialog(
            onDismissRequest = { showFolderPicker = false },
            containerColor = Color(0xFF1B1E23),
            title = {
                Text("Import from Skills folder", color = Color.White, fontWeight = FontWeight.Bold)
            },
            text = {
                if (mdFiles.isEmpty()) {
                    Text("No .md files found in this folder.", color = Color(0xFFB0BEC5), fontSize = 13.sp)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        mdFiles.forEach { file ->
                            TextButton(
                                onClick = {
                                    showFolderPicker = false
                                    runCatching {
                                        context.contentResolver.openInputStream(file.uri)
                                            ?.bufferedReader(Charsets.UTF_8)
                                            ?.use { it.readText() }
                                            ?: error("Could not read ${file.name}.")
                                    }.onSuccess { raw ->
                                        importError = null
                                        editorState = SkillEditorState.Import(SpokeSkills.parseMarkdownSkill(raw))
                                    }.onFailure { err ->
                                        importError = err.message ?: "Could not read ${file.name}."
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = file.name ?: "skill.md",
                                    color = Color(0xFF64B5F6),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFolderPicker = false }) {
                    Text("Close", color = Color(0xFFB0BEC5))
                }
            },
        )
    }

    val currentEditor = editorState
    if (currentEditor != null) {
        val editingSkill = (currentEditor as? SkillEditorState.Edit)?.skill
        val importedParsed = (currentEditor as? SkillEditorState.Import)?.parsed
        SkillEditorDialog(
            editorKey = currentEditor,
            initialSkill = editingSkill,
            initialParsed = importedParsed,
            onDismiss = { editorState = null },
            onSave = { name, description, body ->
                if (editingSkill == null) {
                    onAddSkill(name, description, body)
                } else if (editingSkill.kind != SkillKind.CUSTOM) {
                    onAddSkill(name, description, body).onSuccess {
                        onToggleSkill(editingSkill.id, false)
                        skillsTreeUri?.let { treeUri ->
                            writeSkillToSafFolder(context, treeUri, name, description, body)
                        }
                    }
                } else {
                    onEditSkill(editingSkill.id, name, description, body)
                }
            },
        )
    }

    val deleteTarget = pendingDelete
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = Color(0xFF1B1E23),
            title = {
                Text(
                    text = "Remove ${deleteTarget.name}?",
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                )
            },
            text = {
                Text(
                    text = "This removes the skill from Spoke Chat settings.",
                    color = Color(0xFFDDDDDD),
                    fontSize = 14.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRemoveSkill(deleteTarget.id)
                        pendingDelete = null
                    },
                ) {
                    Text("Remove", color = Color(0xFF64B5F6), fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = Color(0xFF9E9E9E))
                }
            },
        )
    }
}

@Composable
private fun SkillRow(
    skill: SpokeSkill,
    onView: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        onClick = onView,
        color = Color(0xFF1B1E23),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, Color(0xFF2B3038)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = skill.name,
                        color = Color.White,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    SkillKindChip(skill.kind)
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = "Edit ${skill.name}",
                        tint = Color(0xFF64B5F6),
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onRemove, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete ${skill.name}",
                        tint = Color(0xFF9E9E9E),
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                CompactSwitch(checked = skill.enabled, onCheckedChange = onToggle)
            }
            if (skill.description.isNotBlank()) {
                Text(
                    text = skill.description,
                    color = Color(0xFFB0BEC5),
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun SkillKindChip(kind: SkillKind) {
    val label = when (kind) {
        SkillKind.GUIDE -> "Guide"
        SkillKind.SETTINGS -> "Settings"
        SkillKind.CUSTOM -> "Custom"
    }
    val tint = if (kind == SkillKind.CUSTOM) Color(0xFFB0BEC5) else Color(0xFF64B5F6)
    Surface(
        color = Color(0xFF121212),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, Color(0xFF2F3640)),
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

/** Full-screen formatted markdown reader for inspecting a skill without raw markdown noise. */
@Composable
private fun SkillMarkdownViewerDialog(
    skill: SpokeSkill,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
) {
    val scrollState = rememberScrollState()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = Color(0xFF121417),
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = skill.name,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    SkillKindChip(skill.kind)
                    Spacer(modifier = Modifier.weight(1f))
                    IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Edit ${skill.name}",
                            tint = Color(0xFF64B5F6),
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = Color(0xFFB0BEC5),
                        )
                    }
                }
                HorizontalDivider(color = Color(0xFF2B3038))
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScrollWithIndicator(scrollState)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (skill.description.isNotBlank()) {
                        Text(
                            text = skill.description,
                            color = Color(0xFFB0BEC5),
                            fontSize = 13.sp,
                        )
                        HorizontalDivider(color = Color(0xFF23272E))
                    }
                    MarkdownText(
                        markdown = skill.body,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** Modal dialog for adding a custom skill or editing an existing Guide, Settings, or Custom skill. */
@Composable
private fun SkillEditorDialog(
    editorKey: SkillEditorState,
    initialSkill: SpokeSkill?,
    initialParsed: SpokeSkills.ParsedMarkdownSkill? = null,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Result<Unit>,
) {
    var name by remember(editorKey) {
        mutableStateOf(initialSkill?.name ?: initialParsed?.name.orEmpty())
    }
    var description by remember(editorKey) {
        mutableStateOf(initialSkill?.description ?: initialParsed?.description.orEmpty())
    }
    var body by remember(editorKey) {
        mutableStateOf(initialSkill?.body ?: initialParsed?.body.orEmpty())
    }
    var errorText by remember(editorKey) {
        val missing = initialParsed?.missingFields.orEmpty()
        mutableStateOf(
            if (missing.isNotEmpty()) {
                "Missing required fields: ${missing.joinToString(", ")}. Fill them in before saving."
            } else {
                null
            },
        )
    }
    val dialogScroll = rememberScrollState()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1B1E23),
        title = {
            Text(
                text = if (initialSkill == null) "Add skill" else "Edit skill",
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScrollWithIndicator(dialogScroll),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Name", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            name = it
                            errorText = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("E.g. Writing Style", color = Color.Gray) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF64B5F6),
                            unfocusedBorderColor = Color(0xFF444444),
                            cursorColor = Color.White,
                        ),
                    )
                }
                MultiLineSkillField(
                    label = "Description",
                    value = description,
                    onValueChange = {
                        description = it
                        errorText = null
                    },
                    placeholder = "Short summary shown to the model when choosing tools.",
                    maxLines = 3,
                    minHeight = 64.dp,
                    maxHeight = 100.dp,
                )
                MultiLineSkillField(
                    label = "Skill text",
                    value = body,
                    onValueChange = {
                        body = it
                        errorText = null
                    },
                    placeholder = "Instructions or reference text returned when the model calls this skill.",
                    maxLines = 8,
                    minHeight = 110.dp,
                    maxHeight = 200.dp,
                )
                if (initialSkill?.kind == SkillKind.SETTINGS) {
                    Text(
                        text = "The built-in Spoke Chat settings action stays attached to this skill.",
                        color = Color(0xFF64B5F6),
                        fontSize = 12.sp,
                    )
                }
                val currentError = errorText
                if (currentError != null) {
                    Text(
                        text = currentError,
                        color = Color(0xFFFFB74D),
                        fontSize = 12.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(name, description, body)
                        .onSuccess { onDismiss() }
                        .onFailure { err -> errorText = err.message ?: "Could not save skill." }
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

@Composable
private fun MultiLineSkillField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    maxLines: Int,
    minHeight: Dp,
    maxHeight: Dp,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 13.sp)
        val entry = rememberMultiLineEntry(
            maxLines = maxLines,
            minHeight = minHeight,
            maxHeight = maxHeight,
            shape = OutlinedTextFieldDefaults.shape,
            focusedBorderColor = Color(0xFF64B5F6),
            unfocusedBorderColor = Color(0xFF444444),
        )
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .then(entry.modifier),
            interactionSource = entry.interactionSource,
            maxLines = entry.fieldMaxLines,
            placeholder = { Text(placeholder, color = Color.Gray) },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
                cursorColor = Color.White,
            ),
        )
    }
}

private fun writeSkillToSafFolder(
    context: Context,
    treeUri: Uri,
    name: String,
    description: String,
    body: String,
) {
    runCatching {
        val dir = DocumentFile.fromTreeUri(context, treeUri) ?: return
        val slug = SpokeSkills.normalizeFunctionName(name).ifBlank { "custom_skill" }
        val fileName = "$slug.md"
        dir.findFile(fileName)?.delete()
        val doc = dir.createFile("text/markdown", fileName) ?: return
        val content = buildString {
            appendLine("---")
            appendLine("name: $name")
            appendLine("description: $description")
            appendLine("---")
            appendLine()
            append(body.trim())
            appendLine()
        }
        context.contentResolver.openOutputStream(doc.uri)?.bufferedWriter(Charsets.UTF_8)?.use {
            it.write(content)
        }
    }
}
