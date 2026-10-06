package org.bindx.runtime.privacy

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.bindx.runtime.audio.WavPcm
import org.bindx.runtime.data.db.AppDatabase
import org.bindx.runtime.data.db.InferenceAuditDao
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AuditRetentionAudioTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun context(keepVoice: Boolean): Context {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.getBoolean(AuditRetention.KEY_KEEP_USER_VOICE, any()) } returns keepVoice
        every { prefs.getInt(AuditRetention.KEY_RETENTION_DAYS, any()) } returns 14
        val context = mockk<Context>(relaxed = true)
        every { context.getSharedPreferences(any(), any()) } returns prefs
        every { context.cacheDir } returns tempFolder.newFolder("cache")
        every { context.filesDir } returns tempFolder.newFolder("files")
        every { context.getExternalFilesDir(null) } returns null
        return context
    }

    private fun relaxedDb(): AppDatabase {
        val db = mockk<AppDatabase>(relaxed = true)
        every { db.inferenceAuditDao() } returns mockk<InferenceAuditDao>(relaxed = true)
        return db
    }

    private fun wavAt(dir: File, name: String, ageDays: Long): File = File(dir, name).apply {
        parentFile!!.mkdirs()
        writeBytes(byteArrayOf(1, 2, 3))
        setLastModified(System.currentTimeMillis() - ageDays * 24L * 3600L * 1000L)
    }

    private fun wavDataUri(pcmBytes: Int): String {
        val wav = WavPcm.wrapPcmWithWavHeader(ByteArray(pcmBytes), 16_000, 1, 16)
        return "data:audio/wav;base64," + Base64.getEncoder().encodeToString(wav)
    }

    @Test
    fun retainedSttPromptIsTypedAudioWithNoTextHint() {
        val ctx = context(keepVoice = true)
        val result = AuditRetention.retainSttAudioForAudit(ctx, wavDataUri(640), "req/1")
        assertNull(result.promptText)
        val audio = result.audio!!
        assertTrue(audio.uri, audio.uri.startsWith("file://"))
        val file = File(audio.uri.removePrefix("file://"))
        assertEquals(File(ctx.cacheDir, AuditRetention.STT_AUDIO_DIR).canonicalFile, file.parentFile?.canonicalFile)
        assertEquals(file.length(), audio.bytes)
        assertEquals(640L + 44L, audio.bytes)
    }

    @Test
    fun keepUserVoiceOffRedactsAndKeepsNoAudio() {
        val result = AuditRetention.retainSttAudioForAudit(context(keepVoice = false), wavDataUri(640), "req")
        assertEquals(AuditRetention.USER_VOICE_OMITTED, result.promptText)
        assertNull(result.audio)
    }

    @Test
    fun streamingPcmIsWrappedAndStoredUnderFilesDir() {
        val ctx = context(keepVoice = false)
        val result = AuditRetention.retainPcmAudioForAudit(ctx, ByteArray(320), "mic", forceRetain = true)
        assertNull(result.promptText)
        val audio = result.audio!!
        val file = File(audio.uri.removePrefix("file://"))
        assertEquals(File(ctx.filesDir, AuditRetention.STT_AUDIO_DIR).canonicalFile, file.parentFile?.canonicalFile)
        assertTrue(file.name, file.name.startsWith("session_mic_"))
        assertEquals(320L + 44L, audio.bytes)
    }

    @Test
    fun auditMediaDirsCoverBothSttWritePaths() {
        val ctx = context(keepVoice = true)
        val dirs = AuditRetention.auditMediaDirs(ctx).map { it.canonicalFile }
        val promptWav = File(AuditRetention.retainSttAudioForAudit(ctx, wavDataUri(64), "p").audio!!.uri.removePrefix("file://"))
        val streamWav = File(AuditRetention.retainPcmAudioForAudit(ctx, ByteArray(64), "s").audio!!.uri.removePrefix("file://"))
        assertTrue(dirs.toString(), promptWav.parentFile!!.canonicalFile in dirs)
        assertTrue(dirs.toString(), streamWav.parentFile!!.canonicalFile in dirs)
    }

    @Test
    fun pruneRemovesExpiredSttAudioFromCacheAndFilesDirs() = runBlocking {
        val ctx = context(keepVoice = true)
        val cacheStt = File(ctx.cacheDir, AuditRetention.STT_AUDIO_DIR)
        val filesStt = File(ctx.filesDir, AuditRetention.STT_AUDIO_DIR)
        val oldCache = wavAt(cacheStt, "stt_old.wav", ageDays = 15)
        val freshCache = wavAt(cacheStt, "stt_fresh.wav", ageDays = 1)
        val oldSession = wavAt(filesStt, "session_old.wav", ageDays = 15)
        val freshSession = wavAt(filesStt, "session_fresh.wav", ageDays = 1)

        AuditRetention.pruneIfNeeded(ctx, relaxedDb())

        assertFalse(oldCache.exists())
        assertFalse("Streaming STT WAV under filesDir must be pruned", oldSession.exists())
        assertTrue(freshCache.exists())
        assertTrue(freshSession.exists())
    }

    @Test
    fun clearAllRemovesSttAudioFromCacheAndFilesDirs() = runBlocking {
        val ctx = context(keepVoice = true)
        val cacheWav = wavAt(File(ctx.cacheDir, AuditRetention.STT_AUDIO_DIR), "stt_a.wav", ageDays = 0)
        val sessionWav = wavAt(File(ctx.filesDir, AuditRetention.STT_AUDIO_DIR), "session_a.wav", ageDays = 0)
        val ttsWav = wavAt(File(ctx.cacheDir, AuditRetention.TTS_AUDIO_DIR), "tts_a.wav", ageDays = 0)

        AuditDeletion.clearAll(ctx, relaxedDb())

        assertFalse(cacheWav.exists())
        assertFalse("Streaming STT WAV under filesDir must be cleared", sessionWav.exists())
        assertFalse(ttsWav.exists())
    }
}
