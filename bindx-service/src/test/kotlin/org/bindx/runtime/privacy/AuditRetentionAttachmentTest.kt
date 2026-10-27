package org.bindx.runtime.privacy

import android.content.Context
import android.content.SharedPreferences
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
        val attached = FrameMemoryHelper.attachCompressed(req, buf, 640, 480, FrameMemoryHelper.FORMAT_JPEG)
        val memory = attached.frameMemory!!

        val uri = AuditRetention.getOrPersistAttachedFrame(context, reqId, memory)
        assertNotNull(uri)
        assertTrue(uri!!.startsWith("file://"))

        val expectedFile = File(cacheDir, "attachment_cache/req_$reqId.jpg")
        assertTrue("Attachment file should exist on disk", expectedFile.exists())
        assertEquals("Attachment file should have exact JPEG bytes", fakeJpeg.size.toLong(), expectedFile.length())
        assertEquals(fakeJpeg[0], expectedFile.readBytes()[0])
        assertEquals(fakeJpeg[1], expectedFile.readBytes()[1])

        // Verify idempotent call
        val uriSecond = AuditRetention.getOrPersistAttachedFrame(context, reqId, memory)
        assertEquals(uri, uriSecond)

        // Verify underlying memory was NOT closed or discarded and can still be mapped
        FrameMemoryHelper.map(memory).use { frame ->
            assertEquals(640, frame.width)
            assertEquals(480, frame.height)
            assertEquals(FrameMemoryHelper.FORMAT_JPEG, frame.format)
            assertEquals(fakeJpeg.size, frame.pixels.remaining())
        }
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
}
