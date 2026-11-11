package org.bindx.manager.ui.components.playground

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.audio.Pcm16OddTail
import org.bindx.runtime.common.audio.SpeechTextSanitizer
import org.bindx.runtime.common.audio.SpeechWords
import org.bindx.runtime.common.ui.TtsOptionsContent
import org.bindx.runtime.common.ui.TtsOptionsPrefs
import org.bindx.runtime.common.ui.TtsRuleOptions
import org.bindx.runtime.common.ui.rememberMultiLineEntry
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

@OptIn(ExperimentalFoundationApi::class)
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

    // Editable session copy of the shared samples (long-press saves the current text into a slot).
    val samplePhrases = remember { mutableStateListOf(*TtsSamplePhrases.load(context).toTypedArray()) }

    var selectedPhraseIndex by remember { mutableIntStateOf(0) }
    var promptText by remember { mutableStateOf(samplePhrases[0]) }

    var sessionPeakRss by remember { mutableLongStateOf(0L) }

    val availableVoices = remember(selectedModel) {
        BenchmarkSpeech.voiceOptions(selectedModel.id, selectedModel.voices)
    }

    var ttsOptions by remember(selectedModel.id, availableVoices, selectedModel.ttsRules) {
        val loaded = TtsOptionsPrefs.load(context, selectedModel.id, TtsRuleOptions.preferredRules(selectedModel.ttsRules))
        val validVoice = if (loaded.voicePrompt.isNotBlank() && availableVoices.any { it.equals(loaded.voicePrompt, ignoreCase = true) }) {
            availableVoices.first { it.equals(loaded.voicePrompt, ignoreCase = true) }
        } else {
            availableVoices.firstOrNull() ?: "Default (US)"
        }
        mutableStateOf(loaded.copy(voicePrompt = validVoice))
    }

    val hasActiveRules = remember(ttsOptions) { ttsOptions.hasActiveRules() }

    val textToSend = remember(promptText, ttsOptions, hasActiveRules) {
        val raw = promptText.trim()
        if (!hasActiveRules) {
            raw
        } else {
            if (ttsOptions.acronyms) SpeechWords.ensure(context)
            SpeechTextSanitizer.sanitizeForSpeech(raw, ttsOptions)
        }
    }

    var isSynthesizing by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var audioFile by remember { mutableStateOf<File?>(null) }
    var decodedWav by remember { mutableStateOf<DecodedWav?>(null) }
    var autoPlayKey by remember { mutableIntStateOf(0) }
    var replayAutomatically by remember { mutableStateOf(true) }
    var liveWav by remember { mutableStateOf<StreamingWavPlayer?>(null) }
    var platformTts by remember { mutableStateOf<TextToSpeech?>(null) }

    DisposableEffect(context) {
        var ttsInstance: TextToSpeech? = null
        ttsInstance = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsInstance?.language = Locale.US
            }
        }
        platformTts = ttsInstance
        onDispose {
            try {
                ttsInstance?.stop()
                ttsInstance?.shutdown()
            } catch (_: Exception) {}
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activeJob?.cancel()
            liveWav?.release()
        }
    }

    /** Stops the live AudioTrack only. The saved clip stays so Listen can play it afterwards. */
    fun stopLive() {
        val player = liveWav
        liveWav = null
        player?.release()
    }

    fun stopAll() {
        activeJob?.cancel()
        activeJob = null
        stopLive()
        try {
            platformTts?.stop()
        } catch (_: Exception) {}
        isSynthesizing = false
    }

    /** Drop the saved clip so Listen cannot play beside a new synthesis. */
    fun clearSavedClip() {
        val previous = audioFile
        audioFile = null
        decodedWav = null
        replayAutomatically = false
        previous?.delete()
    }

    fun synthesizeAndPlay() {
        val text = promptText.trim()
        if (text.isBlank() || isSynthesizing) return

        if (selectedModel.id == "platform-text-to-speech") {
            val tts = platformTts
            if (tts == null) {
                errorMessage = "Platform TextToSpeech initializing, please try again."
                return
            }
            errorMessage = null
            stopAll()
            clearSavedClip()
            isSynthesizing = true
            val startTime = System.currentTimeMillis()
            var firstAudioTime = 0L
            val utteranceId = UUID.randomUUID().toString()
            val textToSynth = textToSend.ifBlank { text }
            val textChunks = SpeechTextSanitizer.chunkTextForTts(textToSynth, maxChars = 200)
            val finalUtteranceId = "${utteranceId}_${textChunks.size - 1}"
            onTelemetryUpdate(PlaygroundTelemetry(isRunning = true))
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {
                    if (firstAudioTime == 0L) {
                        firstAudioTime = System.currentTimeMillis()
                        val ttft = firstAudioTime - startTime
                        val currentRss = getProcessRssMb(context)
                        if (currentRss > sessionPeakRss) sessionPeakRss = currentRss
                        coroutineScope.launch(Dispatchers.Main) {
                            onTelemetryUpdate(PlaygroundTelemetry(ttftMs = ttft, isRunning = true, peakRssMb = sessionPeakRss))
                        }
                    }
                }

                override fun onDone(id: String?) {
                    if (id == finalUtteranceId || textChunks.size <= 1) {
                        val totalMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1L)
                        val ttft = if (firstAudioTime > 0L) firstAudioTime - startTime else totalMs
                        val words = textToSynth.split("\\s+".toRegex()).size
                        val tokPerSec = (words.toDouble() * 1000.0) / totalMs
                        val currentRss = getProcessRssMb(context)
                        if (currentRss > sessionPeakRss) sessionPeakRss = currentRss
                        coroutineScope.launch(Dispatchers.Main) {
                            isSynthesizing = false
                            onTelemetryUpdate(
                                PlaygroundTelemetry(
                                    ttftMs = ttft,
                                    durationMs = totalMs,
                                    totalTokens = words,
                                    tokPerSec = tokPerSec,
                                    peakRssMb = sessionPeakRss,
                                    isRunning = false,
                                    // speak() plays as it synthesizes: no file, no audio length, so RTF is n/a here.
                                    speech = SpeechRtf.wallClock(totalMs = totalMs, audioMs = 0L),
                                ),
                            )
                        }
                    }
                }

                override fun onError(id: String?) {
                    coroutineScope.launch(Dispatchers.Main) {
                        isSynthesizing = false
                        errorMessage = "Platform TextToSpeech playback error"
                        onTelemetryUpdate(PlaygroundTelemetry(isRunning = false))
                    }
                }
            })
            textChunks.forEachIndexed { index, chunk ->
                val chunkUttId = "${utteranceId}_$index"
                val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                val result = tts.speak(chunk, queueMode, null, chunkUttId)
                if (result != TextToSpeech.SUCCESS && index == 0) {
                    isSynthesizing = false
                    errorMessage = "Failed to start platform speech synthesis ($result)"
                }
            }
            return
        }

        if (bindxClient == null) {
            errorMessage = "BindX runtime daemon not connected. Ensure BindX Service is running."
            return
        }

        errorMessage = null
        stopAll()
        clearSavedClip()
        isSynthesizing = true

        activeJob = coroutineScope.launch {
            val startTime = System.currentTimeMillis()
            var firstTokenTime = 0L
            var firstAudioAt = 0L
            val accumulatedAudio = StringBuilder()
            val player = StreamingWavPlayer()
            liveWav = player
            val streamDecoder = StreamingBase64Decoder()

            val textToSynth = textToSend.ifBlank { text }

            val request = InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = textToSynth,
                systemPrompt = ttsOptions.voicePrompt.takeIf { it.isNotBlank() },
                modality = Modality.TTS,
                preferredModelId = selectedModel.id,
                executionMode = ExecutionMode.INTERACTIVE,
                allowCloudFallback = false,
                textParams = TextGenerationParams(maxTokens = 2048),
            )

            try {
                bindxClient.streamEvents(request)
                    .catch { e ->
                        player.release()
                        if (liveWav === player) liveWav = null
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
                                val fresh = streamDecoder.append(event.text)
                                if (fresh.isNotEmpty()) {
                                    if (firstAudioAt == 0L) firstAudioAt = System.currentTimeMillis()
                                    player.push(fresh, coroutineScope)
                                }
                                val elapsedMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1L)
                                val ttft = when {
                                    firstAudioAt > 0L -> firstAudioAt - startTime
                                    firstTokenTime > 0L -> firstTokenTime - startTime
                                    else -> 0L
                                }
                                val currentRss = getProcessRssMb(context)
                                if (currentRss > sessionPeakRss) {
                                    sessionPeakRss = currentRss
                                }
                                onTelemetryUpdate(
                                    PlaygroundTelemetry(
                                        ttftMs = ttft,
                                        durationMs = elapsedMs,
                                        peakRssMb = sessionPeakRss,
                                        isRunning = true,
                                    ),
                                )
                            }

                            is InferenceEvent.Complete -> {
                                isSynthesizing = false
                                val tail = streamDecoder.finish()
                                if (tail.isNotEmpty()) {
                                    if (firstAudioAt == 0L) firstAudioAt = System.currentTimeMillis()
                                    player.push(tail, coroutineScope)
                                }
                                player.endOfStream()
                                val finished = player
                                coroutineScope.launch {
                                    finished.awaitDrained()
                                    if (liveWav === finished) {
                                        finished.release()
                                        liveWav = null
                                    }
                                }
                                val elapsedMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1L)
                                val ttft = when {
                                    firstAudioAt > 0L -> firstAudioAt - startTime
                                    firstTokenTime > 0L -> firstTokenTime - startTime
                                    else -> elapsedMs
                                }
                                val rawPayload = accumulatedAudio.toString()
                                val audioBytes = TtsAudioHelper.parseTtsPayload(rawPayload)?.let(TtsAudioHelper::withConcreteWavSizes)

                                if (audioBytes != null && audioBytes.isNotEmpty()) {
                                    // Ensure audio bytes have a valid WAV header
                                    val finalWavBytes = if (
                                        audioBytes.size >= 44 &&
                                        audioBytes[0] == 'R'.code.toByte() &&
                                        audioBytes[1] == 'I'.code.toByte() &&
                                        audioBytes[2] == 'F'.code.toByte() &&
                                        audioBytes[3] == 'F'.code.toByte()
                                    ) {
                                        audioBytes
                                    } else {
                                        val header = TtsAudioHelper.createWavHeader(
                                            pcmSize = audioBytes.size,
                                            sampleRate = 22050,
                                            channels = 1,
                                            bitsPerSample = 16,
                                        )
                                        header + audioBytes
                                    }

                                    val decoded = TtsAudioHelper.decodeWav(finalWavBytes)
                                    decodedWav = decoded

                                    val file = File(context.cacheDir, "tts_playground_${System.currentTimeMillis()}.wav")
                                    try {
                                        file.writeBytes(finalWavBytes)
                                        audioFile = file
                                        replayAutomatically = !player.started
                                        autoPlayKey++
                                    } catch (e: Exception) {
                                        errorMessage = "Failed to cache synthesized audio: ${e.message}"
                                    }

                                    // RTF = runtime generation time / audio length; Total stays elapsedMs.
                                    val speech = SpeechRtf.runtime(event.stats, audioMs = decoded?.durationMs ?: 0L, totalMs = elapsedMs)

                                    val currentRss = getProcessRssMb(context)
                                    if (currentRss > sessionPeakRss) {
                                        sessionPeakRss = currentRss
                                    }
                                    onTelemetryUpdate(
                                        PlaygroundTelemetry(
                                            ttftMs = ttft,
                                            totalTokens = (finalWavBytes.size / 1024).coerceAtLeast(1),
                                            durationMs = elapsedMs,
                                            peakRssMb = sessionPeakRss,
                                            isRunning = false,
                                            speech = speech,
                                        ),
                                    )
                                } else {
                                    errorMessage = "No audio payload received from daemon synthesis."
                                }
                            }

                            is InferenceEvent.Error -> {
                                isSynthesizing = false
                                player.release()
                                if (liveWav === player) liveWav = null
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
            .verticalScrollWithIndicator(scrollState)
            .padding(end = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val isPhonon = remember(selectedModel) {
            selectedModel.id.contains("phonon", ignoreCase = true) || selectedModel.displayName.contains("phonon", ignoreCase = true)
        }

        // Standard Common TTS Rules & Options Component
        TtsOptionsContent(
            options = ttsOptions,
            onOptionsChanged = { updated ->
                ttsOptions = updated
                TtsOptionsPrefs.save(context, selectedModel.id, updated)
            },
            availableVoicePrompts = availableVoices,
            isPhononModel = isPhonon || availableVoices.size > 1,
        )

        // Sample Phrases: Single row of numbered editable chips (1-9) with manual long-press save
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Sample Phrases (1-9)",
                    color = Color(0xFFAAAAAA),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "Tap to load • Press & hold to save",
                    color = Color(0xFF777777),
                    fontSize = 10.sp,
                )
            }
            TtsSamplePhraseChips(
                count = samplePhrases.size,
                selectedIndex = selectedPhraseIndex,
                onClick = { idx ->
                    selectedPhraseIndex = idx
                    promptText = samplePhrases[idx]
                },
                onLongClick = { idx ->
                    selectedPhraseIndex = idx
                    samplePhrases[idx] = promptText
                    Toast.makeText(context, "Saved phrase ${idx + 1}", Toast.LENGTH_SHORT).show()
                },
            )
        }

        // Text Prompt Composer with Inline Quick-Play
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Prompt Text",
                    color = Color(0xFFAAAAAA),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (promptText.isNotBlank()) {
                        PlaygroundPromptClearButton(onClick = {
                            stopAll()
                            promptText = ""
                        })
                    }
                    val playbackActive = isSynthesizing || liveWav != null
                    Button(
                        onClick = {
                            if (playbackActive) stopAll() else synthesizeAndPlay()
                        },
                        enabled = playbackActive || promptText.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (playbackActive) Color(0xFFEF4444) else Color(0xFF10B981),
                            contentColor = Color.Black,
                            disabledContainerColor = Color(0xFF2A2A2A),
                            disabledContentColor = Color(0xFF555555),
                        ),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) {
                        if (playbackActive) {
                            Icon(
                                imageVector = Icons.Default.Stop,
                                contentDescription = "Stop",
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(text = "Stop", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        } else {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Play",
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(text = "Play", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        }
                    }
                }
            }

            val entry = rememberMultiLineEntry(
                maxLines = 4,
                shape = RoundedCornerShape(8.dp),
                focusedBorderColor = Color(0xFF10B981),
                unfocusedBorderColor = Color(0xFF333333),
            )
            OutlinedTextField(
                value = promptText,
                onValueChange = {
                    promptText = it
                },
                modifier = Modifier.fillMaxWidth().then(entry.modifier),
                interactionSource = entry.interactionSource,
                minLines = 2,
                maxLines = entry.fieldMaxLines,
                placeholder = {
                    Text(
                        text = "Enter text to synthesize into neural speech...",
                        color = Color(0xFF666666),
                        fontSize = 13.sp,
                    )
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    focusedContainerColor = Color(0xFF1E1E1E),
                    unfocusedContainerColor = Color(0xFF1E1E1E),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                ),
                shape = RoundedCornerShape(8.dp),
            )
        }

        // Non-Editable Text Block: Always displays the exact text sent directly to the TTS model
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val label = if (!hasActiveRules) {
                "Text Sent to TTS Engine (Raw Prompt • Zero Sanitizing)"
            } else {
                "Text Sent to TTS Engine (${ttsOptions.preset} Rules Applied)"
            }
            Text(
                text = label,
                color = if (!hasActiveRules) Color(0xFF64B5F6) else Color(0xFF10B981),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFF161616),
                border = BorderStroke(1.dp, Color(0xFF2A2A2A)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = textToSend.ifBlank { "(empty prompt)" },
                    color = Color(0xFFDDDDDD),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        // Action Buttons Row (Synthesize & Play + Cancel)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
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

            if (isSynthesizing || liveWav != null) {
                OutlinedButton(
                    onClick = { stopAll() },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFFEF4444),
                    ),
                    border = BorderStroke(1.dp, Color(0xFFEF4444)),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Icon(Icons.Default.Stop, contentDescription = "Stop", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Stop", fontSize = 12.sp)
                }
            }
        }

        // Synthesized Audio Player Card (Reusing BindX Inspector MediaPlayer Component)
        if (audioFile != null && audioFile!!.exists()) {
            key(autoPlayKey) {
                PlaygroundAudioPlayerCard(
                    audioFile = audioFile,
                    decodedWav = decodedWav,
                    autoPlay = replayAutomatically && liveWav == null,
                    livePlaying = liveWav != null,
                    onStopLive = { stopLive() },
                )
            }
        }

        if (errorMessage != null) {
            ImageTtsErrorBanner(errorMessage ?: "")
        }

        // Voice Sampler: same text, several voices, model kept loaded.
        TtsVoiceSampler(model = selectedModel, bindxClient = bindxClient, text = textToSend)
    }
}

