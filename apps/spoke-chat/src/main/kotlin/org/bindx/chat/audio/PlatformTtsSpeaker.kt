package org.bindx.chat.audio

import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

// Platform TextToSpeech output for TtsPlayback (split from TtsPlayback.kt, Sprint 26).

internal suspend fun TtsPlayback.speakChunkWithPlatformTtsAndAwait(text: String, generation: Long) {
    if (generation != ttsGeneration) return
    val tts = textToSpeech ?: return
    if (!isTtsInitialized) return

    // Adapt language based on character script (VOICE-04)
    val locale = SpeechTextSanitizer.detectLanguageLocale(text)
    try {
        val avail = tts.isLanguageAvailable(locale)
        if (avail >= TextToSpeech.LANG_AVAILABLE) {
            tts.language = locale
        } else {
            tts.language = Locale.US
        }
    } catch (_: Exception) {}

    suspendCancellableCoroutine { cont ->
        val utteranceId = "chunk_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(6)}"
        val listener = object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                if (id == utteranceId) {
                    isTtsPlaying = true
                    isTtsPaused = false
                    notifyPlayback(TtsPlaybackState.PLAYING)
                    host.onTtsPlaybackStarted()
                }
            }

            override fun onDone(id: String?) {
                if (id == utteranceId && cont.isActive) {
                    cont.resume(Unit)
                }
            }

            override fun onError(id: String?) {
                if (id == utteranceId && cont.isActive) {
                    cont.resume(Unit)
                }
            }
        }
        tts.setOnUtteranceProgressListener(listener)
        cont.invokeOnCancellation {
            try {
                tts.stop()
            } catch (_: Exception) {}
        }
        host.requestTtsAudioFocus()
        try {
            tts.setSpeechRate(activePlaybackSpeed)
        } catch (_: Exception) {}
        val res = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (res != TextToSpeech.SUCCESS && cont.isActive) {
            cont.resume(Unit)
        }
    }
}

internal fun TtsPlayback.speakWithPlatformTts(cleanText: String, onDone: (() -> Unit)?) {
    val generation = ttsGeneration
    synchronized(host.lock) {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.reset()
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
    }

    if (!isTtsInitialized || textToSpeech == null) {
        host.onError("Text-to-speech engine is not ready.")
        finishPlayback(onDone)
        return
    }

    val utteranceId = "utterance_${System.currentTimeMillis()}"
    val t0 = System.currentTimeMillis()
    isTtsPlaying = true
    isTtsPaused = false
    notifyPlayback(TtsPlaybackState.PLAYING)

    textToSpeech?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
        override fun onStart(id: String?) {
            if (generation != ttsGeneration) return
            isTtsPlaying = true
            isTtsPaused = false
            notifyPlayback(TtsPlaybackState.PLAYING)
            host.onTtsPlaybackStarted()
            val latency = System.currentTimeMillis() - t0
            Log.i(TAG, "Platform TextToSpeech playback started (audio generation latency: ${latency}ms)")
        }

        override fun onDone(id: String?) {
            if (generation != ttsGeneration) return
            host.stopBargeInMonitor()
            isTtsPlaying = false
            isTtsPaused = false
            host.abandonTtsAudioFocus()
            notifyPlayback(TtsPlaybackState.IDLE)
            Log.i(TAG, "Platform TextToSpeech playback completed.")
            onDone?.invoke()
            if (host.isContinuousMode) {
                host.startListeningAfterDelay()
            }
        }

        override fun onError(id: String?) {
            if (generation != ttsGeneration) return
            Log.w(TAG, "Platform TextToSpeech playback encountered an error.")
            finishPlayback(onDone)
        }
    })

    host.requestTtsAudioFocus()
    try {
        textToSpeech?.setSpeechRate(activePlaybackSpeed)
    } catch (_: Exception) {}
    textToSpeech?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
}
