package org.bindx.runtime.ui.dashboard

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.storage.DuplicateModelGroup
import org.bindx.runtime.storage.ModelStorageDeleter
import org.bindx.runtime.storage.SafModelLoader

internal const val BYTES_PER_GB = 1_000_000_000L
internal const val BYTES_PER_MB = 1024L * 1024L
internal const val BYTES_PER_KB = 1024L

internal fun formatModelStorageBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= BYTES_PER_GB -> String.format(Locale.US, "%.1f GB", safe / 1_000_000_000.0)
        safe >= BYTES_PER_MB -> "${safe / BYTES_PER_MB} MB"
        safe >= BYTES_PER_KB -> "${safe / BYTES_PER_KB} KB"
        safe > 0L -> "$safe B"
        else -> "0 MB"
    }
}

internal fun resolveTotalModelStorageBytes(
    models: List<LocalModelEntity>,
    scannedTotalBytes: Long = 0L,
    cacheTotalBytes: Long = 0L,
): Long {
    val modelsSum = models.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    val base = if (models.isEmpty()) scannedTotalBytes.coerceAtLeast(0L) else maxOf(scannedTotalBytes, modelsSum)
    return base + cacheTotalBytes.coerceAtLeast(0L)
}

internal fun formatTotalModelStorageSummary(
    totalBytes: Long,
    modelCount: Int,
): String {
    val count = modelCount.coerceAtLeast(0)
    val unit = if (count == 1) "model" else "models"
    return "Total Model Storage: ${formatModelStorageBytes(totalBytes)} across $count $unit"
}

internal fun formatFolderModelSummary(
    models: List<LocalModelEntity>,
    folderUri: String,
    duplicateGroups: List<DuplicateModelGroup> = emptyList(),
): String {
    val inFolder = models.filter { SafModelLoader.isModelInFolder(it.fileUriString, folderUri) }
    val count = inFolder.size
    val unit = if (count == 1) "model" else "models"
    val indexedUris = inFolder.map { it.fileUriString }.toSet()
    val extraDuplicateBytes = duplicateGroups
        .flatMap { it.copies }
        .filter { it.fileUriString !in indexedUris && SafModelLoader.isModelInFolder(it.fileUriString, folderUri) }
        .sumOf { it.sizeBytes.coerceAtLeast(0L) }
    val folderBytes = inFolder.sumOf { it.sizeBytes.coerceAtLeast(0L) } + extraDuplicateBytes
    return if (count > 0 && folderBytes > 0L) {
        "$count $unit found (${formatModelStorageBytes(folderBytes)}) • Tap to browse"
    } else {
        "$count $unit found • Tap to browse"
    }
}

internal fun resolveDuplicatesToDelete(
    groups: List<DuplicateModelGroup>,
    keptUriByModelId: Map<String, String>,
): List<LocalModelEntity> = groups.flatMap { group ->
    val keptUri = keptUriByModelId[group.modelId] ?: return@flatMap emptyList()
    if (group.copies.none { it.fileUriString == keptUri }) {
        emptyList()
    } else {
        group.copies.filter { it.fileUriString != keptUri }
    }
}

