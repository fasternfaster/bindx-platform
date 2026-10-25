package org.bindx.manager.ui.components.playground

import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TtsPlaygroundHarness(
    selectedModel: PlaygroundModel,
    bindxClient: BindXClient?,
    onTelemetryUpdate: (PlaygroundTelemetry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    val defaultSamplePhrase = "The quick brown fox jumps over the lazy dog."
    var promptText by remember { mutableStateOf(defaultSamplePhrase) }
    var selectedVoice by remember(selectedModel) {
        mutableStateOf(selectedModel.voices.firstOrNull() ?: "")
    }

    var isSynthesizing by remember { mutableStateOf(false) }
    var isPlayingAudio by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var decodedWav by remember { mutableStateOf<DecodedWav?>(null) }

    val audioPlayer = remember { AudioTrackPlayer() }

    DisposableEffect(Unit) {
        onDispose {
            audioPlayer.stop()
            activeJob?.cancel()
        }
    }

    val samplePhrases = listOf(
        "The quick brown fox jumps over the lazy dog.",
        "BindX on-device neural text to speech is running locally on Android edge hardware.",
        "All systems nominal. Neural acoustic speech generation active.",
        "Welcome to the BindX Model Manager interactive playground.",
    )

    fun stopAll() {
        activeJob?.cancel()
        activeJob = null
        isSynthesizing = false
        audioPlayer.stop()
        isPlayingAudio = false
    }

    fun playDecodedAudio(wav: DecodedWav) {
        audioPlayer.play(
            decoded = wav,
            scope = coroutineScope,
            onStateChanged = { playing -> isPlayingAudio = playing },
            onFinished = { isPlayingAudio = false },
        )
    }

    fun synthesizeAndPlay() {
        val text = promptText.trim()
        if (text.isBlank() || isSynthesizing) return

        if (bindxClient == null) {
            errorMessage = "BindX runtime daemon not connected. Ensure BindX Service is running."
            return
        }

        errorMessage = null
        stopAll()
        isSynthesizing = true

        activeJob = coroutineScope.launch {
            val startTime = System.currentTimeMillis()
            var firstTokenTime = 0L
            val accumulatedAudio = StringBuilder()

            val request = InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = text,
                modality = Modality.TTS,
                preferredModelId = selectedVoice.ifBlank { selectedModel.id },
                executionMode = ExecutionMode.INTERACTIVE,
                allowCloudFallback = false,
                textParams = TextGenerationParams(maxTokens = 2048),
            )

            try {
                bindxClient.streamEvents(request)
                    .catch { e ->
                        errorMessage = "Synthesis failed: ${e.message}"
                        isSynthesizing = false
                        onTelemetryUpdate(PlaygroundTelemetry(isRunning = false))
                    }
                    .collect { event ->
                        when (event) {
                            is InferenceEvent.Token -> {
                                if (firstTokenTime == 0L) {
                                    firstTokenTime = System.currentTimeMillis()
                                }
                                accumulatedAudio.append(event.text)
                                val elapsedMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1L)
                                val ttft = if (firstTokenTime > 0L) firstTokenTime - startTime else 0L
                                onTelemetryUpdate(
                                    PlaygroundTelemetry(
                                        ttftMs = ttft,
                                        durationMs = elapsedMs,
                                        peakRssMb = getProcessRssMb(context),
                                        isRunning = true,
                                    ),
                                )
                            }
                            is InferenceEvent.Complete -> {
                                isSynthesizing = false
                                val elapsedMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1L)
                                val ttft = if (firstTokenTime > 0L) firstTokenTime - startTime else elapsedMs
                                val rawPayload = accumulatedAudio.toString()
                                val audioBytes = TtsAudioHelper.parseTtsPayload(rawPayload)

                                if (audioBytes != null && audioBytes.isNotEmpty()) {
                                    val decoded = TtsAudioHelper.decodeWav(audioBytes)
                                    if (decoded != null) {
                                        decodedWav = decoded
                                        val audioDurationSec = decoded.durationSeconds
                                        val rtf = if (audioDurationSec > 0) (elapsedMs / 1000.0) / audioDurationSec else 0.0

                                        onTelemetryUpdate(
                                            PlaygroundTelemetry(
                                                ttftMs = ttft,
                                                tokPerSec = if (rtf > 0.0) 1.0 / rtf else 0.0,
                                                totalTokens = (audioBytes.size / 1024).coerceAtLeast(1),
                                                durationMs = elapsedMs,
                                                peakRssMb = getProcessRssMb(context),
                                                isRunning = false,
                                            ),
                                        )

                                        // Immediate AudioTrack playback
                                        playDecodedAudio(decoded)
                                    } else {
                                        errorMessage = "Synthesized audio returned invalid WAV header (${audioBytes.size} bytes)."
                                    }
                                } else {
                                    errorMessage = "No audio payload received from daemon synthesis."
                                }
                            }
                            is InferenceEvent.Error -> {
                                isSynthesizing = false
                                errorMessage = "Daemon synthesis error: ${event.message}"
                                onTelemetryUpdate(PlaygroundTelemetry(isRunning = false))
                            }
                            else -> Unit
                        }
                    }
            } finally {
                isSynthesizing = false
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF161616), RoundedCornerShape(12.dp))
            .padding(14.dp)
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Section Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFF10B981).copy(alpha = 0.2f),
                    border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.5f)),
                ) {
                    Text(
                        text = "NEURAL TTS",
                        color = Color(0xFF10B981),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Text(
                    text = selectedModel.displayName,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (promptText.isNotBlank()) {
                IconButton(
                    onClick = {
                        stopAll()
                        promptText = ""
                        decodedWav = null
                        errorMessage = null
                        onTelemetryUpdate(PlaygroundTelemetry())
                    },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = "Clear",
                        tint = Color(0xFFAAAAAA),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // Voice Selector (if voices are declared)
        if (selectedModel.voices.isNotEmpty()) {
            var voiceMenuExpanded by remember { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Acoustic Voice",
                    color = Color(0xFFAAAAAA),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
                Box {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { voiceMenuExpanded = true },
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF222222),
                        border = BorderStroke(1.dp, Color(0xFF333333)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = selectedVoice.ifBlank { "Default Speaker" },
                                color = Color.White,
                                fontSize = 13.sp,
                            )
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = null,
                                tint = Color(0xFFAAAAAA),
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = voiceMenuExpanded,
                        onDismissRequest = { voiceMenuExpanded = false },
                        modifier = Modifier.background(Color(0xFF222222)),
                    ) {
                        selectedModel.voices.forEach { voice ->
                            DropdownMenuItem(
                                text = { Text(voice, color = Color.White) },
                                onClick = {
                                    selectedVoice = voice
                                    voiceMenuExpanded = false
                                },
                            )
                        }
                    }
                }
            }
        }

        // Text Prompt Composer
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Text Prompt",
                color = Color(0xFFAAAAAA),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
            OutlinedTextField(
                value = promptText,
                onValueChange = { promptText = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                maxLines = 5,
                placeholder = {
                    Text(
                        text = "Enter text to synthesize into neural speech...",
                        color = Color(0xFF666666),
                        fontSize = 13.sp,
                    )
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFF10B981),
                    unfocusedBorderColor = Color(0xFF333333),
                    focusedContainerColor = Color(0xFF1E1E1E),
                    unfocusedContainerColor = Color(0xFF1E1E1E),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                ),
                shape = RoundedCornerShape(8.dp),
            )
            Text(
                text = "${promptText.length} characters",
                color = Color(0xFF666666),
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.End),
            )
        }

        // Quick Preset Sample Chips
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Sample Phrases",
                color = Color(0xFFAAAAAA),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                samplePhrases.forEach { phrase ->
                    Surface(
                        modifier = Modifier.clickable {
                            promptText = phrase
                        },
                        shape = RoundedCornerShape(16.dp),
                        color = if (promptText == phrase) Color(0xFF10B981).copy(alpha = 0.2f) else Color(0xFF222222),
                        border = BorderStroke(
                            1.dp,
                            if (promptText == phrase) Color(0xFF10B981) else Color(0xFF333333),
                        ),
                    ) {
                        Text(
                            text = phrase.take(36) + if (phrase.length > 36) "…" else "",
                            color = if (promptText == phrase) Color(0xFF10B981) else Color(0xFFCCCCCC),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        // Action Buttons Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = { synthesizeAndPlay() },
                enabled = promptText.isNotBlank() && !isSynthesizing,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF10B981),
                    contentColor = Color.Black,
                    disabledContainerColor = Color(0xFF2A2A2A),
                    disabledContentColor = Color(0xFF555555),
                ),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                if (isSynthesizing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = Color.Black,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Synthesizing…", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                } else {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Synthesize & Play", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }

            if (decodedWav != null && !isSynthesizing) {
                FilledTonalButton(
                    onClick = {
                        if (isPlayingAudio) {
                            audioPlayer.stop()
                            isPlayingAudio = false
                        } else {
                            playDecodedAudio(decodedWav!!)
                        }
                    },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Color(0xFF222222),
                        contentColor = Color(0xFF10B981),
                    ),
                    border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Icon(
                        imageVector = if (isPlayingAudio) Icons.Default.Stop else Icons.Default.Replay,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (isPlayingAudio) "Stop Audio" else "Replay",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                    )
                }
            }

            if (isSynthesizing || isPlayingAudio) {
                OutlinedButton(
                    onClick = { stopAll() },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFFEF4444),
                    ),
                    border = BorderStroke(1.dp, Color(0xFFEF4444)),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Cancel", fontSize = 12.sp)
                }
            }
        }

        // Synthesized Audio Player Card
        if (decodedWav != null) {
            val wav = decodedWav!!
            Card(
                shape = RoundedCornerShape(10.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.3f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (isPlayingAudio) Color(0xFF10B981) else Color(0xFF333333),
                                modifier = Modifier.size(36.dp),
                            ) {
                                IconButton(
                                    onClick = {
                                        if (isPlayingAudio) {
                                            audioPlayer.stop()
                                            isPlayingAudio = false
                                        } else {
                                            playDecodedAudio(wav)
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = if (isPlayingAudio) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = if (isPlayingAudio) "Pause" else "Play",
                                        tint = if (isPlayingAudio) Color.Black else Color.White,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }

                            Column {
                                Text(
                                    text = if (isPlayingAudio) "Playing AudioTrack PCM" else "Synthesized Speech Ready",
                                    color = if (isPlayingAudio) Color(0xFF10B981) else Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "16-bit PCM • ${if (wav.channels == 1) "Mono" else "Stereo"} • ${wav.sampleRate} Hz",
                                    color = Color(0xFFAAAAAA),
                                    fontSize = 11.sp,
                                )
                            }
                        }

                        Text(
                            text = String.format(Locale.US, "%.2fs", wav.durationSeconds),
                            color = Color(0xFF10B981),
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                    }

                    // Equalizer Bar Animation
                    TtsWaveformAnimation(isPlaying = isPlayingAudio)

                    // Audio Specs Strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF161616), RoundedCornerShape(6.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TtsAudioMetaItem("PCM Size", "${wav.pcmData.size / 1024} KB")
                        TtsAudioMetaItem("Sample Rate", "${wav.sampleRate} Hz")
                        TtsAudioMetaItem("Duration", String.format(Locale.US, "%.2fs", wav.durationSeconds))
                        TtsAudioMetaItem("Playback", "AudioTrack")
                    }
                }
            }
        }

        // Error Banner
        if (errorMessage != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFFEF4444).copy(alpha = 0.15f),
                border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.5f)),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = Color(0xFFEF4444),
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = errorMessage ?: "",
                        color = Color(0xFFFCA5A5),
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun TtsAudioMetaItem(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, color = Color(0xFF666666), fontSize = 10.sp)
        Text(
            text = value,
            color = Color(0xFFCCCCCC),
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun TtsWaveformAnimation(isPlaying: Boolean) {
    val barCount = 28
    val infiniteTransition = rememberInfiniteTransition(label = "waveform")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp)
            .background(Color(0xFF121212), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until barCount) {
            val animatedFraction = if (isPlaying) {
                val duration = 300 + ((i * 73) % 400)
                val delay = (i * 47) % 300
                val anim by infiniteTransition.animateFloat(
                    initialValue = 0.15f,
                    targetValue = 1.0f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(duration, delayMillis = delay, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "bar_$i",
                )
                anim
            } else {
                0.2f
            }

            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight(fraction = animatedFraction.coerceIn(0.15f, 1.0f))
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        if (isPlaying) Color(0xFF10B981) else Color(0xFF333333),
                    ),
            )
        }
    }
}
