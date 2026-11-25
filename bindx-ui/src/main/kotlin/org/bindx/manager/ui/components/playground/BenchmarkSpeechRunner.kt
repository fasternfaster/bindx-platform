package org.bindx.manager.ui.components.playground

import org.bindx.client.ui.playground.TtsAudioHelper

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
import org.bindx.core.TextPipeHelper
import org.bindx.runtime.common.audio.AudioDecoder
import org.bindx.runtime.common.audio.PlatformFileSpeechRecognizer
import org.bindx.runtime.common.audio.SpeechTextSanitizer
import org.bindx.runtime.common.audio.SpeechWords
import org.bindx.runtime.common.ui.TtsOptionsPrefs
import org.bindx.runtime.common.ui.TtsRuleOptions

/**
 * Text a TTS benchmark turn speaks. Auto loads that model's saved rules (and manifest preferences).
 * A shared preset or custom rules replace them for every model.
 */
internal fun ttsTextForBenchmark(
    context: Context,
    candidate: BenchmarkCandidate,
    raw: String,
    norm: BenchmarkTtsNorm,
): String {
    val perModel = TtsOptionsPrefs.load(
        context,
        candidate.model.id,
        TtsRuleOptions.preferredRules(candidate.model.ttsRules),
    )
    val options = norm.resolve(perModel)
    if (options.acronyms) SpeechWords.ensure(context)
    val text = raw.trim()
    if (!options.hasActiveRules()) return text
    return SpeechTextSanitizer.sanitizeForSpeech(text, options)
}

/** TTS request exactly as the TTS Playground sends it (voice rides in systemPrompt). */
internal fun ttsBenchmarkRequest(candidate: BenchmarkCandidate, text: String, maxTokens: Int = 2048) = InferenceRequest(
    requestId = UUID.randomUUID().toString(),
    prompt = text,
    systemPrompt = candidate.voiceId?.takeIf { it.isNotBlank() },
    modality = Modality.TTS,
    preferredModelId = candidate.model.id,
    executionMode = ExecutionMode.INTERACTIVE,
    allowWebApi = true,
    textParams = TextGenerationParams(maxTokens = maxTokens),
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
    audioDir: File = File(context.filesDir, "benchmark_audio"),
    maxTokens: Int = BenchmarkSettings().ttsMaxTokens,
    onFirstAudio: (startMs: Long, firstAudioMs: Long) -> Unit,
): TurnResult {
    val start = System.currentTimeMillis()
    var firstAudio = 0L
    val payload = StringBuilder()
    var streamError: String? = null
    var peakRssKb = 0L
    var generationMs = 0L
    client.streamEvents(ttsBenchmarkRequest(candidate, text, maxTokens))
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

                is InferenceEvent.Complete -> {
                    peakRssKb = event.stats?.peakRssKb ?: 0L
                    generationMs = event.stats?.generationMs ?: 0L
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
        val dir = audioDir.apply { mkdirs() }
        File(dir, "tts_${UUID.randomUUID()}.wav").apply { writeBytes(wav) }
    }
    // Generation-only RTF (no load or prompt read); n/a when the runtime did not report generation time.
    val rtf = BenchmarkSpeech.realTimeFactor(generationMs, audioMs)
    return TurnResult(
        prompt = text,
        response = String.format(Locale.US, "Audio %.1fs · RTF %s", audioMs / 1000.0, BenchmarkSpeech.rtfText(rtf)),
        ttftMs = if (firstAudio > 0L) firstAudio - start else 0L,
        durationMs = elapsedMs,
        audioDurationMs = audioMs,
        realTimeFactor = rtf,
        audioPath = file.absolutePath,
        peakRssKb = peakRssKb,
        generationMs = generationMs,
    )
}

/**
 * TTS benchmark turn for "Android Platform TextToSpeech": runs the OS engine in the Manager (not the runtime).
 * Peak RAM is not measured (shows "---"); Accel shows "Platform".
 */
internal suspend fun runPlatformTtsBenchmarkTurn(
    context: Context,
    tts: android.speech.tts.TextToSpeech,
    candidate: BenchmarkCandidate,
    text: String,
    audioDir: File = File(context.filesDir, "benchmark_audio"),
): TurnResult {
    val dir = audioDir.apply { mkdirs() }
    val s = PlatformTts.synthesize(tts, text, candidate.voiceId, File(dir, "tts_${UUID.randomUUID()}.wav"))
    // The OS engine reports no phases: RTF is the synthesize-to-file wall clock, labelled as such.
    val rtf = BenchmarkSpeech.realTimeFactor(s.totalMs, s.audioMs)
    return TurnResult(
        prompt = text,
        response = PlatformTts.describe(s),
        ttftMs = s.firstAudioMs,
        durationMs = s.totalMs,
        audioDurationMs = s.audioMs,
        realTimeFactor = rtf,
        audioPath = s.file.absolutePath,
        backend = PlatformTts.BACKEND,
        generationMs = s.totalMs,
    )
}

/**
 * STT request. Thinking is off: a speech-in transcript rejects a thinking block, and the daemon
 * forces that even if a hub tier is on. [maxTokens] is the longest transcript. [topK] and [topP]
 * are sent for speech-in. Large clips go over a pipe.
 */
