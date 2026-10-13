package org.bindx.chat.audio

import android.content.Context
import android.util.Log
import org.bindx.audio.duplex.VoipSessionManager

/**
 * One live VoIP session: paired mic/speaker plus acoustic echo cancellation.
 * [ensure] opens it, or returns the session that is already open.
 * [release] closes it so the device SpeechRecognizer can own the microphone.
 * [current] is the session while it is held, including after a failed open (null).
 * Log tag stays SpokeAudioAssistant so existing logcat filters keep matching.
 */
internal class VoipSessionHolder(private val context: Context) {
    private val TAG = "SpokeAudioAssistant"

    var current: VoipSessionManager? = null
        private set

    /** Open paired Record/Track + AEC for live neural TTS (VOICE-01 / VOICE-01.1). */
    fun ensure(): VoipSessionManager? {
        current?.let { if (it.isOpen) return it }
        return try {
            VoipSessionManager(context).also {
                val st = it.open(enableAec = true)
                current = it
                Log.i(
                    TAG,
                    "VoIP session ready sessionId=${st.audioSessionId} aec=${st.aecEnabled} " +
                        "(avail=${st.aecAvailable})",
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "VoIP session open failed (will fall back to MediaPlayer): ${e.message}")
            current = null
            null
        }
    }

    /** Close the session and drop it. Safe when nothing is open. */
    fun release() {
        try {
            current?.close()
        } catch (_: Exception) {}
        current = null
    }
}
