package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.WorkInfo
import org.bindx.manager.data.db.DownloadFailure
import org.bindx.manager.downloader.ModelDownloadWorker
import org.bindx.manager.downloader.PausedDownload
import org.bindx.manager.downloader.downloadFraction
import org.bindx.manager.downloader.downloadStatusLine
import org.bindx.manager.downloader.preferDownloadTotal

@Composable
fun ActiveDownloadsCard(
    activeDownloads: List<WorkInfo>,
    pausedDownloads: List<PausedDownload> = emptyList(),
    failedDownloads: List<DownloadFailure> = emptyList(),
    labelFor: (String) -> String = { it },
    onDismissFailed: ((DownloadFailure) -> Unit)? = null,
    onStopDownload: ((modelId: String, pause: Boolean) -> Unit)? = null,
    onResumeDownload: ((modelId: String) -> Unit)? = null,
    onOpenModel: ((modelId: String) -> Unit)? = null,
    knownTotalFor: (String) -> Long = { 0L },
) {
    val activeIds = activeDownloads.mapNotNull { modelIdOf(it) }.toSet()
    val pausedVisible = pausedDownloads.filter { it.modelId !in activeIds }
    if (activeDownloads.isEmpty() && failedDownloads.isEmpty() && pausedVisible.isEmpty()) return
    var stoppingId by remember { mutableStateOf<String?>(null) }
    var inspectedFailure by remember { mutableStateOf<DownloadFailure?>(null) }
    val borderColor = when {
        activeDownloads.isNotEmpty() -> Color(0xFF00B0FF)
        pausedVisible.isNotEmpty() -> Color(0xFFFFB74D)
        else -> Color(0xFFFF5252)
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF162534)),
        border = BorderStroke(1.dp, borderColor),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            activeDownloads.forEach { workInfo ->
                val modelId = modelIdOf(workInfo) ?: return@forEach
                val progress = workInfo.progress.getInt(ModelDownloadWorker.KEY_PROGRESS, 0)
                val reportedTotal = workInfo.progress.getLong(ModelDownloadWorker.KEY_TOTAL, 0L)
                val bytes = workInfo.progress.getLong(ModelDownloadWorker.KEY_BYTES, 0L)
                val rate = workInfo.progress.getLong(ModelDownloadWorker.KEY_RATE, 0L).toDouble()
                val total = preferDownloadTotal(reportedTotal, knownTotalFor(modelId))
                DownloadStatusLine(
                    name = labelFor(modelId),
                    status = downloadStatusLine(
                        paused = false,
                        percent = progress,
                        downloadedBytes = bytes,
                        totalBytes = total,
                        bytesPerSecond = rate,
                    ),
                    percent = progress,
                    downloadedBytes = bytes,
                    totalBytes = total,
                    paused = false,
                    onOpen = { onOpenModel?.invoke(modelId) },
                    onResume = null,
                    onCancel = if (onStopDownload != null) {
                        { stoppingId = modelId }
                    } else {
                        null
                    },
                )
            }
            pausedVisible.forEach { item ->
                DownloadStatusLine(
                    name = item.name,
                    status = downloadStatusLine(
                        paused = true,
                        percent = item.percent,
                        downloadedBytes = item.downloadedBytes,
                        totalBytes = preferDownloadTotal(item.totalBytes, knownTotalFor(item.modelId)),
                    ),
                    percent = item.percent,
                    downloadedBytes = item.downloadedBytes,
                    totalBytes = preferDownloadTotal(item.totalBytes, knownTotalFor(item.modelId)),
                    paused = true,
                    onOpen = { onOpenModel?.invoke(item.modelId) },
                    onResume = if (onResumeDownload != null) {
                        { onResumeDownload(item.modelId) }
                    } else {
                        null
                    },
                    onCancel = if (onStopDownload != null) {
                        { onStopDownload(item.modelId, false) }
                    } else {
                        null
                    },
                )
            }
            failedDownloads.forEach { failure ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { inspectedFailure = failure },
                    ) {
                        Text(
                            failure.displayName,
                            fontSize = 12.sp,
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            failure.message,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = Color(0xFFFF8A80),
                        )
                    }
                    if (onDismissFailed != null) {
                        TextButton(
                            onClick = { onDismissFailed(failure) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("Dismiss", color = Color.LightGray, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
    val stopId = stoppingId
    if (stopId != null && onStopDownload != null) {
        DownloadStopDialog(
            onPause = {
                stoppingId = null
                onStopDownload(stopId, true)
            },
            onCancel = {
                stoppingId = null
                onStopDownload(stopId, false)
            },
            onDismiss = { stoppingId = null },
        )
    }
    val failureDetail = inspectedFailure
    if (failureDetail != null) {
        val clipboard = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { inspectedFailure = null },
            containerColor = Color(0xFF151E29),
            titleContentColor = Color.White,
            textContentColor = Color(0xFFFFCDD2),
            title = {
                Text(
                    text = "${failureDetail.displayName} - Download Error",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                )
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(
                            text = failureDetail.message,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString("${failureDetail.displayName}: ${failureDetail.message}"))
                    },
                ) {
                    Text("Copy", color = Color(0xFF4FC3F7))
                }
            },
            confirmButton = {
                TextButton(onClick = { inspectedFailure = null }) {
                    Text("Close", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
        )
    }
}

@Composable
private fun DownloadStatusLine(
    name: String,
    status: String,
    percent: Int,
    downloadedBytes: Long,
    totalBytes: Long,
    paused: Boolean,
    onOpen: () -> Unit,
    onResume: (() -> Unit)?,
    onCancel: (() -> Unit)?,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = name,
                fontSize = 12.sp,
                color = Color.White,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clickable(onClick = onOpen),
            )
            if (paused && onResume != null) {
                StatusActionButton("Resume", Color(0xFF00E676), Color.Black, onResume)
            }
            if (onCancel != null) {
                StatusActionButton("Cancel", Color(0xFFFF5252), Color.White, onCancel)
            }
        }
        Text(
            text = status,
            fontSize = 12.sp,
            color = Color(0xFFECEFF1),
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
        )
        LinearProgressIndicator(
            progress = { downloadFraction(downloadedBytes, totalBytes, percent, paused) },
            modifier = Modifier.fillMaxWidth().height(3.dp),
            color = DownloadProgressGreen,
            trackColor = Color(0xFF333333),
        )
    }
}

@Composable
private fun StatusActionButton(
    label: String,
    container: Color,
    content: Color,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.height(26.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content),
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

internal val DownloadProgressGreen = Color(0xFF00E676)

private fun modelIdOf(work: WorkInfo): String? = work.tags.firstOrNull { it != "model_download" && !it.startsWith("com.") && !it.contains(":") }
