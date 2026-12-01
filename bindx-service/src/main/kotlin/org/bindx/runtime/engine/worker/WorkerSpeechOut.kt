package org.bindx.runtime.engine.worker

import android.util.Log
import kotlin.coroutines.cancellation.CancellationException
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.engine.HardwareAssetMatrix
import org.bindx.runtime.engine.LlamaEngine
import org.bindx.runtime.storage.Lfm3DepthManifest
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.json.JSONObject

// LFM3 speech-out turn on the resident text model (split from WorkerTextTurn, Sprint 26).

/**
 * LFM3 speech-out on the resident text model (counted once: chat, speech-in and speech-out share the
 * weights). Speech runs on its own llama context, so this turn does not save or clear the chat KV.
 * When a text reply is in flight the two calls take turns at a sentence boundary. WAV bytes go to the
 * client as `data:audio/wav;base64,` on Lane 2 as each chunk is decoded, the same URI Piper and Phonon
 * use. The cache file is the returned WAV with concrete RIFF sizes.
 */
internal fun WorkerTextTurn.speakOut(
    request: InferenceRequest,
    llama: LlamaEngine,
    text: String,
    voiceId: String?,
    spec: WorkerLoadSpec,
    pipe: TokenPipeWriter,
    events: WorkerTurnEvents,
    started: Long,
    cold: Boolean,
    loadDurationMs: Long,
    isCancelled: () -> Boolean,
) {
    val voice = try {
        Lfm3Voice.parse(voiceId)
    } catch (e: IllegalArgumentException) {
        fail(pipe, events, BindXError.ERROR_BAD_REQUEST, e.message ?: "Unknown LFM3 voice")
        return
    }
    val depth = Lfm3DepthManifest.resolve(
        spec.modelUri,
        ModelTuningPrefs.ttsBackendOverride(ModelTuningPrefs.prefs(context), spec.modelId),
        HardwareAssetMatrix.getSocModel(),
        context,
    )
    llama.prepareSpeechDepth(depth)
    Log.i(
        tag,
        "LFM3_DEPTH prepare backend=${depth.backend} wrapper=${depth.wrapper?.absolutePath ?: "-"} err=${depth.error ?: "-"}",
    )
    val genStarted = System.currentTimeMillis()
    emit(events, InferenceStatus.GENERATING, spec, "", "", started)
    // Ceiling for one sentence. The native loop does not stop the turn when sentences add past this.
    val maxFrames = Lfm3Voice.maxFrames(text)
    Log.i(tag, "TEST_LFM3_TTS_WORKER model=${spec.modelId} voice=${voice.id} chars=${text.length} maxFrames=$maxFrames chatTurns=${slots.activeTurns.size}")
    var frames = 0
    var chunks = 0
    var prefixSent = false
    var staged = ByteArray(0)
    var firstAudioAt = 0L
    val wav = try {
        llama.speechOut(
            text,
            voice.locale,
            voice.gender,
            maxFrames,
            -1,
            object : LlamaEngine.SpeechOutProgress {
                override fun onFrame(n: Int): Boolean {
                    frames = n
                    return !isCancelled()
                }

                override fun onPcm(pcm: ByteArray, sampleRate: Int): Boolean {
                    if (isCancelled()) return false
                    if (pcm.isEmpty() || sampleRate <= 0) return true
                    if (firstAudioAt == 0L) firstAudioAt = System.currentTimeMillis()
                    if (!prefixSent) {
                        pipe.writeLane2("data:audio/wav;base64,")
                        chunks++
                        prefixSent = true
                    }
                    val merged = if (staged.isEmpty()) pcm else staged + pcm
                    val usable = merged.size - merged.size % 3
                    if (usable > 0) {
                        val slice = if (usable == merged.size) merged else merged.copyOf(usable)
                        pipe.writeLane2(
                            android.util.Base64.encodeToString(
                                slice,
                                android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING,
                            ),
                        )
                        chunks++
                    }
                    staged = if (usable == merged.size) ByteArray(0) else merged.copyOfRange(usable, merged.size)
                    return true
                }
            },
        )
    } catch (e: IllegalStateException) {
        if (isCancelled()) throw CancellationException("Speech-out stopped by user")
        Log.e(tag, "TEST_LFM3_TTS_FAIL ${e.message}")
        fail(pipe, events, BindXError.ERROR_INTERNAL, e.message ?: "LFM3 speech-out failed")
        return
    }
    if (staged.isNotEmpty()) {
        pipe.writeLane2(android.util.Base64.encodeToString(staged, android.util.Base64.NO_WRAP))
        chunks++
    }
    val phases = llama.speechOutTimings()
    val file = java.io.File(context.cacheDir, "lfm3_tts_${request.requestId.take(40).replace(Regex("[^A-Za-z0-9_-]"), "_")}.wav")
    file.writeBytes(wav)
    val durationMs = (System.currentTimeMillis() - genStarted).coerceAtLeast(1L)
    val ttftMs = if (firstAudioAt > 0L) (firstAudioAt - genStarted).coerceAtLeast(1L) else durationMs
    val audioMs = ((wav.size - 44).coerceAtLeast(0) / 2) * 1000L / 24000L
    Log.i(tag, "TEST_LFM3_TTS_DONE voice=${voice.id} frames=$frames wavBytes=${wav.size} audioMs=$audioMs genMs=$durationMs ttftMs=$ttftMs promptMs=${phases.promptMs} framesMs=${phases.generationMs} file=${file.absolutePath}")
    emit(events, InferenceStatus.IDLE, spec, "", "", started)
    pipe.close()
    val promptTokens = llama.countTokens(text).coerceAtLeast(1)
    val audit = JSONObject()
        .put("responseText", "[LFM3 speech-out ${voice.id}: $audioMs ms, $frames frames]")
        .put("audioFile", file.absolutePath)
        .put("audioBytes", wav.size.toLong())
        .put("completionTokens", frames.coerceAtLeast(1))
        .put("finishReason", "STOP")
        .put("loadDurationMs", loadDurationMs)
        .put("ttftMs", ttftMs)
        .put("prefillMs", phases.promptMs)
        .put("generationMs", phases.generationMs.coerceAtLeast(1L))
        .put("coldLoad", cold)
        .put("voice", voice.id)
        .toString()
    events.onFinished(chunks, promptTokens, durationMs, audit)
}
