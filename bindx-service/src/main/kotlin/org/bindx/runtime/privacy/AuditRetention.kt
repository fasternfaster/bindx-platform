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

/** A WAV kept on Hub storage, stored in the audit row's `audioUri` / `audioBytes` columns. */
data class RetainedAudio(
    val uri: String,
    val bytes: Long,
) {
    companion object {
        fun of(file: File): RetainedAudio = RetainedAudio(uri = "file://${file.absolutePath}", bytes = file.length())
    }
}

/**
 * STT audit input. [promptText] is human-readable (null when the mic WAV was retained, a
 * redaction or failure notice otherwise); [audio] is the retained WAV, if any.
 */
data class SttAuditAudio(
    val promptText: String?,
    val audio: RetainedAudio?,
)

/**
 * Hub-side audit retention.
 *
 * Spoke apps (e.g. Chat) own their text transcripts and should regenerate TTS
 * for playback — they must not store user mic audio. Hub optionally retains
 * full audit + TTS WAVs for debugging, with a toggle to exclude user voice.
 * When Keep user voice is on, STT mic payloads are written under `stt_audio/`
 * and referenced by the typed `audioUri` / `audioBytes` audit columns (mirrors TTS).
 */
object AuditRetention {
    private const val TAG = "AuditRetention"
    const val PREFS = "bindx_prefs"
    const val KEY_RETENTION_DAYS = "audit_retention_days"
    const val KEY_TOOL_RETENTION_DAYS = "audit_tool_retention_days"
    const val KEY_KEEP_USER_VOICE = "audit_keep_user_voice"

    const val TTS_AUDIO_DIR = "tts_audio"
    const val STT_AUDIO_DIR = "stt_audio"
    const val ATTACHMENT_CACHE_DIR = "attachment_cache"

    /** Worker PNG output under `getExternalFilesDir(null)`; Inspector audit rows reference these by file:// URI. */
    const val GENERATED_IMAGES_DIR = "generated_images"

    /** 0 = keep forever. Default 14 days. */
    const val DEFAULT_RETENTION_DAYS = 14

    /** Tool-call rows are large. 0 = keep forever. Default one day, separate from [DEFAULT_RETENTION_DAYS]. */
    const val DEFAULT_TOOL_RETENTION_DAYS = 1

    /** Spoke writes this prefix on `routeUsed` for a tool call. Prune matches `Tool / %`. */
    const val TOOL_ROUTE_PREFIX = "Tool / "

    /** Default off: do not retain mic/STT audio payloads unless user opts in. */
    const val DEFAULT_KEEP_USER_VOICE = false

    const val USER_VOICE_OMITTED = "[User voice omitted — enable Keep user voice in Hub Settings to retain]"

    fun retentionDays(context: Context): Int = context
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getInt(KEY_RETENTION_DAYS, DEFAULT_RETENTION_DAYS)
        .coerceAtLeast(0)

    fun toolRetentionDays(context: Context): Int = context
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getInt(KEY_TOOL_RETENTION_DAYS, DEFAULT_TOOL_RETENTION_DAYS)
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

