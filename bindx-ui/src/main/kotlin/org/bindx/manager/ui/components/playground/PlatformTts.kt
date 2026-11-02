package org.bindx.manager.ui.components.playground

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android's own TextToSpeech engine ("Android Platform TextToSpeech"). It is part of the OS, not a BindX runtime
 * voice, so the Manager runs it directly (synthesizeToFile) instead of sending a request to the runtime.
 * Engine init failure, a missing voice, an engine error or unreadable audio fail with a clear message.
 */
object PlatformTts {
    const val MODEL_ID = "platform-text-to-speech"
    const val DEFAULT_VOICE = "System default"
    const val BACKEND = "Platform"
    const val SYNTH_TIMEOUT_MS = 120_000L

    fun isPlatform(modelId: String?): Boolean = modelId == MODEL_ID

    /** Engine voices offered for selection: system default first, then local (installed, offline) voices A-Z. */
    data class VoiceInfo(val name: String, val networkRequired: Boolean, val notInstalled: Boolean)

    fun voiceNames(voices: Collection<VoiceInfo>): List<String> =
        listOf(DEFAULT_VOICE) + voices.filter { !it.networkRequired && !it.notInstalled }.map { it.name }.distinct().sorted()

    /**
     * Time to first audio: first audio chunk (onAudioAvailable) when the engine reports it, else synthesis begin
     * (onBeginSynthesis), else onStart. 0 when none fired. Returns (ms, source).
     */
    fun firstAudio(startMs: Long, audioAt: Long, beginAt: Long, startAt: Long): Pair<Long, String> = when {
        audioAt > 0L -> (audioAt - startMs) to "onAudioAvailable"
        beginAt > 0L -> (beginAt - startMs) to "onBeginSynthesis"
        startAt > 0L -> (startAt - startMs) to "onStart"
        else -> 0L to "none"
    }

    /** Opens the engine; throws when it does not initialise (no TTS engine, or it failed). */
    suspend fun open(context: Context): TextToSpeech = withContext(Dispatchers.Main) {
        var created: TextToSpeech? = null
        val status = withTimeoutOrNull(15_000L) {
            suspendCancellableCoroutine { cont ->
                created = TextToSpeech(context.applicationContext) { s -> if (cont.isActive) cont.resume(s) }
                cont.invokeOnCancellation { created?.shutdown() }
            }
        }
        val tts = created!!
        if (status == null) {
            tts.shutdown()
            throw IllegalStateException("Android TextToSpeech engine did not initialize within 15 s")
        }
        if (status != TextToSpeech.SUCCESS) {
            tts.shutdown()
            throw IllegalStateException("Android TextToSpeech engine failed to initialize (status $status). Is a TTS engine installed and enabled?")
        }
        tts
    }

    fun voices(tts: TextToSpeech): List<String> = voiceNames(
        tts.voices.orEmpty().map { v ->
            VoiceInfo(
                v.name,
                v.isNetworkConnectionRequired,
                v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true,
            )
        },
    )

    data class Synth(val file: File, val firstAudioMs: Long, val firstAudioSource: String, val totalMs: Long, val audioMs: Long)

    /** Synthesizes [text] with [voice] into [outFile] and measures it. */
    suspend fun synthesize(
        tts: TextToSpeech,
        text: String,
        voice: String?,
        outFile: File,
    ): Synth {
        val max = TextToSpeech.getMaxSpeechInputLength()
        check(text.length <= max) { "Text is ${text.length} characters; the Android TTS engine accepts at most $max" }
        withContext(Dispatchers.Main) {
            if (voice.isNullOrBlank() || voice == DEFAULT_VOICE) {
                tts.defaultVoice?.let { tts.voice = it }
            } else {
                val v = tts.voices.orEmpty().find { it.name == voice }
                    ?: throw IllegalStateException("Platform voice '$voice' is not available in the Android TTS engine")
                check(tts.setVoice(v) == TextToSpeech.SUCCESS) { "Android TTS engine refused voice '$voice'" }
            }
        }
        val id = UUID.randomUUID().toString()
        // Listener callbacks arrive on engine binder threads.
        val startAt = AtomicLong(0L)
        val beginAt = AtomicLong(0L)
        val audioAt = AtomicLong(0L)
        val start = System.currentTimeMillis()
        withTimeoutOrNull(SYNTH_TIMEOUT_MS) {
            suspendCancellableCoroutine<Unit> { cont ->
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        startAt.compareAndSet(0L, System.currentTimeMillis())
                    }

                    override fun onBeginSynthesis(utteranceId: String?, sampleRateInHz: Int, audioFormat: Int, channelCount: Int) {
                        beginAt.compareAndSet(0L, System.currentTimeMillis())
                    }

                    override fun onAudioAvailable(utteranceId: String?, audio: ByteArray?) {
                        audioAt.compareAndSet(0L, System.currentTimeMillis())
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == id && cont.isActive) cont.resume(Unit)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        onError(utteranceId, -1)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId == id && cont.isActive) {
                            cont.resumeWithException(IllegalStateException("Android TTS engine error $errorCode"))
                        }
                    }
                })
                val queued = tts.synthesizeToFile(text, Bundle(), outFile, id)
                if (queued != TextToSpeech.SUCCESS && cont.isActive) {
                    cont.resumeWithException(IllegalStateException("Android TTS engine rejected the request ($queued)"))
                }
                cont.invokeOnCancellation { tts.stop() }
            }
        } ?: run {
            tts.stop()
            throw IllegalStateException("Android TTS engine did not finish within ${SYNTH_TIMEOUT_MS / 1000} s")
        }
        val totalMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
        val bytes = withContext(Dispatchers.IO) { outFile.readBytes() }
        val decoded = TtsAudioHelper.decodeWav(bytes)
            ?: throw IllegalStateException("Android TTS engine wrote no readable WAV audio")
        check(decoded.durationMs > 0) { "Android TTS engine produced no audio" }
        val (firstMs, source) = firstAudio(start, audioAt.get(), beginAt.get(), startAt.get())
        return Synth(outFile, firstMs, source, totalMs, decoded.durationMs)
    }

    fun describe(s: Synth): String =
        String.format(Locale.US, "Audio %.1fs \u00B7 RTF (synth-to-file) %.2f", s.audioMs / 1000.0, BenchmarkSpeech.realTimeFactor(s.totalMs, s.audioMs))
}
