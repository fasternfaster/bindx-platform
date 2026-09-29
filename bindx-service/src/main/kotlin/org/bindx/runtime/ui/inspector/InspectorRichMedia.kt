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
fun InspectorRichMediaContent(
    text: String,
    modality: String,
    baseTextColor: Color = Color(0xFFE8F5E9),
    bubbleId: String? = null,
    speakerLabel: String? = null,
    sessionId: String? = null,
    sessionHeader: String? = null,
    durationMs: Long = 0L,
    detailLines: List<String> = emptyList(),
) {
    val context = LocalContext.current

    fun tagContent(raw: CharSequence): androidx.compose.ui.text.AnnotatedString = if (!bubbleId.isNullOrBlank() && !speakerLabel.isNullOrBlank()) {
        ConversationalClipboardManager.tagBubbleText(
            bubbleId = bubbleId,
            speakerLabel = speakerLabel,
            sessionId = sessionId,
            sessionHeader = sessionHeader,
            text = raw,
        )
    } else if (raw is androidx.compose.ui.text.AnnotatedString) {
        raw
    } else {
        androidx.compose.ui.text.AnnotatedString(raw.toString())
    }

    if (text.isBlank()) {
        Text(
            text = "(No content recorded)",
            fontSize = 12.sp,
            color = Color.Gray,
        )
        return
    }

    // 1. Image Detection: Markdown image ![alt](data:image/... or file/url)
    val imageRegex = Regex("!\\[(.*?)\\]\\((.*?)\\)")
    val imageMatch = imageRegex.find(text)

    if (imageMatch != null) {
        val altText = imageMatch.groupValues[1]
        val imageUrl = imageMatch.groupValues[2]
        val textWithoutImage = text.replace(imageMatch.value, "").trim()

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (textWithoutImage.isNotBlank()) {
                Text(
                    text = tagContent(textWithoutImage),
                    fontSize = 12.sp,
                    color = baseTextColor,
                    lineHeight = 17.sp,
                )
            }

            // Decode image from Base64 or File
            var bitmap by remember(imageUrl) { mutableStateOf<Bitmap?>(null) }
            var imageSpecs by remember(imageUrl, durationMs) { mutableStateOf("") }
            val fullscreenHost = LocalInspectorFullscreenImageHost.current

            LaunchedEffect(imageUrl, durationMs) {
                if (imageUrl.startsWith("data:image/")) {
                    try {
                        val base64Content = imageUrl.substringAfter("base64,")
                        val bytes = android.util.Base64.decode(base64Content, android.util.Base64.DEFAULT)
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        bitmap = bmp
                        val sizeKb = (bytes.size / 1024).coerceAtLeast(1)
                        val durStr = if (durationMs > 0L) "⏱️ %.1fs • ".format(Locale.US, durationMs / 1000.0) else ""
                        imageSpecs = "${durStr}${bmp.width} × ${bmp.height} px PNG • $sizeKb KB"
                    } catch (_: Exception) {}
                } else {
                    try {
                        val file = File(imageUrl)
                        if (file.exists()) {
                            val bmp = BitmapFactory.decodeFile(file.absolutePath)
                            bitmap = bmp
                            val sizeKb = (file.length() / 1024).toInt().coerceAtLeast(1)
                            val durStr = if (durationMs > 0L) "⏱️ %.1fs • ".format(Locale.US, durationMs / 1000.0) else ""
                            imageSpecs = "${durStr}${bmp.width} × ${bmp.height} px PNG • $sizeKb KB"
                        }
                    } catch (_: Exception) {}
                }
            }

            fun openFullscreen() {
                val bmp = bitmap ?: return
                fullscreenHost?.show(bmp, altText, imageSpecs)
            }

            var detailsExpanded by remember(imageUrl) { mutableStateOf(false) }
            DisableSelection {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF1B232D),
                    border = BorderStroke(1.dp, Color(0xFF2C3949)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(240.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF151B22))
                                .clickable(enabled = bitmap != null) { openFullscreen() },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap!!.asImageBitmap(),
                                    contentDescription = altText.ifBlank { "Generated Image" },
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Fit,
                                )
                            } else {
                                Text("preview", fontSize = 12.sp, color = Color(0xFF90A4AE))
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f, fill = false),
                            ) {
                                Icon(
                                    Icons.Default.Image,
                                    contentDescription = null,
                                    tint = Color(0xFF80D8FF),
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = imageSpecs.ifBlank { "Image Attachment (${altText.ifBlank { "Generated" }})" },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFFB0BEC5),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (detailLines.isNotEmpty()) {
                                    IconButton(
                                        onClick = { detailsExpanded = !detailsExpanded },
                                        modifier = Modifier.size(26.dp),
                                    ) {
                                        Icon(
                                            if (detailsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            contentDescription = "Image details",
                                            tint = Color(0xFFCE93D8),
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                }
                                if (bitmap != null) {
                                    IconButton(
                                        onClick = { openFullscreen() },
                                        modifier = Modifier.size(26.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Visibility,
                                            contentDescription = "View Fullscreen",
                                            tint = Color(0xFF80D8FF),
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }

                                    IconButton(
                                        onClick = { copyInspectorBitmapToClipboard(context, bitmap!!) },
                                        modifier = Modifier.size(26.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.ContentCopy,
                                            contentDescription = "Copy Image",
                                            tint = Color(0xFFB0BEC5),
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }

                                    IconButton(
                                        onClick = { saveInspectorBitmapToGallery(context, bitmap!!, altText) },
                                        modifier = Modifier.size(26.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Download,
                                            contentDescription = "Save to Gallery",
                                            tint = Color(0xFF00E676),
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                }
                            }
                        }
                        AnimatedVisibility(visible = detailsExpanded && detailLines.isNotEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    "Image settings",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFCE93D8),
                                )
                                for (line in detailLines) {
                                    Text(line, fontSize = 11.sp, color = Color(0xFFB0BEC5))
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }

    // 2. Audio Detection: Modality contains TTS, STT, or AUDIO, or text has audio URI
    val isAudio = modality.contains("TTS", ignoreCase = true) ||
        modality.contains("STT", ignoreCase = true) ||
        modality.contains("AUDIO", ignoreCase = true) ||
        text.contains("data:audio/") ||
        text.endsWith(".wav") || text.endsWith(".mp3") || text.endsWith(".pcm")

    if (isAudio) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val displayText = if (text.startsWith("data:audio/")) "(Synthesized audio payload)" else text
            if (displayText.isNotBlank() && !displayText.startsWith("data:audio/")) {
                Text(
                    text = tagContent(displayText),
                    fontSize = 12.sp,
                    color = baseTextColor,
                    lineHeight = 17.sp,
                )
            }
            DisableSelection {
                InspectorAudioPlayerCard(modality = modality, audioText = text)
            }
        }
        return
    }

    // Default: Plain text with clean formatting
    Text(
        text = tagContent(text),
        fontSize = 12.sp,
        color = baseTextColor,
        lineHeight = 17.sp,
    )
}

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

@Composable
fun InspectorVoiceDetailsDropdown(
    title: String,
    lines: List<String>,
    initiallyExpanded: Boolean = false,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = Color(0xFF141C22),
        border = BorderStroke(1.dp, Color(0xFF263644)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expanded = !expanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(title, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF90CAF9))
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = Color(0xFF78909C),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            AnimatedVisibility(visible = expanded) {
                SelectionContainer {
                    Column(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        lines.filter { it.isNotBlank() }.forEach { line ->
                            Text(
                                text = line,
                                fontSize = 10.sp,
                                color = Color(0xFFB0BEC5),
                                lineHeight = 14.sp,
                                softWrap = true,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Voice-on details: always expanded, full text, no extra tap. */
@Composable
fun InspectorVoiceDetailsPanel(
    title: String,
    lines: List<String>,
    accent: Color = Color(0xFF90CAF9),
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = Color(0xFF141C22),
        border = BorderStroke(1.dp, Color(0xFF263644)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            DisableSelection {
                Text(title, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = accent)
            }
            SelectionContainer {
                Column(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    lines.filter { it.isNotBlank() }.forEach { line ->
                        Text(
                            text = line,
                            fontSize = 10.sp,
                            color = Color(0xFFB0BEC5),
                            lineHeight = 14.sp,
                            softWrap = true,
                        )
                    }
                }
            }
        }
    }
}

/**
 * SPOKE-07.8: Activity-hosted fullscreen image overlay for Inspector.
 * Dialog windows do not receive real navigationBars insets on targetSdk 35;
 * host via [LocalInspectorFullscreenImageHost] at HubDashboard root instead.
 */
data class InspectorFullscreenImageRequest(
    val bitmap: Bitmap,
    val alt: String,
    val specs: String,
)

class InspectorFullscreenImageHostState {
    var request by mutableStateOf<InspectorFullscreenImageRequest?>(null)
        private set

    fun show(bitmap: Bitmap, alt: String, specs: String) {
        request = InspectorFullscreenImageRequest(bitmap = bitmap, alt = alt, specs = specs)
    }

    fun dismiss() {
        request = null
    }
}

val LocalInspectorFullscreenImageHost =
    staticCompositionLocalOf<InspectorFullscreenImageHostState?> { null }

@Composable
fun InspectorFullscreenImageViewer(
    bitmap: Bitmap,
    alt: String,
    specs: String,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onCopy: () -> Unit,
) {
    BackHandler(onBack = onDismiss)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xF00A0E14))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = alt.ifBlank { "Inspector Image" },
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 72.dp),
            contentScale = ContentScale.Fit,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Color(0xCC111827))
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = alt.ifBlank { "Generated Diffusion Image" },
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close",
                    tint = Color.White,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color(0xEE111827))
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (specs.isNotBlank()) {
                Text(
                    text = specs,
                    color = Color(0xFF90A4AE),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onSave,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0288D1)),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save to Gallery", fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onCopy,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    border = BorderStroke(1.dp, Color(0xFF455A64)),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy Image", fontSize = 13.sp)
                }
            }
        }
    }
}