/**
 * Plays a growing WAV byte stream. The first 44 bytes are the header. Later bytes are PCM16.
 * [release] stops the track. A finished clip is left playing so the tail is not cut off.
 */
private class StreamingWavPlayer {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val header = java.io.ByteArrayOutputStream()
    private var track: AudioTrack? = null
    private var writer: Job? = null
    private val oddTail = Pcm16OddTail()
    private var sampleRate: Int = 0
    private var bufferBytes: Int = 0
    private val framesWritten = java.util.concurrent.atomic.AtomicInteger(0)
    private var released = false
    var started: Boolean = false
        private set

    fun push(chunk: ByteArray, scope: CoroutineScope) {
        if (chunk.isEmpty()) return
        if (!started) {
            header.write(chunk)
            val all = header.toByteArray()
            if (all.size < 44) return
            if (all[0] != 'R'.code.toByte() || all[1] != 'I'.code.toByte() ||
                all[2] != 'F'.code.toByte() || all[3] != 'F'.code.toByte()
            ) {
                return
            }
            val rate = (all[24].toInt() and 0xFF) or
                ((all[25].toInt() and 0xFF) shl 8) or
                ((all[26].toInt() and 0xFF) shl 16) or
                ((all[27].toInt() and 0xFF) shl 24)
            if (rate <= 0) return
            val opened = openTrack(rate) ?: return
            track = opened
            opened.play()
            started = true
            writer = scope.launch(Dispatchers.IO) {
                try {
                    for (pcm in incoming) writeAll(opened, pcm)
                } catch (_: Exception) {
                }
            }
            header.reset()
            enqueue(all.copyOfRange(44, all.size))
        } else {
            enqueue(chunk)
        }
    }

