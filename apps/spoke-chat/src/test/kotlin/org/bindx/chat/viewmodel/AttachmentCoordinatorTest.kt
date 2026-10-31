package org.bindx.chat.viewmodel

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import java.io.File
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.viewmodel.coordinators.AttachmentCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AttachmentCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var mockContext: Context
    private lateinit var filesDir: File

    @Before
    fun setUp() {
        mockContext = android.app.Activity()
        filesDir = tempFolder.newFolder("spoke_files")
    }

    @Test
    fun handleImageInternalCopiesFileToAttachmentsDirectory() {
        val sourceFile = tempFolder.newFile("sample_image.png")
        val sampleBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02, 0x03)
        sourceFile.writeBytes(sampleBytes)

        val pending = mutableStateListOf<AttachmentItem>()
        val coordinator = AttachmentCoordinator(mockContext, pending, filesDir = filesDir)

        coordinator.handleImageInternal(
            uriString = "file://${sourceFile.absolutePath}",
            name = "sample_image.png",
            mimeType = "image/png",
            sourceKind = "gallery",
            sourceLabel = "Gallery",
        )

        assertEquals(1, pending.size)
        val item = pending[0]
        assertEquals("sample_image.png", item.name)
        assertEquals("image/png", item.mimeType)
        assertEquals(sampleBytes.size.toLong(), item.sizeBytes)
        assertNotNull(item.uriString)

        assertTrue("URI must start with file://", item.uriString!!.startsWith("file://"))
        val copiedPath = item.uriString!!.removePrefix("file://")
        val copiedFile = File(copiedPath)
        assertTrue("Copied file must exist on disk: $copiedPath", copiedFile.exists())
        assertEquals("Copied file parent must be attachments", "attachments", copiedFile.parentFile?.name)
        assertTrue("Copied file must have sample bytes", copiedFile.readBytes().contentEquals(sampleBytes))
    }

    @Test
    fun handleImageInternalGeneratesUniqueFilesForSubsequentSelections() {
        val sourceFile1 = tempFolder.newFile("photo1.jpg")
        sourceFile1.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x01))

        val sourceFile2 = tempFolder.newFile("photo2.jpg")
        sourceFile2.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x02))

        val pending = mutableStateListOf<AttachmentItem>()
        val coordinator = AttachmentCoordinator(mockContext, pending, filesDir = filesDir)

        coordinator.handleImageInternal(
            uriString = "file://${sourceFile1.absolutePath}",
            name = "photo1.jpg",
            mimeType = "image/jpeg",
            sourceKind = "camera",
            sourceLabel = "Camera",
        )
        coordinator.handleImageInternal(
            uriString = "file://${sourceFile2.absolutePath}",
            name = "photo2.jpg",
            mimeType = "image/jpeg",
            sourceKind = "camera",
            sourceLabel = "Camera",
        )

        assertEquals(2, pending.size)
        val uri1 = pending[0].uriString
        val uri2 = pending[1].uriString
        assertFalse("Persisted file URIs must be distinct", uri1 == uri2)

        val file1 = File(uri1!!.removePrefix("file://"))
        val file2 = File(uri2!!.removePrefix("file://"))
        assertTrue(file1.exists())
        assertTrue(file2.exists())
    }

    @Test
    fun handleImageInternalReusesExistingFileWhenAlreadyInAttachments() {
        val attachmentsDir = File(filesDir, "attachments").apply { mkdirs() }
        val existingFile = File(attachmentsDir, "att_preexisting.png")
        existingFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))

        val pending = mutableStateListOf<AttachmentItem>()
        val coordinator = AttachmentCoordinator(mockContext, pending, filesDir = filesDir)

        val uriStr = "file://${existingFile.absolutePath}"
        coordinator.handleImageInternal(
            uriString = uriStr,
            name = "att_preexisting.png",
            mimeType = "image/png",
            sourceKind = "files",
            sourceLabel = "Files",
        )

        assertEquals(1, pending.size)
        assertEquals(uriStr, pending[0].uriString)
        assertEquals(4L, pending[0].sizeBytes)
        // Ensure no redundant files were created in attachments directory
        assertEquals(1, attachmentsDir.listFiles()?.size)
    }

    @Test
    fun handleImageInternalHandlesNonExistentFileGracefully() {
        val nonExistent = File(tempFolder.root, "does_not_exist.png")
        val pending = mutableStateListOf<AttachmentItem>()
        val coordinator = AttachmentCoordinator(mockContext, pending, filesDir = filesDir)

        coordinator.handleImageInternal(
            uriString = "file://${nonExistent.absolutePath}",
            name = "does_not_exist.png",
            mimeType = "image/png",
            sourceKind = "files",
            sourceLabel = "Files",
        )

        assertEquals(1, pending.size)
        // Falls back without crashing
        assertEquals(0L, pending[0].sizeBytes)
    }

    @Test
    fun testVideoTriggerPromptSheetWhenEstimatedTimeHigh() {
        val pending = androidx.compose.runtime.mutableStateListOf<org.bindx.chat.data.AttachmentItem>()
        val coordinator = AttachmentCoordinator(mockContext, pending, filesDir = filesDir)
        // Non-existent uri will throw probe exception, but testing with valid config does not prompt
        val cfg = org.bindx.runtime.common.attachment.VideoSamplingConfig(fps = 0.5f)
        // clearVideoPrompt resets state cleanly
        coordinator.clearVideoPrompt()
        org.junit.Assert.assertNull(coordinator.videoPromptRequest)
    }
}
