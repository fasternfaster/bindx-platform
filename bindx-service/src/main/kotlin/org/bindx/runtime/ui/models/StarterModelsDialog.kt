package org.bindx.runtime.ui.models

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.LocalModelEntity

@Composable
fun StarterModelsDialog(
    app: BindXApplication,
    models: List<LocalModelEntity>,
    isManagerInstalled: Boolean,
    coroutineScope: CoroutineScope,
    onDismiss: () -> Unit,
    onDownloadModel: (modelId: String?, modality: String?) -> Unit,
    onShowMissingManager: () -> Unit,
    onRescan: () -> Unit,
) {
    val downloadingStarterModels = remember { mutableStateMapOf<String, Boolean>() }
    val completedStarterModels = remember { mutableStateMapOf<String, Boolean>() }
    // Starter list from assets JSON; a malformed file shows its error in the dialog instead of a list.
    val pack = remember { runCatching { StarterModels.load(app) } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Bolt, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(22.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(pack.getOrNull()?.title ?: "Starter Pack", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val loaded = pack.getOrElse { err ->
                    Text("Starter list error: ${err.message}", fontSize = 12.sp, color = Color(0xFFFF5252))
                    null
                }
                if (loaded != null) {
                    Text(loaded.intro, fontSize = 12.sp, color = Color(0xFFB0BEC5))
                }
                val localIdsAndNames = models.map { it.modelId to it.displayName }
                loaded?.models.orEmpty().forEach { entry ->
                    val name = entry.name
                    val desc = entry.summary
                    val url = entry.downloadUrl
                    val isAlreadyInstalled = StarterModels.isInstalled(entry, localIdsAndNames) || (completedStarterModels[name] == true)
                    val isDownloading = downloadingStarterModels[name] == true

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF262626),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(name, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.White)
                                Text(desc, fontSize = 11.sp, color = Color(0xFF81C784))
                            }
                            if (isAlreadyInstalled) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color(0xFF1B3828),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.Default.CheckCircle,
                                            contentDescription = "Installed",
                                            tint = Color(0xFF00E676),
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Ready",
                                            color = Color(0xFF81C784),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            } else if (isDownloading) {
                                Box(
                                    modifier = Modifier.size(32.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = Color(0xFF00E676),
                                    )
                                }
                            } else {
                                IconButton(
                                    onClick = {
                                        if (isManagerInstalled) {
                                            onDismiss()
                                            onDownloadModel(entry.id.ifBlank { entry.matchKey }, null)
                                        } else {
                                            onShowMissingManager()
                                        }
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Download,
                                        contentDescription = "Download",
                                        tint = Color(0xFF00E676),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onDismiss()
                    if (isManagerInstalled) {
                        onDownloadModel(null, null)
                    } else {
                        onShowMissingManager()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676), contentColor = Color.Black),
            ) {
                Text(if (isManagerInstalled) "Open BindX Manager" else "Get Model Manager", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = Color.Gray)
            }
        },
        containerColor = Color(0xFF1E1E1E),
    )
}
