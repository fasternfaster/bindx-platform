package org.bindx.manager.ui.components.playground

import org.bindx.client.ui.playground.DecodedWav
import org.bindx.client.ui.playground.PlaygroundAudioPlayerCard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShortText
import androidx.compose.material.icons.filled.AutoMode
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.audio.AudioWaveformVisualizer
import org.bindx.runtime.common.ui.chat.SnippetCapture
import org.bindx.runtime.common.ui.chat.SnippetCaptureText
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

// STT playground UI (split from SttPlaygroundHarness.kt, Sprint 26).

@Composable
internal fun SttPlaygroundState.SttPlaygroundSections(modifier: Modifier) {
    val scrollState = rememberScrollState()
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScrollWithIndicator(scrollState)
            .padding(end = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ── Input Mode Selector Bar ──
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFF1E242B),
            border = BorderStroke(1.dp, Color(0xFF2C3948)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SttInputMode.entries.forEach { mode ->
                    val isSelected = inputMode == mode
                    val isDimmedStream = mode == SttInputMode.STREAM && !isStreamingStt
                    val tabBg = when {
                        isSelected && isDimmedStream -> Color(0xFF2C3948)
                        isSelected -> Color(0xFF00E676)
                        else -> Color.Transparent
                    }
                    val iconTint = when {
                        isDimmedStream && isSelected -> Color(0xFFAAAAAA)
                        isDimmedStream -> Color(0xFF666666)
                        isSelected -> Color.Black
                        else -> Color(0xFFAAAAAA)
                    }
                    val textColor = when {
                        isDimmedStream && isSelected -> Color(0xFFAAAAAA)
                        isDimmedStream -> Color(0xFF666666)
                        isSelected -> Color.Black
                        else -> Color.White
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = tabBg,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                stopAll()
                                inputMode = mode
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = mode.icon,
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = mode.label,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = textColor,
                            )
                        }
                    }
                }
            }
        }

        // Permission Warning Banner if missing
        if (!hasMicPermission && inputMode != SttInputMode.FILE) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2D1B1B)),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.MicOff,
                            contentDescription = null,
                            tint = Color(0xFFEF4444),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Microphone access is required to record voice audio.",
                            color = Color(0xFFFFCDD2),
                            fontSize = 11.sp,
                        )
                    }
                    Button(
                        onClick = { requestMicPermission() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("Grant", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // ── Active Mode Controls ──
        when (inputMode) {
            SttInputMode.SNIPPET -> {
                // The STT Playground's snippet capture card (bindx-common); its graph is the shared LiveWaveform.
                val platformRecognizer = selectedModel.id == "platform-speech-recognizer"
                SnippetCapture(
                    isRecording = isRecording,
                    rmsLevel = liveRmsLevel,
                    elapsedSec = recordingDurationSec,
                    maxSec = 30,
                    onToggle = {
                        if (isRecording) {
                            stopSnippetRecording()
                        } else {
                            startSnippetRecording()
                        }
                    },
                    title = if (platformRecognizer) "Platform Voice Recognizer" else SnippetCaptureText.TITLE,
                    modifier = Modifier.fillMaxWidth(),
                    headerTrailing = {
                        if (!platformRecognizer) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "Auto-transcribe",
                                    color = Color(0xFF888888),
                                    fontSize = 11.sp,
                                )
                                CompactSwitch(
                                    checked = autoTranscribeSnippet,
                                    onCheckedChange = { autoTranscribeSnippet = it },
                                )
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF00E676).copy(alpha = 0.15f),
                            ) {
                                Text(
                                    text = "Live Stream",
                                    color = Color(0xFF00E676),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    },
                    actions = {
                        if (currentAudioBytes != null && !isRecording) {
                            Button(
                                onClick = {
                                    currentAudioBytes?.let {
                                        transcribeAudioWav(it, currentDecodedAudio?.durationSeconds ?: 1.0)
                                    }
                                },
                                enabled = !isTranscribing,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF3B82F6),
                                    contentColor = Color.White,
                                    disabledContainerColor = Color(0xFF2A2A2A),
                                ),
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                if (isTranscribing) {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Transcribing...", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Translate,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Transcribe", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    },
                    footer = if (platformRecognizer) {
                        {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF00E676).copy(alpha = 0.08f),
                                border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.25f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Info,
                                        contentDescription = null,
                                        tint = Color(0xFF00E676),
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = "Processes in real-time (~1.0\u00D7 RTF): captures live speech audio stream with silence detection.",
                                        color = Color(0xFFB0B0B0),
                                        fontSize = 10.sp,
                                        lineHeight = 13.sp,
                                    )
                                }
                            }
                        }
                    } else {
                        null
                    },
                )
            }

            SttInputMode.FILE -> {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF161B22)),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF30363D)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Select Audio File (.wav or .m4a)",
                                color = Color(0xFFAAAAAA),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            SuggestionChip(
                                onClick = { loadSampleSpeechAsset() },
                                label = { Text("Sample Speech", fontSize = 10.sp, color = Color(0xFF00E676)) },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = Color(0xFF1B3828),
                                ),
                                border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.4f)),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { pickAudioFile() },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF238636),
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Choose File", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }

                            if (isTranscribing) {
                                Button(
                                    onClick = { stopAll() },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color(0xFFEF4444),
                                        contentColor = Color.White,
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Stop", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            } else if (currentAudioBytes != null) {
                                val isLongAudio = selectedFileMetadata != null && selectedFileMetadata!!.chunkCount > 1
                                if (isLongAudio && selectedFileUri != null && (isStreamingStt || selectedModel.isSpeechInLlm)) {
                                    Button(
                                        onClick = {
                                            selectedFileUri?.let { uri ->
                                                selectedFileMetadata?.let { meta ->
                                                    transcribeAllChunks(uri, meta)
                                                }
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color(0xFF8B5CF6),
                                            contentColor = Color.White,
                                        ),
                                        shape = RoundedCornerShape(8.dp),
                                    ) {
                                        Icon(Icons.Default.AutoMode, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("All Chunks (${selectedFileMetadata!!.chunkCount})", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Button(
                                    onClick = {
                                        currentAudioBytes?.let {
                                            transcribeAudioWav(it, currentDecodedAudio?.durationSeconds ?: 1.0)
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color(0xFF3B82F6),
                                        contentColor = Color.White,
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Icon(Icons.Default.Translate, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        if (isLongAudio) "1st Chunk (30s)" else "Transcribe File",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }

                        if (selectedModel.isSpeechInLlm) {
                            Text(
                                "Speech-in LLM: max ${org.bindx.core.AudioMemoryHelper.MAX_CLIP_SECONDS} s of audio per chunk. " +
                                    "Longer files: All Chunks transcribes each ${org.bindx.core.AudioMemoryHelper.MAX_CLIP_SECONDS} s chunk and joins them.",
                                color = Color(0xFF94A3B8),
                                fontSize = 11.sp,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        if (!isStreamingStt && !selectedModel.isSpeechInLlm && selectedFileMetadata != null && selectedFileMetadata!!.chunkCount > 1) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFFF59E0B).copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        "Non-streaming STT takes up to 30 s. Use a streaming STT model for longer files.",
                                        color = Color(0xFFF59E0B),
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }

                        if (selectedModel.id == "platform-speech-recognizer") {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF00E676).copy(alpha = 0.08f),
                                border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.25f)),
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        "File submission routes to local STT engine to evaluate transcription accuracy against the audio.",
                                        color = Color(0xFFB0B0B0),
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }

                        if (currentChunkProgress != null) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF8B5CF6).copy(alpha = 0.15f),
                                border = BorderStroke(1.dp, Color(0xFF8B5CF6).copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        color = Color(0xFFA78BFA),
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = currentChunkProgress!!,
                                        color = Color(0xFFA78BFA),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }

                        if (selectedFileName != null && currentDecodedAudio != null) {
                            val decoded = currentDecodedAudio!!
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF0D1117),
                                border = BorderStroke(1.dp, Color(0xFF21262D)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = selectedFileName ?: "audio_file",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "${decoded.sampleRate}Hz • ${decoded.channels}ch • ${String.format(java.util.Locale.US, "%.1f", decoded.durationSeconds)}s",
                                        color = Color(0xFF00E676),
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            SttInputMode.STREAM -> {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF161B22)),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF30363D)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Continuous Live Microphone Streaming",
                            color = Color(0xFFAAAAAA),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )

                        AudioWaveformVisualizer(
                            rmsLevel = liveRmsLevel,
                            isActive = isRecording,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp),
                            activeColor = Color(0xFF3B82F6),
                        )

                        Button(
                            onClick = { toggleLiveStreaming() },
                            enabled = isStreamingStt || isRecording,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isRecording) Color(0xFFEF4444) else Color(0xFF3B82F6),
                                contentColor = Color.White,
                                disabledContainerColor = Color(0xFF2A2A2A),
                                disabledContentColor = Color(0xFF888888),
                            ),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.GraphicEq,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = when {
                                    isRecording -> "Stop Streaming"
                                    !isStreamingStt -> "Live Streaming Unavailable"
                                    else -> "Start Live Streaming Mic"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                            )
                        }

                        if (!isStreamingStt) {
                            Text(
                                text = "This is a Batch STT model and does not support live streaming. Use Snippet Record or Audio File instead.",
                                color = Color(0xFF9CA3AF),
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            )
                        }
                    }
                }
            }
        }

        // ── Audio Preview Card (reusing PlaygroundAudioPlayerCard) ──
        if (cachedAudioFile != null && cachedAudioFile!!.exists()) {
            key(autoPlayKey) {
                val decodedWav = remember(currentDecodedAudio) {
                    currentDecodedAudio?.let {
                        DecodedWav(
                            pcmData = it.pcmData,
                            sampleRate = it.sampleRate,
                            channels = it.channels,
                            bitsPerSample = it.bitsPerSample,
                        )
                    }
                }
                val wholeFile = cachedAudioFile?.name?.startsWith("stt_picked_full_") == true
                PlaygroundAudioPlayerCard(
                    audioFile = cachedAudioFile,
                    decodedWav = if (wholeFile) null else decodedWav,
                    autoPlay = false,
                    caption = "Input: ${selectedFileName ?: "mic recording"}",
                    pauseWhen = isRecording,
                )
            }
        }

        // ── Transcription Result Card ──
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1F26)),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, Color(0xFF2C3948)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ShortText,
                            contentDescription = null,
                            tint = Color(0xFF00E676),
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Transcription Output",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = when {
                                isTranscribing -> Color(0xFF3B82F6).copy(alpha = 0.2f)
                                isRecording -> Color(0xFFEF4444).copy(alpha = 0.2f)
                                transcriptText.isNotBlank() -> Color(0xFF00E676).copy(alpha = 0.2f)
                                else -> Color(0xFF2A2A2A)
                            },
                        ) {
                            Text(
                                text = statusHint,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = when {
                                    isTranscribing -> Color(0xFF60A5FA)
                                    isRecording -> Color(0xFFF87171)
                                    transcriptText.isNotBlank() -> Color(0xFF00E676)
                                    else -> Color(0xFF888888)
                                },
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }

                        if (transcriptText.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("BindX STT Transcript", transcriptText))
                                    Toast.makeText(context, "Transcript copied", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy",
                                    tint = Color(0xFFAAAAAA),
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    transcriptText = ""
                                    partialToken = ""
                                },
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = "Clear",
                                    tint = Color(0xFFAAAAAA),
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }

                // Transcript Text Content
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF101418),
                    border = BorderStroke(1.dp, Color(0xFF20262E)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 90.dp),
                ) {
                    Box(modifier = Modifier.padding(10.dp)) {
                        if (transcriptText.isBlank() && !isTranscribing) {
                            Text(
                                text = "Speak or select an audio file to transcribe speech into text.",
                                color = Color(0xFF55606E),
                                fontSize = 12.sp,
                                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                            )
                        } else {
                            Text(
                                text = transcriptText.ifBlank { "Listening…" },
                                color = Color(0xFFE2E8F0),
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.Normal,
                            )
                        }
                    }
                }
            }
        }

        // ── Error Banner ──
        if (errorMessage != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFF331414),
                border = BorderStroke(1.dp, Color(0xFFEF4444)),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = Color(0xFFEF4444),
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = errorMessage!!,
                        color = Color(0xFFFF8A80),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}
