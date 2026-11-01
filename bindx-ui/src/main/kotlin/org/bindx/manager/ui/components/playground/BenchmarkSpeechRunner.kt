package org.bindx.manager.ui.components.playground

import android.content.Context
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams

/** TTS request exactly as the TTS Playground sends it (voice rides in systemPrompt). */
internal fun ttsBenchmarkRequest(candidate: BenchmarkCandidate, text: String) = InferenceRequest(
    requestId = UUID.randomUUID().toString(),
    prompt = text,
    systemPrompt = candidate.voiceId?.takeIf { it.isNotBlank() },
    modality = Modality.TTS,
    preferredModelId = candidate.model.id,
    executionMode = ExecutionMode.INTERACTIVE,
    allowCloudFallback = false,
    textParams = TextGenerationParams(maxTokens = 2048),
)

/**
 * One TTS benchmark turn: synthesize [text], keep the WAV for playback, and measure
 * time to first audio, synthesis time, audio length and real-time factor. Throws on missing audio.
 */
internal suspend fun runTtsBenchmarkTurn(
    context: Context,
    client: BindXClient,
    candidate: BenchmarkCandidate,
    text: String,
    onFirstAudio: (startMs: Long, firstAudioMs: Long) -> Unit,
): TurnResult {
    val start = System.currentTimeMillis()
    var firstAudio = 0L
    val payload = StringBuilder()
    var streamError: String? = null
    client.streamEvents(ttsBenchmarkRequest(candidate, text))
        .catch { e -> streamError = e.message ?: "Stream error" }
        .collect { event ->
            when (event) {
                is InferenceEvent.Token -> {
                    if (firstAudio == 0L) {
                        firstAudio = System.currentTimeMillis()
                        onFirstAudio(start, firstAudio)
                    }
                    payload.append(event.text)
                }
                is InferenceEvent.Error -> streamError = event.message
                else -> {}
            }
        }
    val elapsedMs = System.currentTimeMillis() - start
    streamError?.let { throw IllegalStateException(it) }
    val wav = BenchmarkSpeech.wavFromPayload(payload.toString())
        ?: throw IllegalStateException("No audio returned by ${candidate.displayLabel}")
    val decoded = TtsAudioHelper.decodeWav(wav)
        ?: throw IllegalStateException("Unreadable WAV returned by ${candidate.displayLabel}")
    val audioMs = decoded.durationMs
    val file = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "benchmark_audio").apply { mkdirs() }
        File(dir, "tts_${UUID.randomUUID()}.wav").apply { writeBytes(wav) }
    }
    val rtf = BenchmarkSpeech.realTimeFactor(elapsedMs, audioMs)
    return TurnResult(
        prompt = text,
        response = String.format(Locale.US, "Audio %.1fs · RTF %.2f", audioMs / 1000.0, rtf),
        ttftMs = if (firstAudio > 0L) firstAudio - start else 0L,
        durationMs = elapsedMs,
        audioDurationMs = audioMs,
        realTimeFactor = rtf,
        audioPath = file.absolutePath,
    )
}
