package org.bindx.runtime.privacy

import android.content.Context
import android.content.SharedPreferences
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk

import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.data.db.AppDatabase
import org.bindx.runtime.data.db.InferenceAuditDao
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AuditRetentionAttachmentTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testPersistAttachedJpegFrameAndPreserveMemory() {
        val cacheDir = tempFolder.newFolder("cache")
        val context = mockk<Context>(relaxed = true)
        every { context.cacheDir } returns cacheDir

        val fakeJpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
            0x12, 0x34, 0x56, 0x78,
        )
        val buf = ByteBuffer.allocateDirect(fakeJpeg.size)
        buf.put(fakeJpeg)
        buf.flip()

        val reqId = "test-req-123"
        val req = InferenceRequest(
            requestId = reqId,
            prompt = "What is in this picture?",
            modality = Modality.VISION,
        )
        val attached = FrameMemoryHelper.attachFrames(
            req,
            listOf(FrameMemoryHelper.FrameInput(buf, 640, 480, FrameMemoryHelper.FORMAT_JPEG)),
        )
        val memory = attached.frameMemories.single()

        val uris = AuditRetention.persistAttachedFrames(context, reqId, attached.frameMemories)
        assertEquals(1, uris.size)
        val uri = uris.single()
        assertNotNull(uri)
        assertTrue(uri.startsWith("file://"))

        val expectedFile = File(cacheDir, "attachment_cache/req_$reqId.jpg")
        assertTrue("Attachment file should exist on disk", expectedFile.exists())
        assertEquals("Attachment file should have exact JPEG bytes", fakeJpeg.size.toLong(), expectedFile.length())
        assertEquals(fakeJpeg[0], expectedFile.readBytes()[0])
        assertEquals(fakeJpeg[1], expectedFile.readBytes()[1])

        // Verify idempotent call
        val urisSecond = AuditRetention.persistAttachedFrames(context, reqId, attached.frameMemories)
        assertEquals(uris, urisSecond)

        // Verify underlying memory was NOT closed or discarded and can still be mapped
        FrameMemoryHelper.map(memory).use { frame ->
            assertEquals(640, frame.width)
            assertEquals(480, frame.height)
            assertEquals(FrameMemoryHelper.FORMAT_JPEG, frame.format)
            assertEquals(fakeJpeg.size, frame.pixels.remaining())
        }
    }

    @Test
    fun testPersistThreeFramesWritesOneFilePerImageInOrder() {
        val cacheDir = tempFolder.newFolder("cache_multi")
        val context = mockk<Context>(relaxed = true)
        every { context.cacheDir } returns cacheDir

        val jpegs = (0 until 3).map { n ->
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), n.toByte(), 0x10)
        }
        val inputs = jpegs.map { FrameMemoryHelper.FrameInput(it, 64, 64, FrameMemoryHelper.FORMAT_JPEG) }
        val req = FrameMemoryHelper.attachFrames(
            InferenceRequest(requestId = "multi", prompt = "same face?", modality = Modality.VISION),
            inputs,
        )

        val uris = AuditRetention.persistAttachedFrames(context, "multi", req.frameMemories)
        assertEquals(3, uris.size)
        assertTrue(uris[0].endsWith("req_multi.jpg"))
        assertTrue(uris[1].endsWith("req_multi_1.jpg"))
        assertTrue(uris[2].endsWith("req_multi_2.jpg"))
        val dir = File(cacheDir, "attachment_cache")
        jpegs.forEachIndexed { n, bytes ->
            val name = if (n == 0) "req_multi.jpg" else "req_multi_$n.jpg"
            assertEquals(bytes[4], File(dir, name).readBytes()[4])
        }

        val prompt = AuditRetention.promptWithAttachments("same face?", uris)
        assertEquals(3, Regex("""!\[Attached Image]\(""").findAll(prompt).count())
        assertTrue(prompt.endsWith("same face?"))
        assertTrue(prompt.indexOf("req_multi.jpg") < prompt.indexOf("req_multi_1.jpg"))
        assertTrue(prompt.indexOf("req_multi_1.jpg") < prompt.indexOf("req_multi_2.jpg"))

        // Nothing to add, or already marked up: the prompt stays as it is.
        assertEquals("same face?", AuditRetention.promptWithAttachments("same face?", emptyList()))
        assertEquals(prompt, AuditRetention.promptWithAttachments(prompt, uris))
        FrameMemoryHelper.closeAll(req.frameMemories)
    }

    @Test
    fun testPruneAttachmentCacheOlderThanRetention() = runBlocking {
        val cacheDir = tempFolder.newFolder("cache_prune")
        val attachDir = File(cacheDir, AuditRetention.ATTACHMENT_CACHE_DIR).also { it.mkdirs() }

        val context = mockk<Context>(relaxed = true)
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { context.cacheDir } returns cacheDir
        every { context.getSharedPreferences(AuditRetention.PREFS, Context.MODE_PRIVATE) } returns prefs
        every { prefs.getInt(AuditRetention.KEY_RETENTION_DAYS, AuditRetention.DEFAULT_RETENTION_DAYS) } returns 14

        val oldFile = File(attachDir, "req_old_turn.jpg").apply {
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(System.currentTimeMillis() - 15L * 24 * 3600 * 1000)
        }
        val freshFile = File(attachDir, "req_fresh_turn.jpg").apply {
            writeBytes(byteArrayOf(4, 5, 6))
            setLastModified(System.currentTimeMillis() - 1L * 24 * 3600 * 1000)
        }

        val mockDb = mockk<AppDatabase>(relaxed = true)
        val mockDao = mockk<InferenceAuditDao>(relaxed = true)
        every { mockDb.inferenceAuditDao() } returns mockDao

        AuditRetention.pruneIfNeeded(context, mockDb)

        assertFalse("Old attachment file should be pruned", oldFile.exists())
        assertTrue("Fresh attachment file should be preserved", freshFile.exists())
    }

    @Test
    fun toolRowsPruneOnTheirOwnSchedule() = runBlocking {
        val cacheDir = tempFolder.newFolder("cache_tool")
        val attachDir = File(cacheDir, AuditRetention.ATTACHMENT_CACHE_DIR).also { it.mkdirs() }
        val media = File(attachDir, "req_kept.jpg").apply {
            writeBytes(byteArrayOf(9))
            setLastModified(System.currentTimeMillis() - 3L * 24 * 3600 * 1000)
        }
        val context = mockk<Context>(relaxed = true)
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { context.cacheDir } returns cacheDir
        every { context.filesDir } returns tempFolder.newFolder("files_tool")
        every { context.getExternalFilesDir(null) } returns null
        every { context.getSharedPreferences(AuditRetention.PREFS, Context.MODE_PRIVATE) } returns prefs
        every { prefs.getInt(AuditRetention.KEY_RETENTION_DAYS, any()) } returns 0
        every { prefs.getInt(AuditRetention.KEY_TOOL_RETENTION_DAYS, any()) } returns 1

        val dao = mockk<InferenceAuditDao>(relaxed = true)
        val db = mockk<AppDatabase>(relaxed = true)
        every { db.inferenceAuditDao() } returns dao

        AuditRetention.pruneIfNeeded(context, db)

        coVerify(exactly = 0) { dao.pruneLogsOlderThan(any()) }
        coVerify {
            dao.pruneToolLogsOlderThan(match { kotlin.math.abs(it - (System.currentTimeMillis() - 86_400_000L)) < 5_000L })
        }
        assertTrue(media.exists())

        every { prefs.getInt(AuditRetention.KEY_RETENTION_DAYS, any()) } returns 14
        AuditRetention.pruneIfNeeded(context, db)
        coVerify {
            dao.pruneLogsOlderThan(match { kotlin.math.abs(it - (System.currentTimeMillis() - 14L * 86_400_000L)) < 5_000L })
        }
        coVerify(atLeast = 1) { dao.pruneToolLogsOlderThan(any()) }
    }
}