fun saveInspectorBitmapToGallery(context: Context, bitmap: Bitmap, namePrefix: String = "bindx_inspector"): Boolean {
    return try {
        val filename = "${namePrefix}_${System.currentTimeMillis()}.png"
        val contentValues = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/BindX")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues) ?: return false
        resolver.openOutputStream(uri)?.use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            contentValues.clear()
            contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, contentValues, null, null)
        }
        Toast.makeText(context, "Saved to Pictures/BindX", Toast.LENGTH_SHORT).show()
        true
    } catch (e: Exception) {
        Toast.makeText(context, "Failed to save: ${e.message}", Toast.LENGTH_SHORT).show()
        false
    }
}

fun copyInspectorBitmapToClipboard(context: Context, bitmap: Bitmap): Boolean = try {
    val cachePath = File(context.cacheDir, "images").apply { mkdirs() }
    val file = File(cachePath, "clipboard_image.png")
    FileOutputStream(file).use { out ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    }
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file,
    )
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newUri(context.contentResolver, "Generated Image", uri)
    clipboard.setPrimaryClip(clip)
    Toast.makeText(context, "Image copied to clipboard", Toast.LENGTH_SHORT).show()
    true
} catch (e: Exception) {
    Toast.makeText(context, "Failed to copy: ${e.message}", Toast.LENGTH_SHORT).show()
    false
}
