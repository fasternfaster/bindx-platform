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
    onOpenManager: () -> Unit,
    onRescan: () -> Unit,
) {
    val downloadingStarterModels = remember { mutableStateMapOf<String, Boolean>() }
    val completedStarterModels = remember { mutableStateMapOf<String, Boolean>() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Bolt, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(22.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Curated Starter Pack (<500MB)", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Verified models under 500MB designed for on-device inference without cloud access:",
                    fontSize = 12.sp,
                    color = Color(0xFFB0BEC5),
                )

                val starterList = listOf(
                    Triple("Qwen 2.5 0.5B Instruct", "398 MB • Text LLM", "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf"),
                    Triple("BK-SDM-Tiny LCM", "320 MB • Text-to-Image", "https://huggingface.co/nota-ai/bk-sdm-tiny-lcm/resolve/main/unet/diffusion_pytorch_model.safetensors"),
                    Triple("Whisper Tiny STT", "75 MB • Speech Recognition", "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin"),
                    Triple("Piper Voice en_US", "35 MB • Neural TTS", "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx"),
                )

                starterList.forEach { (name, desc, url) ->
                    val isAlreadyInstalled = models.any { m ->
                        val key = when {
                            name.contains("Qwen", ignoreCase = true) -> "qwen"
                            name.contains("BK-SDM", ignoreCase = true) -> "bk-sdm"
                            name.contains("Whisper", ignoreCase = true) -> "whisper"
                            name.contains("Piper", ignoreCase = true) -> "piper"
                            else -> name
                        }
                        m.displayName.contains(key, ignoreCase = true) || m.modelId.contains(key, ignoreCase = true)
                    } || (completedStarterModels[name] == true)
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
                                        downloadingStarterModels[name] = true
                                        coroutineScope.launch {
                                            try {
                                                val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as? android.app.DownloadManager
                                                if (dm != null) {
                                                    val req = android.app.DownloadManager.Request(Uri.parse(url))
                                                        .setTitle(name)
                                                        .setDescription("Downloading $desc")
                                                        .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                                                        .setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, url.substringAfterLast("/"))
                                                    dm.enqueue(req)
                                                } else {
                                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    }
                                                    app.startActivity(intent)
                                                }
                                            } catch (_: Exception) {
                                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                                app.startActivity(intent)
                                            }
                                            delay(2500)
                                            downloadingStarterModels[name] = false
                                            completedStarterModels[name] = true
                                            onRescan()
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
            if (isManagerInstalled) {
                Button(
                    onClick = {
                        onDismiss()
                        onOpenManager()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676), contentColor = Color.Black),
                ) {
                    Text("Open BindX Manager", fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676), contentColor = Color.Black),
                ) {
                    Text("Done", fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            if (isManagerInstalled) {
                TextButton(onClick = onDismiss) {
                    Text("Close", color = Color.Gray)
                }
            }
        },
        containerColor = Color(0xFF1E1E1E),
    )
}
