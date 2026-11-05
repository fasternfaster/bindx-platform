package org.bindx.runtime.common.audio

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android's on-device SpeechRecognizer fed from PCM (a recorded clip) instead of the microphone.
 * - API 33+: RecognizerIntent.EXTRA_AUDIO_SOURCE (pipe) + channel count, encoding, sampling rate.
 * - Segmented session, so a clip with pauses is not cut at the first endpoint.
 * - No mic, no speaker. Missing API / recognizer / language fails with a specific message (no fallback).
 */
object PlatformFileSpeechRecognizer {
    private const val TAG = "PlatformFileStt"
    const val MIN_SDK = 33
    const val LANGUAGE = "en-US"

    /** Requested on every recognition: hypotheses arrive while the audio is still being fed. */
    const val PARTIAL_RESULTS = true

    /** How long a closed audio pipe waits for the recognizer's onError reason. */
    const val PIPE_ERROR_WAIT_MS = 3_000L

    /** STT mode shown for the platform recognizer, from [PARTIAL_RESULTS] (same values as the daemon's sttMode). */
    val STT_MODE: String get() = if (PARTIAL_RESULTS) "streaming" else "batch"

    /** How the clip is written into the recognizer's pipe. */
    enum class Feed(val label: String) {
        /** 20 ms chunks on a real-time clock, as a microphone would deliver them. RTF is ~1 or more by construction. */
        REAL_TIME("fed in real time"),

        /** As fast as the recognizer reads the pipe (it blocks when full). */
        FAST("fed as fast as read"),
    }

    data class Result(
        val text: String,
        val audioMs: Long,
        /** First byte written -> final result (session end). */
        val recognitionMs: Long,
        /** First byte written -> last byte written. */
        val feedMs: Long,
        /** First byte written -> first partial or segment; 0 when none came. */
        val firstResultMs: Long,
        val segments: Int,
        val feed: Feed,
    )

    /** Why file recognition cannot run, or null. */
    fun unsupportedReason(sdkInt: Int, onDeviceAvailable: Boolean): String? = when {
        sdkInt < MIN_SDK ->
            "Android Platform STT from a recording needs Android 13 (API 33) RecognizerIntent.EXTRA_AUDIO_SOURCE; this device runs API $sdkInt"

        !onDeviceAvailable ->
            "No on-device Android SpeechRecognizer on this device (SpeechRecognizer.isOnDeviceRecognitionAvailable = false); " +
                "the cloud recognizer is not benchmarked"

        else -> null
    }

    /** Readable SpeechRecognizer error code. */
    fun errorName(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NETWORK -> "ERROR_NETWORK"
        SpeechRecognizer.ERROR_AUDIO -> "ERROR_AUDIO"
        SpeechRecognizer.ERROR_SERVER -> "ERROR_SERVER"
        SpeechRecognizer.ERROR_CLIENT -> "ERROR_CLIENT"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ERROR_SPEECH_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "ERROR_NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ERROR_RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ERROR_INSUFFICIENT_PERMISSIONS"
        10 -> "ERROR_TOO_MANY_REQUESTS"
        11 -> "ERROR_SERVER_DISCONNECTED"
        12 -> "ERROR_LANGUAGE_NOT_SUPPORTED"
        13 -> "ERROR_LANGUAGE_UNAVAILABLE"
        14 -> "ERROR_CANNOT_CHECK_SUPPORT"
        15 -> "ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS"
        else -> "error $code"
    }

    /** True when [tags] (BCP-47) holds [language], matching case-insensitively and with '_' or '-'. */
    fun hasLanguage(tags: Collection<String>, language: String): Boolean {
        val want = language.replace('_', '-').lowercase()
        return tags.any { it.replace('_', '-').lowercase() == want }
    }

