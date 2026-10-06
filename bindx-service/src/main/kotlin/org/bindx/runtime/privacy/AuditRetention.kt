package org.bindx.runtime.privacy

import android.content.Context
import android.graphics.Bitmap
import android.os.SharedMemory
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.Base64
import org.bindx.core.FrameMemoryHelper
import org.bindx.runtime.audio.WavPcm
import org.bindx.runtime.data.db.AppDatabase

/**
 * Hub-side audit retention.
 *
 * Spoke apps (e.g. Chat) own their text transcripts and should regenerate TTS
 * for playback — they must not store user mic audio. Hub optionally retains
 * full audit + TTS WAVs for debugging, with a toggle to exclude user voice.
 * When Keep user voice is on, STT mic payloads are written under `stt_audio/`
 * and referenced by absolute `file:` path in the audit row (mirrors TTS).
 */
object AuditRetention {
    private const val TAG = "AuditRetention"
    const val PREFS = "bindx_prefs"
    const val KEY_RETENTION_DAYS = "audit_retention_days"
    const val KEY_KEEP_USER_VOICE = "audit_keep_user_voice"

    const val TTS_AUDIO_DIR = "tts_audio"
    const val STT_AUDIO_DIR = "stt_audio"
    const val ATTACHMENT_CACHE_DIR = "attachment_cache"

    /** Worker PNG output under `getExternalFilesDir(null)`; Inspector audit rows reference these by file:// URI. */
    const val GENERATED_IMAGES_DIR = "generated_images"

    /** 0 = keep forever. Default 14 days. */
    const val DEFAULT_RETENTION_DAYS = 14

    /** Default off: do not retain mic/STT audio payloads unless user opts in. */
    const val DEFAULT_KEEP_USER_VOICE = false

    fun retentionDays(context: Context): Int = context
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getInt(KEY_RETENTION_DAYS, DEFAULT_RETENTION_DAYS)
        .coerceAtLeast(0)

    fun keepUserVoice(context: Context): Boolean = context
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getBoolean(KEY_KEEP_USER_VOICE, DEFAULT_KEEP_USER_VOICE)

