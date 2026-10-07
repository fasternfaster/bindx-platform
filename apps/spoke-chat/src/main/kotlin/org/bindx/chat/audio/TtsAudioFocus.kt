package org.bindx.chat.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log

/**
 * Assistant audio focus and barge-in ducking for neural TTS.
 * [request] takes focus. [abandon] releases it.
 * [setNominatingDuck] remembers that Silero thinks the user is speaking and lowers gain.
 * [applyBargeDuck] reapplies that remembered gain when a player starts or resumes.
 * Log tag stays SpokeAudioAssistant so existing logcat filters keep matching.
 */
internal class TtsAudioFocus(
    context: Context,
    private val host: Host,
) {
    interface Host {
        /** Focus was taken by another app. Stop TTS. Do not arm the microphone here. */
        fun stopSpeaking()

        /** MediaPlayer only. System focus duck/restore does not change the VoIP track. */
        fun setMediaPlayerVolume(gain: Float)

        /** VoIP playback track. Nomination duck changes this together with the MediaPlayer. */
        fun setVoipVolume(gain: Float)
    }

    private val TAG = "SpokeAudioAssistant"
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false

    @Volatile private var nominatingDuck = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> {
                Log.i(TAG, "Audio focus lost ($change); stopping TTS for mic handoff")
                host.stopSpeaking()
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                host.setMediaPlayerVolume(0.2f)
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                host.setMediaPlayerVolume(1f)
            }
        }
    }

    /** Take transient assistant focus. Returns true if already held, granted, or the request failed open. */
    fun request(): Boolean {
        val am = audioManager ?: return true
        if (hasAudioFocus) return true
        return try {
            // USAGE_MEDIA routes chat/dictation playback to Bluetooth A2DP headphones
            // (USAGE_ASSISTANT / VOICE often force speakerphone).
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            audioFocusRequest = req
            val granted = am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            hasAudioFocus = granted
            if (!granted) Log.w(TAG, "TTS audio focus not granted")
            granted
        } catch (e: Exception) {
            Log.w(TAG, "requestTtsAudioFocus failed: ${e.message}")
            true
        }
    }

    /** Release assistant focus. Safe to call when focus was never granted. */
    fun abandon() {
        val am = audioManager ?: return
        if (!hasAudioFocus && audioFocusRequest == null) return
        try {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        } catch (e: Exception) {
            Log.d(TAG, "abandonAudioFocusRequest: ${e.message}")
        }
        audioFocusRequest = null
        hasAudioFocus = false
    }

    fun applyPlaybackAttributes(player: MediaPlayer) {
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
        } catch (e: Exception) {
            Log.d(TAG, "setAudioAttributes skipped: ${e.message}")
        }
    }

    /**
     * Reapply the gain remembered by [setNominatingDuck].
     * The [player] argument is unused: gain goes to the live MediaPlayer and the VoIP track.
     */
    fun applyBargeDuck(@Suppress("UNUSED_PARAMETER") player: MediaPlayer?) {
        setPlaybackGain(if (nominatingDuck) BARGE_IN_DUCK_VOLUME else 1f)
    }

    /** Lower TTS while Silero thinks the user may be speaking. Restore full gain when nomination drops. */
    fun setNominatingDuck(active: Boolean) {
        if (nominatingDuck == active) return
        nominatingDuck = active
        val g = if (active) BARGE_IN_DUCK_VOLUME else 1f
        Log.i(TAG, "Barge nominate duck=$active gain=$g")
        setPlaybackGain(g)
    }

    private fun setPlaybackGain(gain: Float) {
        val g = gain.coerceIn(0f, 1f)
        host.setMediaPlayerVolume(g)
        host.setVoipVolume(g)
    }

    private companion object {
        private const val BARGE_IN_DUCK_VOLUME = 0.32f
    }
}
