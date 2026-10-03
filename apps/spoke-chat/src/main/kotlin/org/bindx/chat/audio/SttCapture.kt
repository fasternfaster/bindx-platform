package org.bindx.chat.audio

import android.content.Context
import android.net.Uri
import android.util.Log
import org.bindx.audio.duplex.isRiffWav
import org.bindx.audio.duplex.shortsToLeBytes
import org.bindx.audio.duplex.wrapPcm16MonoWav

/**
 * Buffered mic PCM (and an optional recognizer audio URI) turned into one WAV.
 * Shared by streaming Sherpa, batch Whisper, and the device SpeechRecognizer.
 * Do not open a second AudioRecord while SpeechRecognizer is listening.
 * Log tag stays SpokeAudioAssistant so existing logcat filters keep matching.
 */
internal class SttCapture(private val context: Context) {
    private val TAG = "SpokeAudioAssistant"
    private val lock = Any()
    private val chunks = mutableListOf<ByteArray>()

    /** Recognizer-provided clip. [finalizeWav] consumes it. [begin] clears it. [clearChunks] does not. */
    var lastResultAudioUri: Uri? = null

    /** Start a capture: drop buffered PCM and any recognizer URI. */
    fun begin() {
        clearChunks()
        lastResultAudioUri = null
    }

    /** Drop buffered PCM only. An in-flight Whisper job is left alone by the caller. */
    fun clearChunks() {
        synchronized(lock) { chunks.clear() }
    }

    fun hasPcm(): Boolean = synchronized(lock) { chunks.isNotEmpty() }

    fun append(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        synchronized(lock) {
            val used = chunks.sumOf { it.size }
            if (used >= MAX_STT_PCM_BYTES) return
            val room = MAX_STT_PCM_BYTES - used
            chunks.add(if (bytes.size > room) bytes.copyOf(room) else bytes)
        }
    }

    /**
     * Prefer a recognizer audio URI. Otherwise wrap buffered PCM, with [preroll] in front.
     * [preroll] is not cleared here.
     */
    fun finalizeWav(preroll: ShortArray?): ByteArray? {
        val uriBytes = lastResultAudioUri?.let { readUriBytes(it) }
        lastResultAudioUri = null
        if (uriBytes != null && uriBytes.size > 16) {
            return if (isRiffWav(uriBytes)) uriBytes else wrapPcm16MonoWav(uriBytes)
        }
        val captured: ByteArray
        synchronized(lock) {
            val total = chunks.sumOf { it.size }
            val out = ByteArray(total)
            var off = 0
            for (c in chunks) {
                System.arraycopy(c, 0, out, off, c.size)
                off += c.size
            }
            chunks.clear()
            captured = out
        }
        val prerollBytes = if (preroll != null && preroll.isNotEmpty()) {
            shortsToLeBytes(preroll)
        } else {
            ByteArray(0)
        }
        val pcm = when {
            captured.isNotEmpty() && prerollBytes.isNotEmpty() -> prerollBytes + captured
            captured.isNotEmpty() -> captured
            prerollBytes.isNotEmpty() -> prerollBytes
            else -> ByteArray(0)
        }
        if (pcm.size < 320) return null
        val clipped = if (pcm.size > MAX_STT_PCM_BYTES) pcm.copyOf(MAX_STT_PCM_BYTES) else pcm
        return wrapPcm16MonoWav(clipped)
    }

    private fun readUriBytes(uri: Uri): ByteArray? = try {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    } catch (e: Exception) {
        Log.d(TAG, "STT audio URI read failed: ${e.message}")
        null
    }

    private companion object {
        /** ~12s of 16-bit/16kHz mono — stays under Binder 1MB after base64. */
        private const val MAX_STT_PCM_BYTES = 16_000 * 2 * 12
    }
}