    fun setToolRetentionDays(
        context: Context,
        days: Int,
    ) {
        context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_TOOL_RETENTION_DAYS, days.coerceAtLeast(0))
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
            USER_VOICE_OMITTED
        } else {
            prompt
        }
    }

    /**
     * STT audit input for a `data:audio` prompt. When Keep user voice is on (or [forceRetain]),
     * decodes the payload into `stt_audio/` and returns it as [SttAuditAudio.audio] with a null
     * prompt text. When off, returns the [sanitizeSttPromptForAudit] notice and no audio.
     */
    fun retainSttAudioForAudit(
        context: Context,
        prompt: String,
        requestId: String,
        forceRetain: Boolean = false,
    ): SttAuditAudio {
        if (!forceRetain && !keepUserVoice(context)) {
            return SttAuditAudio(promptText = sanitizeSttPromptForAudit(context, prompt), audio = null)
        }
        if (prompt.isBlank()) return SttAuditAudio(promptText = "[Audio Stream Input]", audio = null)
        val decoded = decodeAudioPayloadBytes(prompt)
            ?: return SttAuditAudio(
                promptText = if (prompt.length > 500) "[Audio Stream Input — unrecognized payload]" else prompt,
                audio = null,
            )
        return writeRetainedWav(File(context.cacheDir, STT_AUDIO_DIR), "stt", requestId, decoded)
    }

    /**
     * Streaming STT audit input: wraps raw 16 kHz mono PCM in a WAV header and writes it to
     * `files/stt_audio/session_*.wav` when Keep user voice is on (or [forceRetain]).
     */
    fun retainPcmAudioForAudit(
        context: Context,
        pcmBytes: ByteArray,
        requestId: String,
        forceRetain: Boolean = false,
    ): SttAuditAudio {
        if (!forceRetain && !keepUserVoice(context)) {
            return SttAuditAudio(promptText = USER_VOICE_OMITTED, audio = null)
        }
        if (pcmBytes.isEmpty()) return SttAuditAudio(promptText = "[Audio Stream Input]", audio = null)
        val wavBytes = WavPcm.wrapPcmWithWavHeader(pcmBytes, sampleRate = 16_000, channels = 1, bitsPerSample = 16)
        return writeRetainedWav(File(context.filesDir, STT_AUDIO_DIR), "session", requestId, wavBytes)
    }

    /**
     * Speech-in clips a text turn carried on [org.bindx.core.InferenceRequest.audioMemories], joined in
     * order into one 16 kHz mono PCM16 WAV (`speechin_<id>_<ms>.wav` beside the STT audio) for the
     * audit row. Kept only when Keep user voice is on: off, the row gets [USER_VOICE_OMITTED] and no file.
     * The regions are mapped without being closed; the turn still owns them.
     */
    fun retainSpeechInForAudit(
        context: Context,
        requestId: String,
        memories: List<android.os.SharedMemory>,
    ): SttAuditAudio? {
        if (memories.isEmpty()) return null
        if (!keepUserVoice(context)) return SttAuditAudio(promptText = USER_VOICE_OMITTED, audio = null)
        val samples = try {
            org.bindx.core.AudioMemoryHelper.mapAll(memories, closeOnRelease = false).use { mapped ->
                val parts = mapped.clips.map { it.toFloatArray() }
                FloatArray(parts.sumOf { it.size }).also { all ->
                    var at = 0
                    for (part in parts) {
                        part.copyInto(all, at)
                        at += part.size
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "speech-in audit copy skipped for $requestId: ${e.message}")
            return null
        }
        val wav = org.bindx.core.AudioMemoryHelper.toWavPcm16(samples)
        return writeRetainedWav(File(context.cacheDir, STT_AUDIO_DIR), "speechin", requestId, wav)
    }

    private fun writeRetainedWav(
        dir: File,
        prefix: String,
        requestId: String,
        wavBytes: ByteArray,
    ): SttAuditAudio = try {
        dir.mkdirs()
        val safeId = requestId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64).ifBlank { "stt" }
        val file = File(dir, "${prefix}_${safeId}_${System.currentTimeMillis()}.wav")
        file.writeBytes(wavBytes)
        Log.i(TAG, "Retained STT audio ${wavBytes.size} bytes → ${file.absolutePath}")
        SttAuditAudio(promptText = null, audio = RetainedAudio.of(file))
    } catch (e: Exception) {
        Log.w(TAG, "STT audio retain failed: ${e.message}")
        SttAuditAudio(promptText = "[Audio Stream Input — retention failed]", audio = null)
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
     * Persists every attached Lane 3 frame to daemon cache under independent retention (INSP-02.2).
     * Decouples Inspector media rendering from Spoke Chat's app-private storage sandbox.
     * Each image gets its own file: `req_<id>.jpg` for the first, `req_<id>_<n>.jpg` for image n
     * (n >= 1). Returns the `file://` URIs in the order of [memories]. An image that cannot be
     * persisted is skipped, so the list can be shorter than [memories]. Idempotent per request.
     */
    fun persistAttachedFrames(
        context: Context,
        requestId: String,
        memories: List<SharedMemory>,
    ): List<String> = memories.mapIndexedNotNull { index, memory ->
        persistAttachedFrame(context, requestId, index, memory)
    }

    /**
     * The audit prompt for a turn that carried images: one `![Attached Image](uri)` line per image,
     * then a blank line, then [prompt]. [prompt] is returned as is when there are no URIs or it
     * already embeds an image.
     */
    fun promptWithAttachments(prompt: String, uris: List<String>): String {
        if (uris.isEmpty() || prompt.contains("![")) return prompt
        val images = uris.joinToString("\n") { "![Attached Image]($it)" }
        return if (prompt.isBlank()) images else "$images\n\n$prompt"
    }

    private fun persistAttachedFrame(
        context: Context,
        requestId: String,
        index: Int,
        memory: SharedMemory,
    ): String? {
        val safeId = requestId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64).ifBlank { "frame" }
        val dir = File(context.cacheDir, ATTACHMENT_CACHE_DIR).also { if (!it.exists()) it.mkdirs() }
        val targetFile = File(dir, if (index == 0) "req_$safeId.jpg" else "req_${safeId}_$index.jpg")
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
                    Log.w(TAG, "Unknown frame format ${mapped.format} for $requestId image $index")
                    return null
                }
            }
            Log.i(TAG, "Persisted attached frame $index ${targetFile.length()} bytes -> ${targetFile.absolutePath}")
            "file://${targetFile.absolutePath}"
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist attached frame $index for $requestId: ${e.message}")
            null
        }
    }

    /**
     * Every directory Hub writes audit media into; retention pruning and Inspector Clear All both
     * sweep this list so they stay aligned with the actual write paths:
     * - `cacheDir/tts_audio` (Piper TTS output)
     * - `cacheDir/stt_audio` (`data:audio` prompt STT, [retainSttAudioForAudit])
     * - `filesDir/stt_audio` (streaming mic STT, [retainPcmAudioForAudit])
     * - `cacheDir/attachment_cache` (Lane 3 frames, [persistAttachedFrames])
     * - `externalFilesDir/generated_images` (worker image output)
     *
     * Each root is resolved independently so one unavailable root never hides the others.
     */
    fun auditMediaDirs(context: Context): List<File> = listOf<() -> File?>(
        { File(context.cacheDir, TTS_AUDIO_DIR) },
        { File(context.cacheDir, STT_AUDIO_DIR) },
        { File(context.filesDir, STT_AUDIO_DIR) },
        { File(context.cacheDir, ATTACHMENT_CACHE_DIR) },
        { context.getExternalFilesDir(null)?.let { File(it, GENERATED_IMAGES_DIR) } },
    ).mapNotNull { runCatching(it).getOrNull() }

    suspend fun pruneIfNeeded(
        context: Context,
        database: AppDatabase,
    ) {
        val days = retentionDays(context)
        val toolDays = toolRetentionDays(context)
        if (days <= 0 && toolDays <= 0) return
        try {
            val dao = database.inferenceAuditDao()
            if (days > 0) {
                val cutoff = cutoffMillis(days)
                dao.pruneLogsOlderThan(cutoff)
                auditMediaDirs(context).forEach { pruneAudioDir(it, cutoff) }
                Log.i(TAG, "Pruned audit older than $days days (cutoff=$cutoff)")
            }
            if (toolDays > 0) {
                val cutoff = cutoffMillis(toolDays)
                dao.pruneToolLogsOlderThan(cutoff)
                Log.i(TAG, "Pruned tool audit older than $toolDays days (cutoff=$cutoff)")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Prune failed: ${e.message}")
        }
    }

    private fun cutoffMillis(days: Int): Long =
        System.currentTimeMillis() - days * 24L * 60L * 60L * 1000L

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
