package org.bindx.manager.ui.components.playground

import org.bindx.client.ui.playground.PlaygroundAudioPlayerCard

import android.speech.tts.TextToSpeech
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.manager.ui.model.PlaygroundModel

/**
 * Voice Sampler (Playground, TTS models): speak the same text with several voices of one model, back to back.
 * The model stays loaded between voices (no unload / cooldown, unlike the benchmark). Audio lives in the app
 * cache for the session. A failed voice gets an error card and the batch moves on; Cancel stops the batch.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TtsVoiceSampler(
    model: PlaygroundModel,
    bindxClient: BindXClient?,
    text: String,
    modifier: Modifier = Modifier,
    playbackSpeed: Float = 1.0f,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isPlatform = PlatformTts.isPlatform(model.id)

    var expanded by remember { mutableStateOf(false) }
    var platformEngine by remember(model.id) { mutableStateOf<TextToSpeech?>(null) }
    var voices by remember(model.id) { mutableStateOf(if (isPlatform) emptyList() else BenchmarkSpeech.voiceOptions(model.id, model.voices)) }
    LaunchedEffect(model.voices) {
        if (!isPlatform) voices = BenchmarkSpeech.voiceOptions(model.id, model.voices)
    }
    var voiceError by remember(model.id) { mutableStateOf<String?>(null) }
    var query by remember(model.id) { mutableStateOf("") }
    var selected by remember(model.id) { mutableStateOf(emptySet<String>()) }
    var samples by remember(model.id) { mutableStateOf(emptyList<VoiceSample>()) }
    var job by remember(model.id) { mutableStateOf<Job?>(null) }
    val running = job?.isActive == true
    val audioDir = remember { File(context.cacheDir, "voice_sampler") }

    // Platform engine voices are listed live (installed, offline voices; "System default" first).
    LaunchedEffect(model.id, expanded) {
        if (!isPlatform || !expanded || platformEngine != null) return@LaunchedEffect
        try {
            val tts = PlatformTts.open(context)
            platformEngine = tts
            voices = PlatformTts.voices(tts)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            voiceError = "Android TTS engine unavailable: ${VoiceSamplerLogic.failureMessage(e)}"
        }
    }
    DisposableEffect(model.id) {
        onDispose {
            job?.cancel()
            platformEngine?.let {
                runCatching {
                    it.stop()
                    it.shutdown()
                }
            }
        }
    }

    fun runBatch() {
        val order = VoiceSamplerLogic.runOrder(voices, selected)
        val spoken = text.trim()
        samples = order.map { VoiceSample.Pending(it) }
        job = scope.launch {
            try {
                for (voice in order) {
                    samples = samples.replace(voice, VoiceSample.Running(voice))
                    val result = try {
                        val turn = if (isPlatform) {
                            val tts = platformEngine ?: throw IllegalStateException("Android TTS engine is not ready")
                            runPlatformTtsBenchmarkTurn(context, tts, BenchmarkCandidate(model, voiceId = voice), spoken, audioDir)
                        } else {
                            val client = bindxClient ?: throw IllegalStateException("BindX service is not connected")
                            runTtsBenchmarkTurn(context, client, BenchmarkCandidate(model, voiceId = voice), spoken, audioDir) { _, _ -> }
                        }
                        val speech = if (isPlatform) {
                            SpeechRtf.wallClock(turn.durationMs, turn.audioDurationMs)
                        } else {
                            SpeechRtf(turn.generationMs, turn.audioDurationMs, turn.durationMs, wallClock = false)
                        }
                        VoiceSample.Done(voice, turn.audioPath ?: error("No audio file"), turn.ttftMs, speech)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        VoiceSample.Failed(voice, VoiceSamplerLogic.failureMessage(e))
                    }
                    samples = samples.replace(voice, result)
                }
            } finally {
                samples = samples.cancelUnfinished()
                if (isPlatform) platformEngine?.stop()
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFF16161B),
        border = BorderStroke(1.dp, Color(0xFF2E2E36)),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Voice Sampler", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(
                    if (expanded) "Hide" else "${voices.size.takeIf { it > 0 }?.let { "$it voices · " } ?: ""}Compare voices",
                    color = Color(0xFF10B981),
                    fontSize = 11.sp,
                )
            }
            if (!expanded) return@Column

            Text("Uses the text above. The model stays loaded between voices.", color = Color.Gray, fontSize = 10.5.sp)
            voiceError?.let { Text(it, color = Color(0xFFFCA5A5), fontSize = 11.sp) }

            val visible = VoiceSamplerLogic.filter(voices, query)
            if (voices.size > 6) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Filter voices", fontSize = 12.sp) },
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp, color = Color.White),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val allOn = visible.isNotEmpty() && selected.containsAll(visible)
                TextButton(onClick = { selected = VoiceSamplerLogic.toggleAll(selected, visible) }, enabled = !running && visible.isNotEmpty()) {
                    Text(if (allOn) "Deselect all (${visible.size})" else "Select all (${visible.size})", fontSize = 12.sp)
                }
                Text("${selected.size} selected", color = Color.Gray, fontSize = 11.sp)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                visible.forEach { v ->
                    FilterChip(
                        selected = v in selected,
                        onClick = { selected = VoiceSamplerLogic.toggle(selected, v) },
                        enabled = !running,
                        label = { Text(v, fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF00E676).copy(alpha = 0.2f),
                            selectedLabelColor = Color(0xFF00E676),
                            labelColor = Color.LightGray,
                        ),
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { runBatch() },
                    enabled = VoiceSamplerLogic.canRun(text, selected, running) && (!isPlatform || platformEngine != null),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.Black),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (running) "Sampling…" else "Sample ${selected.size} voice${if (selected.size == 1) "" else "s"}", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                if (running) {
                    OutlinedButton(
                        onClick = { job?.cancel() },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF4444)),
                        border = BorderStroke(1.dp, Color(0xFFEF4444)),
                        shape = RoundedCornerShape(8.dp),
                    ) { Text("Cancel", fontSize = 12.sp) }
                } else if (samples.isNotEmpty()) {
                    TextButton(onClick = {
                        samples.filterIsInstance<VoiceSample.Done>().forEach { File(it.audioPath).delete() }
                        samples = emptyList()
                    }) { Text("Clear", fontSize = 12.sp) }
                }
            }

            samples.forEach { s -> key(s.voice) { VoiceSampleCard(s, playbackSpeed) } }
        }
    }
}

@Composable
private fun VoiceSampleCard(s: VoiceSample, playbackSpeed: Float = 1.0f) {
    val border = when (s) {
        is VoiceSample.Failed -> Color(0xFFEF4444).copy(alpha = 0.5f)
        is VoiceSample.Done -> Color(0xFF2E2E36)
        else -> Color(0xFF26262C)
    }
    Surface(shape = RoundedCornerShape(8.dp), color = Color(0xFF1B1B20), border = BorderStroke(1.dp, border), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(s.voice, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, modifier = Modifier.weight(1f))
                when (s) {
                    is VoiceSample.Pending -> Text("Queued", color = Color.Gray, fontSize = 11.sp)
                    is VoiceSample.Running -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Color(0xFF10B981))
                    is VoiceSample.Done -> Text(String.format(Locale.US, "%.1fs", s.speech.audioMs / 1000.0), color = Color.LightGray, fontSize = 11.sp)
                    is VoiceSample.Failed -> Text("Failed", color = Color(0xFFEF4444), fontSize = 11.sp)
                    is VoiceSample.Cancelled -> Text("Cancelled", color = Color.Gray, fontSize = 11.sp)
                }
            }
            when (s) {
                is VoiceSample.Done -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("${s.speech.label} ${s.speech.rtfText}", color = BenchmarkSpeech.rtfColor(s.rtf), fontSize = 10.5.sp)
                        Text("1st audio ${if (s.firstAudioMs > 0) "${s.firstAudioMs} ms" else "---"}", color = Color.Gray, fontSize = 10.5.sp)
                        if (!s.speech.wallClock) {
                            Text("gen ${if (s.speech.generationMs > 0) "${s.speech.generationMs} ms" else "n/a"}", color = Color.Gray, fontSize = 10.5.sp)
                        }
                        Text("${s.speech.totalMs} ms total", color = Color.Gray, fontSize = 10.5.sp)
                    }
                    PlaygroundAudioPlayerCard(
                        audioFile = File(s.audioPath),
                        decodedWav = null,
                        playbackSpeed = playbackSpeed,
                    )
                }

                is VoiceSample.Failed -> Text(s.message, color = Color(0xFFFCA5A5), fontSize = 11.sp)

                else -> {}
            }
        }
    }
}
