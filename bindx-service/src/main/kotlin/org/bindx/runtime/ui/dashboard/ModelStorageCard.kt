package org.bindx.runtime.ui.dashboard

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import org.bindx.runtime.data.db.LocalModelEntity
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
): Long {
    val modelsSum = models.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    return if (models.isEmpty()) scannedTotalBytes.coerceAtLeast(0L) else maxOf(scannedTotalBytes, modelsSum)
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
): String {
    val inFolder = models.filter { SafModelLoader.isModelInFolder(it.fileUriString, folderUri) }
    val count = inFolder.size
    val unit = if (count == 1) "model" else "models"
    val folderBytes = inFolder.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    return if (count > 0 && folderBytes > 0L) {
        "$count $unit found (${formatModelStorageBytes(folderBytes)}) • Tap to browse"
    } else {
        "$count $unit found • Tap to browse"
    }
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
) {
    val context = LocalContext.current
    // Collapse display-label twins even if prefs still temporarily hold aliases.
    val foldersToShow = remember(configuredFolderUris) {
        SafModelLoader.dedupeByDisplayLabel(configuredFolderUris)
    }
    val totalActiveFolders = foldersToShow.size
    val effectiveTotalBytes = remember(models, configuredFolderUris, totalStorageBytes) {
        totalStorageBytes ?: resolveTotalModelStorageBytes(
            models = models,
            scannedTotalBytes = SafModelLoader.getScannedFolderTotalBytes(context),
        )
    }
    val totalSummaryText = remember(effectiveTotalBytes, models.size) {
        formatTotalModelStorageSummary(effectiveTotalBytes, models.size)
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
                    val folderSummary = formatFolderModelSummary(models, uriStr)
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
