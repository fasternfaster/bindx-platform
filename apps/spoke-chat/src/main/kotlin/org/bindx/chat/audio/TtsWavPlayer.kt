package org.bindx.chat.audio

import android.media.MediaPlayer
import android.util.Base64
import android.util.Log
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.bindx.audio.duplex.SonicTimeStretcher
import org.bindx.audio.duplex.VoipSessionManager
import org.bindx.audio.duplex.concreteWavSizes

// WAV playback for TtsPlayback (split from TtsPlayback.kt, Sprint 26).

internal suspend fun TtsPlayback.playWavDataUri(
    dataUri: String,
    onDone: (() -> Unit)?,
    generation: Long = ttsGeneration,
    awaitCompletion: Boolean = false,
) {
    if (generation != ttsGeneration) {
        Log.i(TAG, "Skip playWav for stale gen=$generation current=$ttsGeneration")
        return
    }
    try {
        val base64Data = dataUri.substringAfter("base64,")
        val audioBytes = concreteWavSizes(Base64.decode(base64Data, Base64.DEFAULT))
        if (audioBytes.size < 44) {
            throw IllegalStateException("TTS WAV too small (${audioBytes.size} bytes); refusing to play (possible OOM/corrupt synth)")
        }
        val tempFile = File.createTempFile("tts_neural_", ".wav", context.cacheDir)
        tempFile.writeBytes(audioBytes)

        if (generation != ttsGeneration) {
            tempFile.delete()
            return
        }

        lastWavFile?.takeIf { it != tempFile && it.parentFile?.name != "tts_utterance_cache" }?.delete()
        lastWavFile = tempFile
        Log.i(TAG, "Playing on-device neural WAV audio (${audioBytes.size} bytes)")
        Log.i(
            TAG,
            "TEST_CHAT_TTS_SUCCESS: session=$host.auditSessionId bytes=${audioBytes.size}",
        )
        if (awaitCompletion) {
            playWavAndAwait(tempFile, onDone, generation)
        } else {
            startMediaPlayer(tempFile, onDone, generation)
        }
    } catch (e: Exception) {
        Log.e(TAG, "MediaPlayer failed: ${e.message}")
        finishPlayback(onDone)
    }
}

/**
 * Play a WAV file through the VoIP [AudioTrack] (VOICE-01). Returns false to fall back to MediaPlayer.
 */
internal suspend fun TtsPlayback.playWavViaVoipTrack(file: File, generation: Long): Boolean {
    if (generation != ttsGeneration) return true
    // Transcript speaker-icon replay must stay on MediaPlayer (VOICE-01 replay isolation).
    if (!host.isContinuousMode) return false
    val bytes = try {
        file.readBytes()
    } catch (e: Exception) {
        Log.w(TAG, "read WAV failed: ${e.message}")
        return false
    }
    val decoded = VoipSessionManager.decodeWavPcm16Mono(bytes) ?: return false
    val (rawPcm, rate) = decoded
    val pcm = if (rate == VoipSessionManager.SAMPLE_RATE) {
        rawPcm
    } else {
        Log.i(TAG, "Resampling TTS WAV $rate Hz -> ${VoipSessionManager.SAMPLE_RATE} Hz for VoIP AudioTrack")
        VoipSessionManager.resamplePcm16Mono(rawPcm, rate)
    }
    val session = try {
        host.ensureVoipSession()
    } catch (e: Exception) {
        Log.w(TAG, "ensureVoipSession threw: ${e.message}")
        null
    } ?: return false
    return withContext(Dispatchers.IO) {
        try {
            host.requestTtsAudioFocus()
            isTtsPlaying = true
            isTtsPaused = false
            notifyPlayback(TtsPlaybackState.PLAYING)
            host.onTtsPlaybackStarted()
            val speed = activePlaybackSpeed
            val outputPcm = if (SonicTimeStretcher.isBypassed(speed)) {
                pcm
            } else {
                SonicTimeStretcher(VoipSessionManager.SAMPLE_RATE, 1, speed).use { sonic ->
                    sonic.writePcm16(pcm) + sonic.flushPcm16()
                }
            }
            Log.i(TAG, "Playing neural TTS via VoIP AudioTrack (${outputPcm.size} bytes PCM, speed=$speed)")
            val written = session.writePcm16(outputPcm)
            if (written <= 0) {
                Log.w(TAG, "AudioTrack write failed ($written)")
                return@withContext false
            }
            // Brief settle so the last buffer drains completely through the speaker
            kotlinx.coroutines.delay(200)
            true
        } catch (e: Exception) {
            Log.w(TAG, "VoIP AudioTrack play failed: ${e.message}")
            false
        }
    }
}

