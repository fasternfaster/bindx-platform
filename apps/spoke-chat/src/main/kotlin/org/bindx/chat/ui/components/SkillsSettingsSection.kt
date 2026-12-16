package org.bindx.chat.ui.components

import org.bindx.chat.ui.theme.LocalSpokeColors

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
import org.bindx.chat.tools.ApiScopeToggle
import org.bindx.chat.tools.SkillKind
import org.bindx.chat.tools.SpokeSkill
import org.bindx.chat.tools.SpokeSkills
import org.bindx.chat.tools.ToolTokenEstimator
import org.bindx.runtime.common.ui.rememberMultiLineEntry
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

private sealed interface SkillEditorState {
    data object Add : SkillEditorState
    data class Import(
        val parsed: SpokeSkills.ParsedMarkdownSkill,
        val sourceFileName: String? = null,
    ) : SkillEditorState
    data class Edit(val skill: SpokeSkill) : SkillEditorState
}

/**
 * Skills tab in Spoke Chat settings (`SPOKE-16`), listing built-in (`Guide`, `Settings`) and
 * user-defined custom skills with enable switches, editing, and removal.
 */
@Composable
internal fun SkillsSettingsSection(
    skills: List<SpokeSkill>,
    skillsMaster: Boolean = true,
    onSkillsMasterChange: (Boolean) -> Unit = {},
    toolsMasterOn: Boolean,
    onToggleSkill: (String, Boolean) -> Unit,
    onAddSkill: (String, String, String, String?) -> Result<SpokeSkill>,
    onEditSkill: (String, String, String, String, String?) -> Result<SpokeSkill>,
    onImportFolderSkills: (List<SpokeSkills.FolderSkillFile>) -> List<SpokeSkill>,
    onRemoveSkill: (String) -> Unit,
    searchQuery: String = "",
    skillsMasterMode: ApiScopeToggle = ApiScopeToggle.fromBoolean(skillsMaster),
    onSkillsMasterModeChange: (ApiScopeToggle) -> Unit = { onSkillsMasterChange(it.isEnabled()) },
    onToggleSkillMode: (String, ApiScopeToggle) -> Unit = { id, mode -> onToggleSkill(id, mode.isEnabled()) },
    hasWebApiEndpoints: Boolean = false,
) {
    var editorState by remember { mutableStateOf<SkillEditorState?>(null) }
    var viewingSkill by remember { mutableStateOf<SpokeSkill?>(null) }
    var pendingDelete by remember { mutableStateOf<SpokeSkill?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    var showSkillsInfo by remember { mutableStateOf(false) }
    var expandedSkillIds by remember { mutableStateOf(emptySet<String>()) }
    val trimmedQuery = searchQuery.trim()
    val isSearching = trimmedQuery.isNotEmpty()
    val matches = remember(trimmedQuery, skills) {
        SettingsSearch.matchSkills(trimmedQuery, skills)
    }
    val context = LocalContext.current
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val fileName = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment
            val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                it.readText()
            } ?: error("Could not read file.")
            fileName to raw
        }.onSuccess { (fileName, raw) ->
            importError = null
            editorState = SkillEditorState.Import(
                parsed = SpokeSkills.parseMarkdownSkill(raw, fileName = fileName),
                sourceFileName = fileName,
            )
        }.onFailure { err ->
            importError = err.message ?: "Could not read markdown file."
        }
    }
    val safPrefs = remember { context.getSharedPreferences("spoke_skills_saf", Context.MODE_PRIVATE) }
    var skillsTreeUri by remember {
        mutableStateOf(safPrefs.getString("skills_saf_tree_uri", null)?.let(Uri::parse))
    }

    fun syncFromSafFolder(treeUri: Uri) {
        runCatching {
            val files = readAllSkillsFromSafFolder(context, treeUri)
            onImportFolderSkills(files)
            importError = if (files.isEmpty()) {
                "No .md files found in the selected folder."
            } else {
                null
            }
        }.onFailure { err ->
            importError = err.message ?: "Could not read skills folder."
        }
    }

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
        syncFromSafFolder(uri)
    }

    val skillsMasterEnabled = skillsMasterMode.isEnabled()
    val totalSkillsCost = remember(skills, skillsMasterEnabled) {
        ToolTokenEstimator.totalEnabledSkillsCost(skills, skillsMasterEnabled)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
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
                    val spoke = LocalSpokeColors.current
                    Text(
                        text = "Skills",
                        color = spoke.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    )
                    IconButton(
                        onClick = { showSkillsInfo = true },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = "About skills",
                            tint = spoke.accentBlue,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        text = ToolTokenEstimator.formatTokens(totalSkillsCost.tokens),
                        color = if (skillsMasterEnabled && totalSkillsCost.tokens > 0) spoke.accentBlue else spoke.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
                ApiScopeSwitch(
                    value = skillsMasterMode,
                    onValueChange = onSkillsMasterModeChange,
                    showThreeState = hasWebApiEndpoints,
                )
            }
        }
        if (!isSearching || matches.sectionMatched) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val spoke = LocalSpokeColors.current
                Text(
                    text = "Skills run inside Spoke Chat through the tool loop when Tools are on.",
                    color = spoke.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { importLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*")) },
                ) {
                    Text(
                        text = "Import .md",
                        color = spoke.accentBlue,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                TextButton(onClick = { editorState = SkillEditorState.Add }) {
                    Text(
                        text = "Add skill",
                        color = spoke.accentBlue,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        if (!isSearching || matches.folder) {
            val spoke = LocalSpokeColors.current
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val folderName = skillsTreeUri?.let { uri ->
                        DocumentFile.fromTreeUri(context, uri)?.name ?: uri.lastPathSegment
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Skills folder",
                            color = spoke.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = folderName ?: "Not set",
                            color = spoke.textSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (skillsTreeUri != null) {
                        TextButton(onClick = { skillsTreeUri?.let(::syncFromSafFolder) }) {
                            Text("Sync", color = spoke.accentBlue, fontSize = 12.sp)
                        }
                        TextButton(onClick = { folderLauncher.launch(skillsTreeUri) }) {
                            Text("Change", color = spoke.accentBlue, fontSize = 12.sp)
                        }
                        TextButton(
                            onClick = {
                                safPrefs.edit().remove("skills_saf_tree_uri").apply()
                                skillsTreeUri = null
                                importError = null
                            },
                        ) {
                            Text("Clear", color = spoke.textMuted, fontSize = 12.sp)
                        }
                    } else {
                        TextButton(onClick = { folderLauncher.launch(null) }) {
                            Text("Choose", color = spoke.accentBlue, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        val errText = importError
        if (errText != null) {
            Text(
                text = errText,
                color = LocalSpokeColors.current.accentRed,
                fontSize = 12.sp,
            )
        }
        if (!isSearching || matches.sectionMatched) {
            val spoke = LocalSpokeColors.current
            if (!toolsMasterOn) {
                Surface(
                    color = spoke.accentAmberContainer,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, spoke.accentAmber.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Turn on the Tools master switch on the Tools tab to offer skills in chat.",
                        color = spoke.accentAmber,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            } else if (!skillsMasterEnabled) {
                Surface(
                    color = spoke.accentAmberContainer,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, spoke.accentAmber.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Skills are turned off. Turn on the Skills switch above to offer enabled skills in chat.",
                        color = spoke.accentAmber,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }
        val shownSkills = if (isSearching) matches.skills else skills
        if (skills.isEmpty()) {
            if (!isSearching || matches.sectionMatched) {
                val spoke = LocalSpokeColors.current
                Surface(
                    color = spoke.surfaceCard,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, spoke.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "No skills configured. Tap Add skill to create one.",
                        color = spoke.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        } else {
            val allExpanded = shownSkills.isNotEmpty() && shownSkills.all { it.id in expandedSkillIds }
            if (!isSearching && shownSkills.isNotEmpty()) {
                val spoke = LocalSpokeColors.current
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Skills",
                        color = spoke.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    TextButton(
                        onClick = {
                            expandedSkillIds = if (allExpanded) {
                                emptySet()
                            } else {
                                shownSkills.mapTo(mutableSetOf()) { it.id }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = if (allExpanded) "Collapse all" else "Expand all",
                            color = spoke.accentBlue,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            shownSkills.forEach { skill ->
                SkillRow(
                    skill = skill,
                    expanded = skill.id in expandedSkillIds,
                    onToggleExpand = {
                        expandedSkillIds = if (skill.id in expandedSkillIds) {
                            expandedSkillIds - skill.id
                        } else {
                            expandedSkillIds + skill.id
                        }
                    },
                    showThreeState = hasWebApiEndpoints,
                    onView = { viewingSkill = skill },
                    onModeChange = { mode -> onToggleSkillMode(skill.id, mode) },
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
            onEdit = if (currentViewing.isBuiltIn) {
                null
            } else {
                {
                    viewingSkill = null
                    editorState = SkillEditorState.Edit(currentViewing)
                }
            },
        )
    }

    val currentEditor = editorState
    if (currentEditor != null) {
        val editingSkill = (currentEditor as? SkillEditorState.Edit)?.skill
        val importState = currentEditor as? SkillEditorState.Import
        val importedParsed = importState?.parsed
        SkillEditorDialog(
            editorKey = currentEditor,
            initialSkill = editingSkill,
            initialParsed = importedParsed,
            onDismiss = { editorState = null },
            onSave = { name, description, body ->
                val activeTreeUri = skillsTreeUri
                when {
                    editingSkill == null -> {
                        val preferredFileName = importState?.sourceFileName?.takeIf {
                            it.endsWith(".md", ignoreCase = true)
                        } ?: if (activeTreeUri != null) {
                            "${SpokeSkills.normalizeFunctionName(name).ifBlank { "custom_skill" }}.md"
                        } else {
                            null
                        }
                        onAddSkill(name, description, body, preferredFileName).map { created ->
                            if (activeTreeUri != null) {
                                writeSkillToSafFolder(context, activeTreeUri, created)
                            }
                        }
                    }

                    editingSkill.isBuiltIn ->
                        Result.failure(IllegalArgumentException("Built-in skills cannot be edited."))

                    else -> {
                        val targetFileName = editingSkill.folderFileName ?: if (activeTreeUri != null) {
                            SpokeSkills.targetFolderFileName(editingSkill.copy(name = name))
                        } else {
                            null
                        }
                        onEditSkill(editingSkill.id, name, description, body, targetFileName).map { updated ->
                            if (activeTreeUri != null) {
                                writeSkillToSafFolder(
                                    context = context,
                                    treeUri = activeTreeUri,
                                    skill = updated,
                                    previousFileName = editingSkill.folderFileName,
                                )
                            }
                        }
                    }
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
                val hasFolderFile = skillsTreeUri != null &&
                    (deleteTarget.folderFileName != null || deleteTarget.kind == SkillKind.CUSTOM)
                Text(
                    text = if (hasFolderFile) {
                        "This removes the skill from Spoke Chat settings and deletes its markdown file from the Skills folder."
                    } else {
                        "This removes the skill from Spoke Chat settings."
                    },
                    color = spoke.textSecondary,
                    fontSize = 14.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        skillsTreeUri?.let { treeUri ->
                            deleteSkillFromSafFolder(context, treeUri, deleteTarget)
                        }
                        onRemoveSkill(deleteTarget.id)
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

    if (showSkillsInfo) {
        val spoke = LocalSpokeColors.current
        AlertDialog(
            onDismissRequest = { showSkillsInfo = false },
            containerColor = spoke.surfaceOverlay,
            title = { Text("Skills", color = spoke.textPrimary, fontWeight = FontWeight.Medium) },
            text = {
                Text(
                    text = ToolTokenEstimator.SKILLS_MASTER_INFO,
                    color = spoke.textSecondary,
                    fontSize = 14.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = { showSkillsInfo = false }) {
                    Text("Close", color = spoke.accentBlue)
                }
            },
        )
    }
}

@Composable
private fun SkillRow(
    skill: SpokeSkill,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    showThreeState: Boolean,
    onView: () -> Unit,
    onModeChange: (ApiScopeToggle) -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    val costText = remember(skill.functionName, skill.name, skill.description, skill.kind) {
        ToolTokenEstimator.formatTokens(ToolTokenEstimator.skillCost(skill).tokens)
    }
    val spoke = LocalSpokeColors.current
    Surface(
        onClick = onToggleExpand,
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
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse ${skill.name}" else "Expand ${skill.name}",
                    tint = spoke.iconMuted,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = skill.name,
                    color = spoke.textPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = costText,
                    color = spoke.accentBlue,
                    fontSize = 11.sp,
                    maxLines = 1,
                )
                Spacer(modifier = Modifier.width(8.dp))
                ApiScopeSwitch(
                    value = skill.mode,
                    onValueChange = onModeChange,
                    showThreeState = showThreeState,
                )
            }
            if (expanded) {
                if (skill.description.isNotBlank()) {
                    Text(
                        text = skill.description,
                        color = spoke.textSecondary,
                        fontSize = 12.sp,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onView) {
                        Text(
                            text = "View details",
                            color = spoke.accentBlue,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (!skill.isBuiltIn) {
                        IconButton(onClick = onEdit, modifier = Modifier.size(30.dp)) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Edit ${skill.name}",
                                tint = spoke.accentBlue,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(onClick = onRemove, modifier = Modifier.size(30.dp)) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Delete ${skill.name}",
                                tint = spoke.iconMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Full-screen formatted markdown reader for inspecting a skill without raw markdown noise. */
@Composable
private fun SkillMarkdownViewerDialog(
    skill: SpokeSkill,
    onDismiss: () -> Unit,
    onEdit: (() -> Unit)? = null,
) {
    val scrollState = rememberScrollState()
    val spoke = LocalSpokeColors.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            color = spoke.surfaceSheet,
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = skill.name,
                        color = spoke.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (onEdit != null) {
                        IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Edit ${skill.name}",
                                tint = spoke.accentBlue,
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = spoke.iconSecondary,
                        )
                    }
                }
                HorizontalDivider(color = spoke.borderSubtle)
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
                            color = spoke.textSecondary,
                            fontSize = 13.sp,
                        )
                        HorizontalDivider(color = spoke.borderSubtle)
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
    val spoke = LocalSpokeColors.current

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = spoke.surfaceOverlay,
        title = {
            Text(
                text = if (initialSkill == null) "Add skill" else "Edit skill",
                color = spoke.textPrimary,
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
                    Text("Name", color = spoke.textPrimary, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            name = it
                            errorText = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("E.g. Writing Style", color = spoke.textMuted) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = spoke.textPrimary,
                            unfocusedTextColor = spoke.textPrimary,
                            focusedBorderColor = spoke.accentBlue,
                            unfocusedBorderColor = spoke.borderStrong,
                            cursorColor = spoke.textPrimary,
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
                        color = spoke.accentBlue,
                        fontSize = 12.sp,
                    )
                } else if (initialSkill?.kind == SkillKind.IMAGE_PROMPT) {
                    Text(
                        text = "Dynamic guidance for the currently selected image model stays attached to this skill.",
                        color = spoke.accentBlue,
                        fontSize = 12.sp,
                    )
                }
                val currentError = errorText
                if (currentError != null) {
                    Text(
                        text = currentError,
                        color = spoke.accentAmber,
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
private fun MultiLineSkillField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    maxLines: Int,
    minHeight: Dp,
    maxHeight: Dp,
) {
    val spoke = LocalSpokeColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = spoke.textPrimary, fontWeight = FontWeight.Medium, fontSize = 13.sp)
        val entry = rememberMultiLineEntry(
            maxLines = maxLines,
            minHeight = minHeight,
            maxHeight = maxHeight,
            shape = OutlinedTextFieldDefaults.shape,
            focusedBorderColor = spoke.accentBlue,
            unfocusedBorderColor = spoke.borderStrong,
        )
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .then(entry.modifier),
            interactionSource = entry.interactionSource,
            maxLines = entry.fieldMaxLines,
            placeholder = { Text(placeholder, color = spoke.textMuted) },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = spoke.textPrimary,
                unfocusedTextColor = spoke.textPrimary,
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
                cursorColor = spoke.textPrimary,
            ),
        )
    }
}

private fun readAllSkillsFromSafFolder(
    context: Context,
    treeUri: Uri,
): List<SpokeSkills.FolderSkillFile> {
    val dir = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
    val mdFiles = dir.listFiles()
        .filter { it.isFile && (it.name?.endsWith(".md", ignoreCase = true) == true) }
        .sortedBy { it.name?.lowercase() }
    val out = ArrayList<SpokeSkills.FolderSkillFile>(mdFiles.size)
    for (file in mdFiles) {
        val fileName = file.name ?: continue
        val content = runCatching {
            context.contentResolver.openInputStream(file.uri)?.bufferedReader(Charsets.UTF_8)?.use {
                it.readText()
            }
        }.getOrNull() ?: continue
        out.add(SpokeSkills.FolderSkillFile(fileName = fileName, content = content))
    }
    return out
}

private fun findFileIgnoreCase(dir: DocumentFile, fileName: String): DocumentFile? =
    dir.findFile(fileName) ?: dir.listFiles().firstOrNull {
        it.isFile && it.name.equals(fileName, ignoreCase = true)
    }

private fun writeSkillToSafFolder(
    context: Context,
    treeUri: Uri,
    skill: SpokeSkill,
    previousFileName: String? = null,
) {
    runCatching {
        val dir = DocumentFile.fromTreeUri(context, treeUri) ?: return
        val targetFileName = SpokeSkills.targetFolderFileName(skill)
        if (!previousFileName.isNullOrBlank() && !previousFileName.equals(targetFileName, ignoreCase = true)) {
            findFileIgnoreCase(dir, previousFileName)?.delete()
        }
        val doc = findFileIgnoreCase(dir, targetFileName)
            ?: dir.createFile("text/markdown", targetFileName)
            ?: dir.createFile("text/plain", targetFileName)
            ?: return
        val content = SpokeSkills.formatMarkdownSkill(
            name = skill.name,
            description = skill.description,
            body = skill.body,
        )
        val out = context.contentResolver.openOutputStream(doc.uri, "wt")
            ?: context.contentResolver.openOutputStream(doc.uri)
            ?: return
        out.bufferedWriter(Charsets.UTF_8).use {
            it.write(content)
        }
    }
}

private fun deleteSkillFromSafFolder(
    context: Context,
    treeUri: Uri,
    skill: SpokeSkill,
) {
    runCatching {
        val dir = DocumentFile.fromTreeUri(context, treeUri) ?: return
        val candidates = buildSet {
            skill.folderFileName?.takeIf { it.isNotBlank() }?.let(::add)
            if (skill.kind == SkillKind.CUSTOM) {
                add(SpokeSkills.targetFolderFileName(skill))
            }
        }
        for (fileName in candidates) {
            findFileIgnoreCase(dir, fileName)?.delete()
        }
    }
}
