package org.bindx.runtime.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.sqrt
import org.bindx.runtime.engine.worker.SpeechInTurn
import org.bindx.runtime.storage.SafModelLoader

/**
 * Lane 4 streaming-style speech-in for `.litertlm` models whose header declares an audio encoder.
 *
 * LiteRT-LM v0.19.1 does not expose an incremental audio-stream API (`Content.AudioBytes` takes
 * a complete WAV clip per turn). This engine buffers 16 kHz PCM from the Lane 4 ring and runs
 * pause-triggered phrase-flush transcription (250 ms speech + 600 ms pause) on a background
 * executor so clauses appear in the composer while the microphone stays open, with a 120 ms
 * speech-energy guard to skip silent/empty taps cleanly.
 */
class LiteRtLiveSttEngine(
    private val transcribeFn: (String, String?, List<AudioClip>, TokenListener) -> Boolean,
    private val ensureLoadedFn: (String?, Uri?) -> Boolean,
) : StreamingSttEngine {

    constructor(liteRt: LiteRtLlmEngine, context: Context) : this(
        transcribeFn = { prompt, system, clips, listener -> liteRt.transcribe(prompt, clips, listener, system) },
        ensureLoadedFn = { path, uri -> loadIntoEngine(liteRt, context, path, uri) },
    )

    override val routeName: String = "LiteRT Live Streaming STT"

    private val lock = Any()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "litert-live-stt").apply { isDaemon = true }
    }
    private val pendingFutures = ArrayList<Future<*>>()

    private val phraseChunks = ArrayList<FloatArray>()
    private var phraseSamples = 0
    private var phraseSpeechMs = 0
    private var phraseSilenceMs = 0

    private val transcript = StringBuilder()
    private var hasCommittedPhrase = false
    private var cancelled = false
    private var reason: String? = null

    override fun failureReason(): String? = synchronized(lock) { reason }

    override fun load(modelDir: String): Boolean {
        resetState(clearReason = true)
        return ensureLoadedFn(modelDir, null)
    }

    fun loadFromUri(uri: Uri, context: Context): Boolean {
        resetState(clearReason = true)
        return ensureLoadedFn(null, uri)
    }

    override fun feedPcm(samples: FloatArray): Long {
        if (samples.isEmpty()) return 0L
        var sumSq = 0.0
        for (s in samples) {
            val d = s.toDouble()
            sumSq += d * d
        }
        val rms = sqrt(sumSq / samples.size.toDouble())
        val chunkMs = samples.size * 1000 / AudioClip.SAMPLE_RATE

        var flushChunks: List<FloatArray>? = null
        var flushSamples = 0
        synchronized(lock) {
            if (cancelled) return 0L
            phraseChunks.add(samples.copyOf())
            phraseSamples += samples.size
            if (rms >= SPEECH_RMS_THRESHOLD) {
                phraseSpeechMs += chunkMs
                phraseSilenceMs = 0
            } else if (phraseSpeechMs >= PHRASE_MIN_SPEECH_MS) {
                phraseSilenceMs += chunkMs
            }
            if (phraseSpeechMs >= PHRASE_MIN_SPEECH_MS && phraseSilenceMs >= PHRASE_SILENCE_FLUSH_MS) {
                flushChunks = phraseChunks.toList()
                flushSamples = phraseSamples
                phraseChunks.clear()
                phraseSamples = 0
                phraseSpeechMs = 0
                phraseSilenceMs = 0
            }
        }
        flushChunks?.let { chunks ->
            if (flushSamples > 0) {
                submitPhrase(chunks, flushSamples)
            }
        }
        return samples.size.toLong()
    }

    override fun getPartial(): String = synchronized(lock) { transcript.toString().trim() }

    override fun inputFinished() {
        var tailChunks: List<FloatArray>? = null
        var tailSamples = 0
        var speechMs = 0
        val futuresToAwait: List<Future<*>>
        synchronized(lock) {
            if (!cancelled && phraseSamples > 0) {
                if (phraseSpeechMs >= MIN_FINAL_SPEECH_MS) {
                    tailChunks = phraseChunks.toList()
                    tailSamples = phraseSamples
                } else {
                    speechMs = phraseSpeechMs
                }
            }
            phraseChunks.clear()
            phraseSamples = 0
            phraseSpeechMs = 0
            phraseSilenceMs = 0
        }
        if (tailChunks != null && tailSamples > 0) {
            submitPhrase(tailChunks!!, tailSamples)
        } else if (speechMs in 0 until MIN_FINAL_SPEECH_MS) {
            runCatching { Log.i(TAG, "LITERT_LIVE_SILENT_SKIP speech_ms=$speechMs") }
        }
        synchronized(lock) {
            futuresToAwait = pendingFutures.toList()
        }
        for (f in futuresToAwait) {
            runCatching { f.get() }
        }
    }

    override fun reset() {
        resetState(clearReason = true)
    }

    override fun cancel() {
        val futuresToCancel: List<Future<*>>
        synchronized(lock) {
            cancelled = true
            phraseChunks.clear()
            phraseSamples = 0
            phraseSpeechMs = 0
            phraseSilenceMs = 0
            futuresToCancel = pendingFutures.toList()
            pendingFutures.clear()
        }
        for (f in futuresToCancel) {
            f.cancel(true)
        }
    }

    private fun resetState(clearReason: Boolean) {
        val futuresToCancel: List<Future<*>>
        synchronized(lock) {
            cancelled = false
            phraseChunks.clear()
            phraseSamples = 0
            phraseSpeechMs = 0
            phraseSilenceMs = 0
            transcript.setLength(0)
            hasCommittedPhrase = false
            if (clearReason) reason = null
            futuresToCancel = pendingFutures.toList()
            pendingFutures.clear()
        }
        for (f in futuresToCancel) {
            f.cancel(true)
        }
    }

    private fun submitPhrase(chunks: List<FloatArray>, totalSamples: Int) {
        synchronized(lock) {
            if (cancelled) return
            lateinit var future: Future<*>
            future = executor.submit {
                try {
                    transcribePhrase(chunks, totalSamples)
                } finally {
                    synchronized(lock) { pendingFutures.remove(future) }
                }
            }
            pendingFutures.add(future)
        }
    }

    private fun transcribePhrase(chunks: List<FloatArray>, totalSamples: Int) {
        synchronized(lock) {
            if (cancelled) return
        }
        val buffer = ByteBuffer.allocateDirect(totalSamples * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (chunk in chunks) {
            for (s in chunk) {
                buffer.putFloat(s)
            }
        }
        buffer.flip()
        val clip = AudioClip(buffer, totalSamples)
        val phraseOut = StringBuilder()
        var errorMsg: String? = null
        try {
            transcribeFn(
                SpeechInTurn.VERBATIM_USER_PROMPT,
                SpeechInTurn.VERBATIM_SYSTEM_PROMPT,
                listOf(clip),
                TokenListener { token ->
                    phraseOut.append(token)
                    synchronized(lock) { !cancelled }
                },
            )
        } catch (t: Throwable) {
            errorMsg = t.message ?: "LiteRT transcription failed"
            runCatching { Log.e(TAG, "LITERT_LIVE_PHRASE_ERR: $errorMsg", t) }
        }

        val cleaned = phraseOut.toString().trim()
        synchronized(lock) {
            if (cancelled) return
            if (cleaned.isNotEmpty()) {
                if (hasCommittedPhrase && transcript.isNotEmpty()) {
                    val lastChar = transcript[transcript.length - 1]
                    val firstChar = cleaned[0]
                    if (!lastChar.isWhitespace() && firstChar !in PUNCTUATION_PREFIXES) {
                        transcript.append(' ')
                    }
                }
                transcript.append(cleaned)
                hasCommittedPhrase = true
            } else if (!errorMsg.isNullOrBlank() && !hasCommittedPhrase) {
                reason = errorMsg
            }
        }
    }

    companion object {
        private const val TAG = "LiteRtLiveSttEngine"
        private const val SPEECH_RMS_THRESHOLD = 0.015
        private const val PHRASE_MIN_SPEECH_MS = 250
        private const val PHRASE_SILENCE_FLUSH_MS = 600
        private const val MIN_FINAL_SPEECH_MS = 120
        private val PUNCTUATION_PREFIXES = setOf('.', ',', '?', '!', ':', ';')

        private fun loadIntoEngine(
            liteRt: LiteRtLlmEngine,
            context: Context,
            path: String?,
            uri: Uri?,
        ): Boolean {
            if (liteRt.hearsAudio) return true
            val resolvedUri = uri ?: path?.let { p ->
                if (p.startsWith("content://") || p.startsWith("file://")) Uri.parse(p) else Uri.fromFile(File(p))
            } ?: return false
            val sizeBytes = if (resolvedUri.scheme == "file") {
                File(resolvedUri.path ?: "").length()
            } else {
                runCatching {
                    context.contentResolver.openFileDescriptor(resolvedUri, "r")?.use { it.statSize } ?: 0L
                }.getOrDefault(0L)
            }
            val fd = SafModelLoader(context).openNativeFd(resolvedUri)
            if (fd < 0) return false
            val loaded = liteRt.loadModel(fd, sizeBytes, EngineConfig(modelUri = resolvedUri.toString()))
            return loaded && liteRt.hearsAudio
        }
    }
}