internal fun sttBenchmarkRequest(
    candidate: BenchmarkCandidate,
    wav: ByteArray,
    maxTokens: Int = 512,
    topK: Int = BenchmarkSampling.TOP_K,
    topP: Float = BenchmarkSampling.TOP_P,
): InferenceRequest {
    val dataUri = AudioDecoder.encodeWavToDataUri(wav)
    val request = InferenceRequest(
        requestId = UUID.randomUUID().toString(),
        prompt = dataUri,
        modality = Modality.STT,
        preferredModelId = candidate.model.id,
        executionMode = ExecutionMode.INTERACTIVE,
        textParams = TextGenerationParams(
            maxTokens = maxTokens,
            thoughtTier = BenchmarkThought.wire("NONE"),
            maxThoughtTokens = 0,
            topK = topK,
            topP = topP,
        ),
        maxThoughtTokens = 0,
    )
    return if (dataUri.length > 64 * 1024) TextPipeHelper.createPipedRequest(request) else request
}

/**
 * STT benchmark turn for "Android Platform SpeechRecognizer": the clip's PCM goes into the on-device recognizer
 * through an API 33 audio-source pipe (no mic, no speaker). RTF = first byte written -> final result / clip length,
 * with the clip fed as [BenchmarkSpeech.PLATFORM_STT_FEED] (labelled). Unsupported device or recognizer error throws.
 */
internal suspend fun runPlatformSttBenchmarkTurn(
    context: Context,
    clip: BenchmarkClip,
    feed: PlatformFileSpeechRecognizer.Feed = BenchmarkSpeech.PLATFORM_STT_FEED,
): TurnResult {
    val wav = readClipWav(clip)
    val decoded = AudioDecoder.decodeWav(wav) ?: throw IllegalStateException("Test clip ${clip.name} is not a readable WAV")
    check(decoded.bitsPerSample == 16) { "Test clip ${clip.name} is ${decoded.bitsPerSample}-bit; the platform recognizer takes 16-bit PCM" }
    val r = PlatformFileSpeechRecognizer.transcribe(context, decoded.pcmData, decoded.sampleRate, decoded.channels, feed)
    return TurnResult(
        prompt = clip.label,
        expectedAnswer = clip.expectedTranscript,
        response = r.text,
        ttftMs = r.firstResultMs,
        durationMs = r.recognitionMs,
        audioDurationMs = clip.durationMs,
        realTimeFactor = BenchmarkSpeech.realTimeFactor(r.recognitionMs, clip.durationMs),
        wordErrorRate = BenchmarkSttInputs.wordErrorRate(clip.expectedTranscript, r.text),
        audioPath = clip.path,
        backend = PlatformTts.BACKEND,
        generationMs = r.recognitionMs,
    )
}

internal suspend fun readClipWav(clip: BenchmarkClip): ByteArray = withContext(Dispatchers.IO) {
    val f = File(clip.path)
    check(f.exists()) { "Test clip ${clip.name} is missing; remove it and add it again" }
    f.readBytes()
}

/**
 * One STT benchmark turn: transcribe [clip] and measure time to first token, total time,
 * real-time factor and (when an expected transcript is set) word error rate. Throws on an empty transcript.
 */
internal suspend fun runSttBenchmarkTurn(
    client: BindXClient,
    candidate: BenchmarkCandidate,
    clip: BenchmarkClip,
    maxTokens: Int = BenchmarkSettings().sttMaxTokens,
    topK: Int = BenchmarkSampling.TOP_K,
    topP: Float = BenchmarkSampling.TOP_P,
    onToken: (startMs: Long, firstTokenMs: Long, tokenCount: Int, transcript: String) -> Unit,
): TurnResult {
    val wav = readClipWav(clip)
    val start = System.currentTimeMillis()
    var firstToken = 0L
    var tokens = 0
    val transcript = StringBuilder()
    var streamError: String? = null
    var peakRssKb = 0L
    var generationMs = 0L
    client.streamEvents(sttBenchmarkRequest(candidate, wav, maxTokens, topK, topP))
        .catch { e -> streamError = e.message ?: "Stream error" }
        .collect { event ->
            when (event) {
                is InferenceEvent.Token -> {
                    if (firstToken == 0L) firstToken = System.currentTimeMillis()
                    tokens++
                    transcript.append(event.text)
                    onToken(start, firstToken, tokens, transcript.toString())
                }

                is InferenceEvent.Complete -> {
                    peakRssKb = event.stats?.peakRssKb ?: 0L
                    generationMs = event.stats?.generationMs ?: 0L
                }

                is InferenceEvent.Error -> streamError = event.message

                else -> {}
            }
        }
    val elapsedMs = System.currentTimeMillis() - start
    streamError?.let { throw IllegalStateException(it) }
    val text = transcript.toString().trim()
    check(text.isNotEmpty()) { "No transcript returned by ${candidate.displayLabel} for ${clip.name}" }
    return TurnResult(
        prompt = clip.label,
        expectedAnswer = clip.expectedTranscript,
        response = text,
        ttftMs = if (firstToken > 0L) firstToken - start else 0L,
        tokPerSec = if (elapsedMs > 0 && tokens > 0) tokens * 1000.0 / elapsedMs else 0.0,
        tokens = tokens,
        durationMs = elapsedMs,
        audioDurationMs = clip.durationMs,
        realTimeFactor = BenchmarkSpeech.realTimeFactor(generationMs, clip.durationMs),
        wordErrorRate = BenchmarkSttInputs.wordErrorRate(clip.expectedTranscript, text),
        // The input clip, so the results page can play it next to the transcript and WER.
        audioPath = clip.path,
        peakRssKb = peakRssKb,
        generationMs = generationMs,
    )
}