    fun setRetentionDays(
        context: Context,
        days: Int,
    ) {
        context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_RETENTION_DAYS, days.coerceAtLeast(0))
            .apply()
    }

    fun setKeepUserVoice(
        context: Context,
        keep: Boolean,
    ) {
        context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_KEEP_USER_VOICE, keep)
            .apply()
    }

    /**
     * Redact STT/user-audio fields when keep-user-voice is off.
     * TTS (assistant speech) is always eligible for Hub retention.
     */
    fun sanitizeSttPromptForAudit(
        context: Context,
        prompt: String,
    ): String {
        if (keepUserVoice(context)) return prompt
        val looksLikeAudio =
            prompt.startsWith("data:audio", ignoreCase = true) ||
                prompt.length > 500 ||
                prompt.contains("base64,", ignoreCase = true)
        return if (looksLikeAudio) {
            "[User voice omitted — enable Keep user voice in Hub Settings to retain]"
        } else {
            prompt
        }
    }

    /**
     * Build the STT audit `promptText`: when Keep user voice is on, decode any
     * `data:audio` payload into `stt_audio/` and store a TTS-style
     * `[WAV Audio: N bytes, file: absPath]` hint so Inspector can replay.
     * When off, redact via [sanitizeSttPromptForAudit] (transcript still in responseText).
     */
    fun retainSttAudioForAudit(
        context: Context,
        prompt: String,
        requestId: String,
        forceRetain: Boolean = false,
    ): String {
        if (!forceRetain && !keepUserVoice(context)) {
            return sanitizeSttPromptForAudit(context, prompt)
        }
        if (prompt.isBlank()) return "[Audio Stream Input]"
        // Already a retained file hint from a prior pass
        if (prompt.contains("file:") && prompt.contains("bytes", ignoreCase = true)) {
            return prompt
        }
        val existing = File(prompt.trim())
        if ((prompt.startsWith("/") || prompt.trim().endsWith(".wav", ignoreCase = true)) &&
            existing.isFile && existing.exists()
        ) {
            return "[WAV Audio: ${existing.length()} bytes, file: ${existing.absolutePath}]"
        }
        val decoded = decodeAudioPayloadBytes(prompt)
        if (decoded == null) {
            // Non-audio / short text STT prompts — keep as-is for audit
            return if (prompt.length > 500) "[Audio Stream Input — unrecognized payload]" else prompt
        }
        return try {
            val dir = File(context.cacheDir, STT_AUDIO_DIR).also { it.mkdirs() }
            val safeId = requestId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64).ifBlank { "stt" }
            val file = File(dir, "stt_${safeId}_${System.currentTimeMillis()}.wav")
            file.writeBytes(decoded)
            Log.i(TAG, "Retained STT audio ${decoded.size} bytes → ${file.absolutePath}")
            "[WAV Audio: ${decoded.size} bytes, file: ${file.absolutePath}]"
        } catch (e: Exception) {
            Log.w(TAG, "STT audio retain failed: ${e.message}")
            "[Audio Stream Input — retention failed]"
        }
    }

    /**
     * Build the streaming STT audit `promptText`: writes raw linear PCM (wrapped with 16 kHz WAV header)
     * to `files/stt_audio/session_*.wav` when Keep user voice is on (or forceRetain), returning
     * `[WAV Audio: N bytes, file: absPath]`. When off, returns redacted user voice notice.
     */
    fun retainPcmAudioForAudit(
        context: Context,
        pcmBytes: ByteArray,
        requestId: String,
        forceRetain: Boolean = false,
    ): String {
        if (!forceRetain && !keepUserVoice(context)) {
            return "[User voice omitted — enable Keep user voice in Hub Settings to retain]"
        }
        if (pcmBytes.isEmpty()) return "[Audio Stream Input]"
        val wavBytes = WavPcm.wrapPcmWithWavHeader(pcmBytes, sampleRate = 16_000, channels = 1, bitsPerSample = 16)
        return try {
            val dir = File(context.filesDir, STT_AUDIO_DIR).also { it.mkdirs() }
            val safeId = requestId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64).ifBlank { "stt" }
            val file = File(dir, "session_${safeId}_${System.currentTimeMillis()}.wav")
            file.writeBytes(wavBytes)
            Log.i(TAG, "Retained STT streaming audio ${wavBytes.size} bytes → ${file.absolutePath}")
            "[WAV Audio: ${wavBytes.size} bytes, file: ${file.absolutePath}]"
        } catch (e: Exception) {
            Log.w(TAG, "STT streaming audio retain failed: ${e.message}")
            "[Audio Stream Input — retention failed]"
        }
    }

    /** Decode data:audio/...;base64 payloads; wrap raw PCM as 16 kHz mono WAV when needed. */
    internal fun decodeAudioPayloadBytes(prompt: String): ByteArray? {
        if (!prompt.contains("base64,", ignoreCase = true) &&
            !prompt.startsWith("data:audio", ignoreCase = true)
        ) {
            return null
        }
        return try {
            val b64 = prompt.substringAfter("base64,", prompt).trim()
            if (b64.isEmpty() || b64.length < 16) return null
            val decoded = Base64.getMimeDecoder().decode(b64)
            if (decoded.isEmpty()) return null
            if (isRiffWav(decoded)) {
                decoded
            } else {
                WavPcm.wrapPcmWithWavHeader(decoded, sampleRate = 16_000, channels = 1, bitsPerSample = 16)
            }
        } catch (e: Exception) {
            Log.w(TAG, "decodeAudioPayloadBytes failed: ${e.message}")
            null
        }
    }

    private fun isRiffWav(bytes: ByteArray): Boolean = bytes.size >= 12 &&
        bytes[0] == 'R'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() &&
        bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() &&
        bytes[9] == 'A'.code.toByte() &&
        bytes[10] == 'V'.code.toByte() &&
        bytes[11] == 'E'.code.toByte()

    /**
     * Persists an attached Lane 3 SharedMemory frame to daemon cache under independent retention (SPOKE-08.2).
     * Decouples Inspector media rendering from Spoke Chat's app-private storage sandbox.
     * Returns the file:// URI of the cached JPEG file, or null if persistence fails.
     */
    fun getOrPersistAttachedFrame(
        context: Context,
        requestId: String,
        memory: SharedMemory,
    ): String? {
        val safeId = requestId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64).ifBlank { "frame" }
        val dir = File(context.cacheDir, ATTACHMENT_CACHE_DIR).also { if (!it.exists()) it.mkdirs() }
        val targetFile = File(dir, "req_${safeId}.jpg")
        if (targetFile.exists() && targetFile.length() > 0) {
            return "file://${targetFile.absolutePath}"
        }
        return try {
            FrameMemoryHelper.map(memory, closeOnRelease = false).use { mapped ->
                if (mapped.format == FrameMemoryHelper.FORMAT_JPEG) {
                    val buf = mapped.pixels.duplicate()
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    targetFile.writeBytes(bytes)
                } else if (mapped.format == FrameMemoryHelper.FORMAT_RGBA_8888) {
                    val width = mapped.width
                    val height = mapped.height
                    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    val buf = mapped.pixels.duplicate()
                    bmp.copyPixelsFromBuffer(buf)
                    FileOutputStream(targetFile).use { out ->
                        bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
                    }
                    bmp.recycle()
                } else {
                    Log.w(TAG, "Unknown frame format ${mapped.format} for $requestId")
                    return null
                }
            }
            Log.i(TAG, "Persisted attached frame ${targetFile.length()} bytes -> ${targetFile.absolutePath}")
            "file://${targetFile.absolutePath}"
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist attached frame for $requestId: ${e.message}")
            null
        }
    }

    suspend fun pruneIfNeeded(
        context: Context,
        database: AppDatabase,
    ) {
        val days = retentionDays(context)
        if (days <= 0) return
        val cutoff = System.currentTimeMillis() - days * 24L * 60L * 60L * 1000L
        try {
            database.inferenceAuditDao().pruneLogsOlderThan(cutoff)
            pruneAudioDir(File(context.cacheDir, TTS_AUDIO_DIR), cutoff)
            pruneAudioDir(File(context.cacheDir, STT_AUDIO_DIR), cutoff)
            pruneAudioDir(File(context.cacheDir, ATTACHMENT_CACHE_DIR), cutoff)
            context.getExternalFilesDir(null)?.let { pruneAudioDir(File(it, GENERATED_IMAGES_DIR), cutoff) }
            Log.i(TAG, "Pruned audit older than $days days (cutoff=$cutoff)")
        } catch (e: Exception) {
            Log.w(TAG, "Prune failed: ${e.message}")
        }
    }

    private fun pruneAudioDir(
        dir: File,
        cutoffMs: Long,
    ) {
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < cutoffMs) {
                try {
                    f.delete()
                } catch (_: Exception) {
                }
            }
        }
    }
}
