package org.bindx.runtime.ui.inspector

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
fun InspectorAudioPlayerCard(
    modality: String,
    audioText: String,
) {
    val context = LocalContext.current
    val audioFile = remember(audioText) { resolveAudioFile(audioText, context) }

    var isPlaying by remember { mutableStateOf(false) }
    var currentPositionMs by remember { mutableIntStateOf(0) }
    var totalDurationMs by remember { mutableIntStateOf(0) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(audioFile) {
        if (audioFile != null && audioFile.exists()) {
            try {
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .build(),
                    )
                    setDataSource(audioFile.absolutePath)
                    prepare()
                    totalDurationMs = duration.coerceAtLeast(1000)
                    setOnCompletionListener {
                        isPlaying = false
                        currentPositionMs = 0
                    }
                    setOnErrorListener { _, _, _ ->
                        isPlaying = false
                        true
                    }
                }
                mediaPlayer = mp
            } catch (e: Exception) {
                Log.w("InspectorAudio", "Failed to init MediaPlayer: ${e.message}")
            }
        }
        onDispose {
            try {
                mediaPlayer?.stop()
                mediaPlayer?.release()
            } catch (_: Exception) {}
            mediaPlayer = null
            isPlaying = false
        }
    }

    LaunchedEffect(isPlaying, mediaPlayer) {
        while (isPlaying && mediaPlayer != null) {
            try {
                currentPositionMs = mediaPlayer?.currentPosition ?: 0
            } catch (_: Exception) {}
            delay(100)
        }
    }

    val maxDuration = if (totalDurationMs > 0) totalDurationMs.toFloat() else 1000f
    val fileSizeBytes = audioFile?.length() ?: 0L
    val sizeText = if (fileSizeBytes > 0) "${fileSizeBytes / 1024} KB" else "On-Device"
    val durationSeconds = (totalDurationMs / 1000).coerceAtLeast(1)
    val curSec = currentPositionMs / 1000

    var isExpanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFF16222A),
        border = BorderStroke(1.dp, Color(0xFF263C4A)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            // Compact Single-Line Player Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Sleek Listen / Playing Pill Button
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isPlaying) Color(0xFF1B3828) else Color(0xFF1F352B))
                        .clickable {
                            val mp = mediaPlayer
                            if (mp != null) {
                                if (isPlaying) {
                                    mp.pause()
                                    isPlaying = false
                                } else {
                                    mp.start()
                                    isPlaying = true
                                }
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Icon(
                        if (isPlaying) Icons.Default.Pause else Icons.Default.VolumeUp,
                        contentDescription = if (isPlaying) "Pause" else "Listen",
                        tint = if (audioFile != null) Color(0xFF00E676) else Color.Gray,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (isPlaying) {
                            "Playing (${curSec}s)"
                        } else if (durationSeconds > 0) {
                            "Listen (${durationSeconds}s)"
                        } else {
                            "Listen"
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF81C784),
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Text(
                    text = if (modality.contains("TTS", ignoreCase = true)) "Audio" else "Audio",
                    fontSize = 11.sp,
                    color = Color(0xFF78909C),
                    modifier = Modifier.weight(1f),
                )

                // Downward chevron to expand media details
                IconButton(
                    onClick = { isExpanded = !isExpanded },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = "Media Details",
                        tint = Color(0xFF90A4AE),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Always-visible scrubber (progress + seek); expand keeps technical details only
            Slider(
                value = currentPositionMs.toFloat().coerceIn(0f, maxDuration),
                onValueChange = { newPos ->
                    currentPositionMs = newPos.toInt()
                    try {
                        mediaPlayer?.seekTo(newPos.toInt())
                    } catch (_: Exception) {}
                },
                enabled = mediaPlayer != null && totalDurationMs > 0,
                valueRange = 0f..maxDuration,
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFF00E676),
                    activeTrackColor = Color(0xFF00E676),
                    inactiveTrackColor = Color(0xFF2C3E50),
                    disabledThumbColor = Color(0xFF546E7A),
                    disabledActiveTrackColor = Color(0xFF37474F),
                    disabledInactiveTrackColor = Color(0xFF2C3E50),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .padding(top = 4.dp),
            )

            // Expandable Technical Media Details
            AnimatedVisibility(visible = isExpanded) {
                Column(modifier = Modifier.padding(top = 4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "$sizeText - 16kHz WAV",
                            fontSize = 10.sp,
                            color = Color(0xFF81C784),
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = String.format(Locale.US, "%02d:%02d / %02d:%02d", curSec / 60, curSec % 60, durationSeconds / 60, durationSeconds % 60),
                            fontSize = 10.sp,
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

internal fun resolveAudioFile(text: String, context: Context): File? {
    val marker = "file:"
    val at = text.indexOf(marker, ignoreCase = true)
    if (at >= 0) {
        var startIdx = at + marker.length
        while (startIdx < text.length && text[startIdx].isWhitespace()) startIdx++
        var endIdx = startIdx
        while (endIdx < text.length) {
            val c = text[endIdx]
            if (c == ']' || c == ',') break
            endIdx++
        }
        val raw = text.substring(startIdx, endIdx).trim()
        if (raw.isNotEmpty()) {
            val abs = File(raw)
            if (abs.isAbsolute && abs.exists()) return abs
            val byNameTts = File(File(context.cacheDir, "tts_audio"), File(raw).name)
            if (byNameTts.exists()) return byNameTts
            val byNameStt = File(File(context.cacheDir, "stt_audio"), File(raw).name)
            if (byNameStt.exists()) return byNameStt
            // Streaming STT retention writes under filesDir/stt_audio (not cacheDir).
            val byNameSttFiles = File(File(context.filesDir, "stt_audio"), File(raw).name)
            if (byNameSttFiles.exists()) return byNameSttFiles
            val byNameTtsFiles = File(File(context.filesDir, "tts_audio"), File(raw).name)
            if (byNameTtsFiles.exists()) return byNameTtsFiles
            val direct = File(raw)
            if (direct.exists()) return direct
        }
    }
    if (text.startsWith("/") || text.trim().endsWith(".wav", ignoreCase = true)) {
        val candidate = File(text.trim().substringBefore("]").trim())
        if (candidate.exists()) return candidate
    }
    if (text.contains("data:audio/")) {
        try {
            val base64Data = text.substringAfter("base64,").trim()
            val bytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
            val temp = File.createTempFile("inspector_audio_", ".wav", context.cacheDir)
            temp.writeBytes(bytes)
            return temp
        } catch (_: Exception) {}
    }
    try {
        for (root in listOf(context.cacheDir, context.filesDir)) {
            for (subdir in listOf("tts_audio", "stt_audio")) {
                val dir = File(root, subdir)
                if (dir.exists()) {
                    val latest = dir.listFiles()?.filter { it.extension.equals("wav", true) }?.maxByOrNull { it.lastModified() }
                    if (latest != null) return latest
                }
            }
        }
    } catch (_: Exception) {}
    return null
}

internal fun resolveAudioFiles(hints: List<String>, context: Context): List<File> {
    val files = mutableListOf<File>()
    for (hint in hints) {
        val f = resolveAudioFile(hint, context)
        if (f != null && f.exists() && files.none { it.absolutePath == f.absolutePath }) {
            files.add(f)
        }
    }
    return files
}

private enum class SpeakUiState { Idle, Playing, Paused }

/**
 * Chat-app style speaker controls: VolumeUp / Pause / Play + Replay restart.
 * Plays one or more WAV chunks in order (collapsed TTS sentence stream).
 */
@Composable
fun InspectorSpeakBar(
    audioHints: List<String>,
    accent: Color = Color(0xFF29B6F6),
    idleTint: Color = Color(0xFF9E9E9E),
) {
    val context = LocalContext.current
    val files = remember(audioHints) { resolveAudioFiles(audioHints, context) }
    var uiState by remember(files) { mutableStateOf(SpeakUiState.Idle) }
    var chunkIndex by remember(files) { mutableIntStateOf(0) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    fun releasePlayer() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {}
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
    }

    fun startChunk(index: Int) {
        if (files.isEmpty()) return
        releasePlayer()
        val safe = index.coerceIn(0, files.lastIndex)
        chunkIndex = safe
        try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build(),
            )
            mp.setDataSource(files[safe].absolutePath)
            mp.setOnCompletionListener {
                val next = chunkIndex + 1
                if (next <= files.lastIndex) {
                    startChunk(next)
                } else {
                    uiState = SpeakUiState.Idle
                    chunkIndex = 0
                    releasePlayer()
                }
            }
            mp.setOnErrorListener { _, _, _ ->
                uiState = SpeakUiState.Idle
                true
            }
            mp.prepare()
            mp.start()
            mediaPlayer = mp
            uiState = SpeakUiState.Playing
        } catch (e: Exception) {
            Log.w("InspectorAudio", "SpeakBar play failed: ${e.message}")
            uiState = SpeakUiState.Idle
        }
    }

    DisposableEffect(files) {
        onDispose { releasePlayer() }
    }

    val activeTint = if (uiState != SpeakUiState.Idle) accent else idleTint
    DisableSelection {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clickable(enabled = files.isNotEmpty()) {
                        when (uiState) {
                            SpeakUiState.Playing -> {
                                try {
                                    mediaPlayer?.pause()
                                } catch (_: Exception) {}
                                uiState = SpeakUiState.Paused
                            }

                            SpeakUiState.Paused -> {
                                try {
                                    mediaPlayer?.start()
                                } catch (_: Exception) {}
                                uiState = SpeakUiState.Playing
                            }

                            SpeakUiState.Idle -> startChunk(0)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = when (uiState) {
                        SpeakUiState.Playing -> Icons.Default.Pause
                        SpeakUiState.Paused -> Icons.Default.PlayArrow
                        SpeakUiState.Idle -> Icons.Default.VolumeUp
                    },
                    contentDescription = when (uiState) {
                        SpeakUiState.Playing -> "Pause"
                        SpeakUiState.Paused -> "Resume"
                        SpeakUiState.Idle -> "Play"
                    },
                    tint = if (files.isEmpty()) Color.Gray else activeTint,
                    modifier = Modifier.size(16.dp),
                )
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clickable(enabled = files.isNotEmpty()) { startChunk(0) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Replay,
                    contentDescription = "Restart from beginning",
                    tint = if (files.isEmpty()) Color.Gray else activeTint,
                    modifier = Modifier.size(16.dp),
                )
            }
            if (files.isEmpty() && audioHints.isNotEmpty()) {
                Text("Audio expired", fontSize = 10.sp, color = Color(0xFF78909C))
            } else if (files.size > 1 && uiState != SpeakUiState.Idle) {
                Text("${chunkIndex + 1}/${files.size}", fontSize = 10.sp, color = Color(0xFF78909C))
            }
        }
    }
}
