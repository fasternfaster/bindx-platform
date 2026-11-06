package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.WorkInfo
import org.bindx.manager.downloader.ModelDownloadWorker

@Composable
fun ActiveDownloadsCard(
    activeDownloads: List<WorkInfo>,
    failedDownloads: List<WorkInfo> = emptyList(),
    onDismissFailed: ((WorkInfo) -> Unit)? = null,
) {
    if (activeDownloads.isEmpty() && failedDownloads.isEmpty()) return
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF162534)),
        border = BorderStroke(1.dp, if (activeDownloads.isNotEmpty()) Color(0xFF00B0FF) else Color(0xFFFF5252)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            if (activeDownloads.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = Color(0xFF00B0FF),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "Active Downloads (${activeDownloads.size})",
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        fontSize = 14.sp,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                activeDownloads.forEach { workInfo ->
                    val progress = workInfo.progress.getInt(ModelDownloadWorker.KEY_PROGRESS, 0)
                    val modelTag = workInfo.tags.firstOrNull { it != "model_download" && !it.startsWith("com.") && !it.contains(":") } ?: "Model"
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(modelTag, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium)
                            Text(
                                if (progress > 0) "$progress%" else "Starting...",
                                fontSize = 11.sp,
                                color = Color(0xFF00B0FF),
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { if (progress > 0) progress / 100f else 0.05f },
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                            color = Color(0xFF00B0FF),
                            trackColor = Color(0xFF333333),
                        )
                    }
                }
            }

            if (failedDownloads.isNotEmpty()) {
                if (activeDownloads.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Failed Downloads (${failedDownloads.size})",
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFF5252),
                        fontSize = 13.sp,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                failedDownloads.forEach { workInfo ->
                    val modelTag = workInfo.tags.firstOrNull { it != "model_download" && !it.startsWith("com.") && !it.contains(":") } ?: "Model"
                    val errorMsg = workInfo.outputData.getString(ModelDownloadWorker.KEY_ERROR_MESSAGE) ?: "Download failed"
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(modelTag, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium)
                            Text(errorMsg, fontSize = 11.sp, color = Color(0xFFFF8A80))
                        }
                        if (onDismissFailed != null) {
                            TextButton(onClick = { onDismissFailed(workInfo) }) {
                                Text("Dismiss", color = Color.LightGray, fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
