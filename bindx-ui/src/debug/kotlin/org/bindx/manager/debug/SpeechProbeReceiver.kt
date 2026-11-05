package org.bindx.manager.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkClip
import org.bindx.manager.ui.components.playground.BenchmarkSttInputs
import org.bindx.manager.ui.components.playground.PlatformTts
import org.bindx.manager.ui.components.playground.runPlatformSttBenchmarkTurn
import org.bindx.manager.ui.components.playground.runPlatformTtsBenchmarkTurn
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.audio.AudioDecoder
import org.bindx.runtime.common.audio.PlatformFileSpeechRecognizer

/**
 * Debug-only probe: runs the same platform TTS / STT benchmark turns the Benchmark tab runs and logs the numbers.
 * adb shell am broadcast -a org.bindx.manager.DEBUG_SPEECH_PROBE -p org.bindx.manager --es op tts --es text "Hello there."
 *   optional --es voice "<label or engine voice name>" (e.g. "Default (US)" as older saved benchmarks stored it)
 * adb shell am broadcast -a org.bindx.manager.DEBUG_SPEECH_PROBE -p org.bindx.manager --es op stt --es feed FAST --ei repeat 1
 * Logs under tag SpeechProbe.
 */
class SpeechProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        scope.launch {
            try {
                when (intent.getStringExtra("op")) {
                    "tts" -> tts(app, intent.getStringExtra("text") ?: "The quick brown fox jumps over the lazy dog.", intent.getStringExtra("voice"))

                    "stt" -> stt(
                        app,
                        PlatformFileSpeechRecognizer.Feed.valueOf(intent.getStringExtra("feed") ?: "FAST"),
                        intent.getIntExtra("repeat", 1).coerceIn(1, 10),
                    )

                    else -> Log.e(TAG, "PROBE_ERROR unknown op ${intent.getStringExtra("op")}")
                }
            } catch (e: Throwable) {
                Log.e(TAG, "PROBE_ERROR ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun tts(context: Context, text: String, voice: String?) {
        val model = PlaygroundModel(id = PlatformTts.MODEL_ID, displayName = "Android Platform TextToSpeech", modality = Modality.TTS, format = "PLATFORM")
        val engine = PlatformTts.open(context)
        try {
            val t = runPlatformTtsBenchmarkTurn(context, engine, BenchmarkCandidate(model, voiceId = voice), text)
            val bytes = File(t.audioPath!!).length()
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "PROBE_TTS voice=%s chars=%d genMs=%d firstAudioMs=%d audioMs=%d rtf=%.3f fileBytes=%d engine=%s",
                    voice, text.length, t.generationMs, t.ttftMs, t.audioDurationMs, t.realTimeFactor, bytes, engine.defaultEngine,
                ),
            )
        } finally {
            engine.shutdown()
        }
    }

    private suspend fun stt(context: Context, feed: PlatformFileSpeechRecognizer.Feed, repeat: Int) {
        var clip = BenchmarkSttInputs.importSample(context)
        if (repeat > 1) {
            // Test-only: the same real recording back to back, to exercise multi-segment sessions.
            val d = AudioDecoder.decodeWav(File(clip.path).readBytes())!!
            val pcm = ByteArray(d.pcmData.size * repeat).also { out -> repeat(repeat) { i -> d.pcmData.copyInto(out, i * d.pcmData.size) } }
            val f = File(File(clip.path).parentFile, "probe_x$repeat.wav").apply { writeBytes(AudioDecoder.wrapPcm16MonoWav(pcm, d.sampleRate)) }
            clip = BenchmarkClip("sample x$repeat", f.absolutePath, clip.durationMs * repeat, List(repeat) { clip.expectedTranscript }.joinToString(" "))
        }
        val t = runPlatformSttBenchmarkTurn(context, clip, feed)
        Log.i(
            TAG,
            String.format(
                Locale.US,
                "PROBE_STT feed=%s audioMs=%d recognitionMs=%d firstResultMs=%d rtf=%.3f wer=%s text=\"%s\"",
                feed, t.audioDurationMs, t.generationMs, t.ttftMs, t.realTimeFactor, t.wordErrorRate?.let { String.format(Locale.US, "%.3f", it) }, t.response,
            ),
        )
    }

    companion object {
        private const val TAG = "SpeechProbe"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