internal suspend fun TtsPlayback.playWavAndAwait(file: File, onDone: (() -> Unit)?, generation: Long) {
    if (generation != ttsGeneration) return
    if (playWavViaVoipTrack(file, generation)) {
        // Mid-utterance chunks: keep isTtsPlaying; final onDone tears down.
        if (onDone != null) {
            isTtsPlaying = false
            isTtsPaused = false
            host.abandonTtsAudioFocus()
            notifyPlayback(TtsPlaybackState.IDLE)
            onDone.invoke()
            if (host.isContinuousMode) host.startListeningAfterDelay()
        }
        return
    }
    suspendCancellableCoroutine { cont ->
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {}
        val player = MediaPlayer()
        mediaPlayer = player
        host.applyPlaybackAudioAttributes(player)
        player.setDataSource(file.absolutePath)
        player.setOnCompletionListener {
            if (generation != ttsGeneration) return@setOnCompletionListener
            // Keep isTtsPlaying across mid-utterance sentence chunks so VAD stays armed.
            // Final onDone tears down focus / monitor.
            if (onDone != null) {
                isTtsPlaying = false
                isTtsPaused = false
                host.stopBargeInMonitor()
                host.abandonTtsAudioFocus()
                notifyPlayback(TtsPlaybackState.IDLE)
                onDone.invoke()
                if (host.isContinuousMode) host.startListeningAfterDelay()
            }
            if (cont.isActive) cont.resume(Unit)
        }
        player.setOnErrorListener { _, what, extra ->
            if (generation != ttsGeneration) return@setOnErrorListener true
            Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
            finishPlayback(onDone)
            if (cont.isActive) cont.resume(Unit)
            true
        }
        cont.invokeOnCancellation {
            try {
                player.setOnCompletionListener(null)
                player.setOnErrorListener(null)
                player.stop()
                player.reset()
                player.release()
            } catch (_: Exception) {}
            if (mediaPlayer === player) mediaPlayer = null
        }
        try {
            host.requestTtsAudioFocus()
            player.prepare()
            host.applyBargeInDuck(player)
            player.start()
            isTtsPlaying = true
            isTtsPaused = false
            notifyPlayback(TtsPlaybackState.PLAYING)
            host.onTtsPlaybackStarted()
        } catch (e: Exception) {
            finishPlayback(onDone)
            if (cont.isActive) cont.resumeWith(Result.failure(e))
        }
    }
}

internal fun TtsPlayback.startMediaPlayer(file: File, onDone: (() -> Unit)?, generation: Long) {
    if (generation != ttsGeneration) return
    try {
        mediaPlayer?.release()
    } catch (_: Exception) {}
    host.requestTtsAudioFocus()
    mediaPlayer = MediaPlayer().apply {
        host.applyPlaybackAudioAttributes(this)
        setDataSource(file.absolutePath)
        setOnCompletionListener {
            if (generation != ttsGeneration) return@setOnCompletionListener
            host.stopBargeInMonitor()
            isTtsPlaying = false
            isTtsPaused = false
            host.abandonTtsAudioFocus()
            notifyPlayback(TtsPlaybackState.IDLE)
            onDone?.invoke()
            if (host.isContinuousMode) {
                host.startListeningAfterDelay()
            }
        }
        setOnErrorListener { _, _, _ ->
            if (generation != ttsGeneration) return@setOnErrorListener true
            finishPlayback(onDone)
            true
        }
        prepare()
        host.applyBargeInDuck(this)
        start()
    }
    isTtsPlaying = true
    isTtsPaused = false
    notifyPlayback(TtsPlaybackState.PLAYING)
    host.onTtsPlaybackStarted()
}