@Composable
internal fun rememberScannedFolderTotalBytes(context: Context): Long {
    val prefs = remember(context) {
        runCatching { context.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE) }.getOrNull()
    }
    var bytes by remember(context) {
        mutableLongStateOf(SafModelLoader.getScannedFolderTotalBytes(context))
    }
    DisposableEffect(prefs) {
        if (prefs == null) return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == SafModelLoader.PREF_SCANNED_FOLDER_TOTAL_BYTES) {
                bytes = SafModelLoader.getScannedFolderTotalBytes(context)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        bytes = SafModelLoader.getScannedFolderTotalBytes(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return bytes
}

@Composable
internal fun rememberDetectedDuplicateGroups(context: Context): List<DuplicateModelGroup> {
    val prefs = remember(context) {
        runCatching { context.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE) }.getOrNull()
    }
    var groups by remember(context) {
        mutableStateOf(SafModelLoader.getDetectedDuplicates(context))
    }
    DisposableEffect(prefs) {
        if (prefs == null) return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == SafModelLoader.PREF_DETECTED_DUPLICATES_JSON) {
                groups = SafModelLoader.getDetectedDuplicates(context)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        groups = SafModelLoader.getDetectedDuplicates(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return groups
}

@Composable
fun ModelStorageCard(
    models: List<LocalModelEntity>,
    configuredFolderUris: Set<String>,
    onAddFolder: () -> Unit,
    onRescan: () -> Unit,
    onRemoveFolder: (String) -> Unit,
    onOpenStarterSuite: () -> Unit,
    totalStorageBytes: Long? = null,
    duplicateGroups: List<DuplicateModelGroup>? = null,
    onDeleteDuplicates: ((List<LocalModelEntity>) -> Unit)? = null,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val scannedTotalBytes = rememberScannedFolderTotalBytes(context)
    val observedDuplicates = rememberDetectedDuplicateGroups(context)
    val effectiveDuplicates = duplicateGroups ?: observedDuplicates
    var showDuplicatesDialog by remember { mutableStateOf(false) }

    // Collapse display-label twins even if prefs still temporarily hold aliases.
    val foldersToShow = remember(configuredFolderUris) {
        SafModelLoader.dedupeByDisplayLabel(configuredFolderUris)
    }
    val totalActiveFolders = foldersToShow.size
    val cacheRevision = org.bindx.runtime.ui.models.rememberModelCacheRevision()
    val cacheTotalBytes = remember(models, cacheRevision) {
        models.sumOf { SafModelLoader.getModelCacheSizeBytes(context, it) }
    }
    val effectiveTotalBytes = remember(models, configuredFolderUris, totalStorageBytes, scannedTotalBytes, cacheTotalBytes) {
        totalStorageBytes ?: resolveTotalModelStorageBytes(
            models = models,
            scannedTotalBytes = scannedTotalBytes,
            cacheTotalBytes = cacheTotalBytes,
        )
    }
    val totalSummaryText = remember(effectiveTotalBytes, models.size) {
        formatTotalModelStorageSummary(effectiveTotalBytes, models.size)
    }

    if (showDuplicatesDialog && effectiveDuplicates.isNotEmpty()) {
        DeleteDuplicatesDialog(
            groups = effectiveDuplicates,
            onDismiss = { showDuplicatesDialog = false },
            onConfirmDelete = { toDelete ->
                showDuplicatesDialog = false
                if (onDeleteDuplicates != null) {
                    onDeleteDuplicates(toDelete)
                } else {
                    coroutineScope.launch(Dispatchers.IO) {
                        val app = context.applicationContext as? BindXApplication
                        val dao = app?.database?.localModelDao()
                        for (copy in toDelete) {
                            ModelStorageDeleter.deleteModel(
                                context = context,
                                model = copy,
                                localModelDao = dao,
                                configuredRoots = configuredFolderUris,
                            )
                        }
                        onRescan()
                    }
                }
            },
        )
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Folder, contentDescription = null, tint = Color(0xFFFFA726), modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Model Storage Directories", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                }
                Text(
                    "$totalActiveFolders active",
                    fontSize = 11.sp,
                    color = if (totalActiveFolders > 0) Color(0xFF00E676) else Color(0xFFFFA726),
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = totalSummaryText,
                fontSize = 12.sp,
                color = Color(0xFFB0BEC5),
                fontWeight = FontWeight.Medium,
            )

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = Color(0xFF333333))
            Spacer(modifier = Modifier.height(10.dp))

            if (foldersToShow.isEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF252525)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Default.FolderOpen,
                            contentDescription = null,
                            tint = Color(0xFFFFA726),
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                "No Models Folder Linked",
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                fontSize = 12.sp,
                            )
                            Text(
                                "Tap '+ Add Model Folder' to link your local models directory (e.g. Documents/LLM Models).",
                                fontSize = 11.sp,
                                color = Color(0xFFB0BEC5),
                            )
                        }
                    }
                }
            } else {
                // Configured external SAF and storage folders (already display-deduped)
                foldersToShow.forEach { uriStr ->
                    val folderDisplay = SafModelLoader.formatDisplayPath(uriStr)
                    val count = models.count { SafModelLoader.isModelInFolder(it.fileUriString, uriStr) }
                    val folderSummary = formatFolderModelSummary(models, uriStr, effectiveDuplicates)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { openSystemFileBrowser(context, uriStr) }
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = "Browse Folder", tint = Color(0xFFFFB74D), modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(folderDisplay, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(
                                folderSummary,
                                fontSize = 11.sp,
                                color = if (count > 0) Color(0xFF00E676) else Color(0xFF888888),
                            )
                        }
                        IconButton(
                            onClick = { onRemoveFolder(uriStr) },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Remove Folder", tint = Color(0xFFFF7043), modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            if (effectiveDuplicates.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF2D2218)),
                    border = BorderStroke(1.dp, Color(0xFFFFB74D).copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = null,
                                tint = Color(0xFFFFB74D),
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Duplicate Models Detected (${effectiveDuplicates.size})",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFFCC80),
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        effectiveDuplicates.forEach { group ->
                            val totalGroupBytes = group.copies.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                            Text(
                                text = "• ${group.displayName} (${group.copies.size} copies • ${formatModelStorageBytes(totalGroupBytes)})",
                                fontSize = 11.sp,
                                color = Color(0xFFE0E0E0),
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = { showDuplicatesDialog = true },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF7043)),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Delete Duplicates", fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Action Buttons: Add Folder & Rescan
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Button(
                    onClick = onAddFolder,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A2A2A)),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add Model Folder", fontSize = 12.sp, color = Color.White)
                }

                OutlinedButton(
                    onClick = onRescan,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Rescan", fontSize = 12.sp, color = Color(0xFF00E676))
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = Color(0xFF2E2E2E))
            Spacer(modifier = Modifier.height(8.dp))

            // Web Resources & Starter Suite Links
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Find GGUF weights: ", fontSize = 11.sp, color = Color(0xFF888888))
                    TextButton(
                        onClick = {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://huggingface.co/models?search=gguf")).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(intent)
                        },
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Text("↗ Hugging Face", fontSize = 11.sp, color = Color(0xFFFFB74D), fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    TextButton(
                        onClick = {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://lmstudio.ai/models")).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(intent)
                        },
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Text("↗ LM Studio", fontSize = 11.sp, color = Color(0xFF00E676), fontWeight = FontWeight.SemiBold)
                    }
                }

                TextButton(
                    onClick = onOpenStarterSuite,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Icon(Icons.Default.Bolt, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(13.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Starter Suite", fontSize = 11.sp, color = Color(0xFF00E676), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun DeleteDuplicatesDialog(
    groups: List<DuplicateModelGroup>,
    onDismiss: () -> Unit,
    onConfirmDelete: (List<LocalModelEntity>) -> Unit,
) {
    val keptUriByModelId = remember(groups) {
        mutableStateMapOf<String, String>()
    }
    val toDelete = resolveDuplicatesToDelete(groups, keptUriByModelId)
    val allGroupsResolved = groups.all { group ->
        val kept = keptUriByModelId[group.modelId]
        kept != null && group.copies.any { it.fileUriString == kept }
    }
    val reclaimBytes = toDelete.sumOf { it.sizeBytes.coerceAtLeast(0L) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        title = {
            Text(
                "Resolve Duplicate Models",
                fontWeight = FontWeight.Bold,
                color = Color.White,
                fontSize = 16.sp,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScrollWithIndicator(rememberScrollState())
                    .padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Multiple folders share the same model ID. Select the copy you want to keep for each model; the other copy will be deleted.",
                    fontSize = 12.sp,
                    color = Color(0xFFCCCCCC),
                )
                groups.forEach { group ->
                    val selectedKeepUri = keptUriByModelId[group.modelId]
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF262626)),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "${group.displayName} (${group.modelId})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFFCC80),
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            group.copies.forEach { copy ->
                                val isKept = selectedKeepUri == copy.fileUriString
                                val isMarkedDelete = selectedKeepUri != null && !isKept
                                val displayPath = SafModelLoader.formatDisplayPath(copy.fileUriString)
                                val parentFolder = SafModelLoader.extractParentDirName(copy.fileUriString)
                                    ?: displayPath.substringBeforeLast('/')
                                val statusText = when {
                                    isKept -> "Keep (${formatModelStorageBytes(copy.sizeBytes)})"
                                    isMarkedDelete -> "Will delete (${formatModelStorageBytes(copy.sizeBytes)})"
                                    else -> "Duplicate • ${formatModelStorageBytes(copy.sizeBytes)} — tap to keep"
                                }
                                val statusColor = when {
                                    isKept -> Color(0xFF00E676)
                                    isMarkedDelete -> Color(0xFFFF5252)
                                    else -> Color(0xFFFFB74D)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { keptUriByModelId[group.modelId] = copy.fileUriString }
                                        .padding(vertical = 6.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(
                                        selected = isKept,
                                        onClick = { keptUriByModelId[group.modelId] = copy.fileUriString },
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = parentFolder,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White,
                                        )
                                        Text(
                                            text = displayPath,
                                            fontSize = 10.sp,
                                            color = Color(0xFF9E9E9E),
                                        )
                                        Text(
                                            text = statusText,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = statusColor,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmDelete(toDelete) },
                enabled = allGroupsResolved && toDelete.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252)),
            ) {
                val label = if (reclaimBytes > 0L) {
                    "Delete Duplicates (${formatModelStorageBytes(reclaimBytes)})"
                } else {
                    "Delete Duplicates"
                }
                Text(label, color = Color.White, fontSize = 12.sp)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.White)
            }
        },
    )
}

internal fun resolveFileBrowserDocumentId(folderUriStr: String): String? {
    val trimmed = folderUriStr.trim()
    if (trimmed.startsWith("content://", ignoreCase = true)) {
        val treePart = trimmed.substringAfter("/tree/", "")
            .substringBefore("/")
            .substringBefore("?")
        if (treePart.isNotBlank()) {
            return SafModelLoader.decodeUri(treePart)
        }
        return null
    }
    val rawPath = SafModelLoader.decodeUri(trimmed.removePrefix("file://"))
    val relPath = rawPath
        .removePrefix("/storage/emulated/0/")
        .removePrefix("/sdcard/")
        .trimStart('/')
    return "primary:$relPath"
}

internal fun buildFileBrowserCandidateIntents(folderUriStr: String): List<Intent> {
    val uri = Uri.parse(folderUriStr)
    val docId = resolveFileBrowserDocumentId(folderUriStr)
    val targetDocUri = if (uri?.scheme == "content") {
        try {
            val treeDocId = docId ?: android.provider.DocumentsContract.getTreeDocumentId(uri)
            android.provider.DocumentsContract.buildDocumentUriUsingTree(uri, treeDocId)
                ?: Uri.parse("$folderUriStr/document/${Uri.encode(treeDocId)}")
                ?: uri
        } catch (_: Exception) {
            uri
        }
    } else {
        val effectiveDocId = docId ?: "primary:"
        try {
            android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", effectiveDocId)
                ?: Uri.parse("content://com.android.externalstorage.documents/document/${Uri.encode(effectiveDocId)}")
        } catch (_: Exception) {
            Uri.parse("content://com.android.externalstorage.documents/document/${Uri.encode(effectiveDocId)}")
        }
    }
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
    val docMime = "vnd.android.document/directory"
    return listOf(
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(targetDocUri, docMime)
            putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, targetDocUri)
            addFlags(flags)
        },
        Intent("android.provider.action.BROWSE").apply {
            setDataAndType(targetDocUri, docMime)
            putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, targetDocUri)
            addFlags(flags)
        },
        Intent("android.intent.action.OPEN_DOCUMENT_TREE").apply {
            putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, targetDocUri)
            addFlags(flags)
        },
        Intent(Intent.ACTION_VIEW).apply {
            data = targetDocUri
            putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, targetDocUri)
            addFlags(flags)
        },
        Intent(Intent.ACTION_VIEW).apply {
            data = uri
            addFlags(flags)
        },
    )
}

private fun openSystemFileBrowser(context: android.content.Context, folderUriStr: String) {
    for (intent in buildFileBrowserCandidateIntents(folderUriStr)) {
        val launched = runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (launched) return
    }
    android.widget.Toast.makeText(
        context,
        "Cannot open file browser for this directory",
        android.widget.Toast.LENGTH_SHORT,
    ).show()
}