    fun endOfStream() {
        oddTail.finish()?.let { incoming.trySend(it) }
        incoming.close()
    }

    /**
     * Waits until the track has played the frames already written, then a little longer for the speaker.
     * Returns immediately when [release] already stopped the track.
     */
    suspend fun awaitDrained() {
        if (released || !started) return
        try {
            writer?.join()
        } catch (_: Exception) {
        }
        if (released) return
        val opened = track ?: return
        val rate = sampleRate
        val need = framesWritten.get()
        if (rate <= 0 || need <= 0) return
        val bufferMs = bufferBytes.coerceAtLeast(1) * 1000L / (rate * 2)
        val speakerMs = 400L
        val deadline = SystemClock.elapsedRealtime() + bufferMs + speakerMs
        while (currentCoroutineContext().isActive && !released) {
            val head = try {
                opened.playbackHeadPosition.toLong() and 0xffffffffL
            } catch (_: Exception) {
                return
            }
            if (head >= need) {
                delay(speakerMs)
                return
            }
            if (SystemClock.elapsedRealtime() >= deadline) return
            delay(20)
        }
    }

    fun release() {
        if (released) return
        released = true
        writer?.cancel()
        incoming.close()
        val current = track
        track = null
        started = false
        try {
            current?.pause()
            current?.flush()
            current?.release()
        } catch (_: Exception) {
        }
    }

    private fun enqueue(pcm: ByteArray) {
        oddTail.push(pcm)?.let { incoming.trySend(it) }
    }

    private fun openTrack(rate: Int): AudioTrack? {
        val min = AudioTrack.getMinBufferSize(
            rate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (min <= 0) return null
        val size = max(min, rate * 2)
        sampleRate = rate
        bufferBytes = size
        return try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(size)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            null
        }
    }

    private fun writeAll(opened: AudioTrack, pcm: ByteArray) {
        var off = 0
        while (off < pcm.size) {
            val wrote = opened.write(pcm, off, pcm.size - off, AudioTrack.WRITE_BLOCKING)
            if (wrote <= 0) return
            framesWritten.addAndGet(wrote / 2)
            off += wrote
        }
    }
}