    /** Joins segment transcripts in order, single-spaced. */
    fun joinSegments(segments: List<String>): String = segments.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * Transcribes 16-bit PCM [pcm] ([sampleRate] Hz, [channels]) with the on-device recognizer.
     * Throws IllegalStateException with a specific reason on any unsupported step or recognizer error.
     */
    @SuppressLint("NewApi")
    suspend fun transcribe(
        context: Context,
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int,
        feed: Feed,
        language: String = LANGUAGE,
    ): Result {
        val sdk = Build.VERSION.SDK_INT
        val onDevice = sdk >= MIN_SDK && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        unsupportedReason(sdk, onDevice)?.let { throw IllegalStateException(it) }
        check(pcm.isNotEmpty()) { "Clip has no audio samples" }
        val bytesPerSec = sampleRate.toLong() * channels * 2
        val audioMs = pcm.size * 1000L / bytesPerSec
        val app = context.applicationContext

        val recognizer = withContext(Dispatchers.Main) { SpeechRecognizer.createOnDeviceSpeechRecognizer(app) }
        val pipe = ParcelFileDescriptor.createPipe()
        val readFd = pipe[0]
        val writeFd = pipe[1]
        try {
            checkLanguage(recognizer, language)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, PARTIAL_RESULTS)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readFd)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, channels)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, sampleRate)
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            }
            val segments = mutableListOf<String>()
            val done = CompletableDeferred<String>()
            var firstResultAt = 0L
            val pipeClosedRef = java.util.concurrent.atomic.AtomicReference<String?>(null)
            val listener = object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    runCatching { readFd.close() }
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {
                    if (firstResultAt == 0L && best(partialResults).isNotBlank()) firstResultAt = SystemClock.elapsedRealtime()
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onSegmentResults(segmentResults: Bundle) {
                    val text = best(segmentResults)
                    if (firstResultAt == 0L && text.isNotBlank()) firstResultAt = SystemClock.elapsedRealtime()
                    segments += text
                }
                override fun onEndOfSegmentedSession() {
                    done.complete(joinSegments(segments))
                }
                override fun onResults(results: Bundle?) {
                    segments += best(results)
                    done.complete(joinSegments(segments))
                }
                override fun onError(error: Int) {
                    val pipe = pipeClosedRef.get()?.let { " ($it)" }.orEmpty()
                    done.completeExceptionally(
                        IllegalStateException("Android on-device SpeechRecognizer failed: ${errorName(error)} ($error)$pipe"),
                    )
                }
            }
            var firstByteAt = 0L
            var lastByteAt = 0L
            val text = coroutineScope {
                withContext(Dispatchers.Main) {
                    recognizer.setRecognitionListener(listener)
                    recognizer.startListening(intent)
                }
                // startListening only posts to the main looper; the intent (and this fd) is parceled later.
                // Closing the read end here made that parcel fail with "Bad file descriptor" (ERROR_CLIENT).
                // It is closed once the service is ready (it then holds its own dup) or in finally.
                val writer = launch(Dispatchers.IO) {
                    FileOutputStream(writeFd.fileDescriptor).use { out ->
                        val chunk = (bytesPerSec / 50).toInt() // 20 ms
                        var off = 0
                        firstByteAt = SystemClock.elapsedRealtime()
                        while (off < pcm.size && !done.isCompleted) {
                            val n = minOf(chunk, pcm.size - off)
                            try {
                                out.write(pcm, off, n)
                            } catch (e: IOException) {
                                if (done.isCompleted) break
                                // The recognizer closes the pipe when it rejects the session; its onError carries the reason.
                                val closed = "Recognizer closed the audio pipe after ${off * 1000L / bytesPerSec} ms: ${e.message}"
                                pipeClosedRef.set(closed)
                                if (withTimeoutOrNull(PIPE_ERROR_WAIT_MS) { runCatching { done.await() } } == null) {
                                    done.completeExceptionally(IllegalStateException("$closed; no recognizer error within $PIPE_ERROR_WAIT_MS ms"))
                                }
                                break
                            }
                            off += n
                            if (feed == Feed.REAL_TIME) {
                                val due = firstByteAt + off * 1000L / bytesPerSec
                                val wait = due - SystemClock.elapsedRealtime()
                                if (wait > 0) Thread.sleep(wait)
                            }
                        }
                        lastByteAt = SystemClock.elapsedRealtime()
                    }
                    writeFd.close()
                }
                val timeoutMs = audioMs * 3 + 30_000L
                val out = withTimeoutOrNull(timeoutMs) { done.await() }
                writer.cancel()
                out ?: throw IllegalStateException(
                    "Android on-device SpeechRecognizer gave no final result within ${timeoutMs / 1000} s for a ${audioMs / 1000.0} s clip",
                )
            }
            val endAt = SystemClock.elapsedRealtime()
            check(text.isNotBlank()) { "Android on-device SpeechRecognizer returned an empty transcript" }
            return Result(
                text = text,
                audioMs = audioMs,
                recognitionMs = endAt - firstByteAt,
                feedMs = (lastByteAt.takeIf { it > 0 } ?: endAt) - firstByteAt,
                firstResultMs = if (firstResultAt > 0) firstResultAt - firstByteAt else 0L,
                segments = segments.count { it.isNotBlank() },
                feed = feed,
            )
        } finally {
            runCatching { readFd.close() }
            runCatching { writeFd.close() }
            withContext(Dispatchers.Main) {
                runCatching { recognizer.cancel() }
                runCatching { recognizer.destroy() }
            }
        }
    }

    private fun best(b: Bundle?): String = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    /** API 33 checkRecognitionSupport: the language must be installed on device. Cannot-check is logged, not hidden. */
    @SuppressLint("NewApi")
    private suspend fun checkLanguage(recognizer: SpeechRecognizer, language: String) {
        val probe = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        val support = withTimeoutOrNull(10_000L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<RecognitionSupport?> { cont ->
                    val direct = Executor { it.run() }
                    recognizer.checkRecognitionSupport(
                        probe,
                        direct,
                        object : RecognitionSupportCallback {
                            override fun onSupportResult(s: RecognitionSupport) {
                                if (cont.isActive) cont.resume(s)
                            }
                            override fun onError(error: Int) {
                                if (!cont.isActive) return
                                if (error == 14) {
                                    Log.w(TAG, "checkRecognitionSupport: ERROR_CANNOT_CHECK_SUPPORT; recognition decides")
                                    cont.resume(null)
                                } else {
                                    cont.resumeWithException(IllegalStateException("Android on-device SpeechRecognizer support check failed: ${errorName(error)} ($error)"))
                                }
                            }
                        },
                    )
                }
            }
        }
        if (support == null) return
        Log.i(TAG, "support installed=${support.installedOnDeviceLanguages} pending=${support.pendingOnDeviceLanguages} supported=${support.supportedOnDeviceLanguages}")
        if (!hasLanguage(support.installedOnDeviceLanguages, language)) {
            val pending = hasLanguage(support.pendingOnDeviceLanguages, language)
            throw IllegalStateException(
                if (pending) {
                    "Android on-device speech model for $language is still downloading; try again when it is installed"
                } else {
                    "Android on-device speech model for $language is not installed (installed: ${support.installedOnDeviceLanguages.ifEmpty { listOf("none") }.joinToString()})"
                },
            )
        }
    }
}
