package org.bindx.manager.ui.components.playground

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Audio Player Card reused from BindX Inspector (InspectorAudioPlayerCard).
 * Provides robust Android MediaPlayer audio playback, seeking, elapsed time,
 * and audio specs without buffer underruns or premature cutoff.
 *
 * Shared by TTS output and STT input (Playground clip, benchmark clip rows, benchmark results).
 * [caption] replaces the TTS wording; [pauseWhen] pauses playback (e.g. while the mic records, so the
 * clip is not picked up). Plays in the Manager only (USAGE_MEDIA, no audio-focus request), never in the runtime.
 */
@Composable
fun PlaygroundAudioPlayerCard(
    audioFile: File?,
    decodedWav: DecodedWav?,
    autoPlay: Boolean = false,
    modifier: Modifier = Modifier,
    caption: String? = null,
    pauseWhen: Boolean = false,
    /** Live synthesis is still playing. The control stops that track and does not start the file. */
    livePlaying: Boolean = false,
    onStopLive: () -> Unit = {},
) {
    var isPlaying by remember { mutableStateOf(false) }
    var currentPositionMs by remember { mutableIntStateOf(0) }
    var totalDurationMs by remember { mutableIntStateOf(0) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var isExpanded by remember { mutableStateOf(false) }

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
                if (autoPlay && !livePlaying) {
                    mp.start()
                    isPlaying = true
                }
            } catch (e: Exception) {
                Log.w("PlaygroundAudio", "Failed to init MediaPlayer: ${e.message}")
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

    LaunchedEffect(pauseWhen, mediaPlayer) {
        if (pauseWhen && isPlaying) {
            try {
                mediaPlayer?.pause()
            } catch (_: Exception) {}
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

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF16222A),
        border = BorderStroke(1.dp, Color(0xFF263C4A)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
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
                        .clickable(enabled = (audioFile != null && audioFile.exists() && !pauseWhen) || livePlaying) {
                            if (livePlaying) {
                                onStopLive()
                            } else {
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
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(
                        if (livePlaying) {
                            Icons.Default.Stop
                        } else if (isPlaying) {
                            Icons.Default.Pause
                        } else {
                            Icons.AutoMirrored.Filled.VolumeUp
                        },
                        contentDescription = if (livePlaying) {
                            "Stop"
                        } else if (isPlaying) {
                            "Pause"
                        } else {
                            "Listen"
                        },
                        tint = if (audioFile != null || livePlaying) Color(0xFF00E676) else Color.Gray,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (livePlaying) {
                            "Stop"
                        } else if (isPlaying) {
                            "Playing (${curSec}s)"
                        } else if (durationSeconds > 0) {
                            "Listen (${durationSeconds}s)"
                        } else {
                            "Listen"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF81C784),
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Text(
                    text = caption ?: if (isPlaying) "Synthesized Neural Speech" else "Speech Ready",
                    fontSize = 12.sp,
                    color = Color(0xFF90A4AE),
                    fontWeight = FontWeight.Medium,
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

            // Always-visible scrubber (progress + seek)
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
                    .padding(top = 2.dp),
            )

            // Technical Media Details
            AnimatedVisibility(visible = isExpanded) {
                Column(modifier = Modifier.padding(top = 4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val headerRate = remember(audioFile) { audioFile?.let { wavFileSampleRate(it) } }
                        val sampleRate = decodedWav?.sampleRate ?: headerRate
                        Text(
                            text = if (sampleRate != null) "$sizeText • ${sampleRate}Hz WAV" else "$sizeText • ${audioFile?.extension?.uppercase() ?: ""}",
                            fontSize = 11.sp,
                            color = Color(0xFF81C784),
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "%02d:%02d / %02d:%02d",
                                curSec / 60,
                                curSec % 60,
                                durationSeconds / 60,
                                durationSeconds % 60,
                            ),
                            fontSize = 11.sp,
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

/** Sample rate from a RIFF/WAVE header (bytes 24..27, little-endian), or null when the file is not a WAV. */
internal fun wavSampleRate(header: ByteArray): Int? {
    if (header.size < 28) return null
    if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF" || String(header, 8, 4, Charsets.US_ASCII) != "WAVE") return null
    return (header[24].toInt() and 0xFF) or ((header[25].toInt() and 0xFF) shl 8) or
        ((header[26].toInt() and 0xFF) shl 16) or ((header[27].toInt() and 0xFF) shl 24)
}

private fun wavFileSampleRate(file: File): Int? = try {
    val header = ByteArray(28)
    val read = file.inputStream().use { it.read(header) }
    if (read < 28) null else wavSampleRate(header)
} catch (_: Exception) {
    null
}
