package org.bindx.chat.viewmodel

import java.io.File
import java.nio.file.Files
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.GeneratedImage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Typed image events become Spoke-owned files, never data URIs. */
class GeneratedImageFilesTest {

    private fun tempDir(): File = Files.createTempDirectory("spoke-img").toFile().apply { deleteOnExit() }

    @Test
    fun progressLabelFromTypedStep() {
        assertEquals(
            "Generating\u2026 40% (step 2/5)",
            GeneratedImageFiles.progressLabel(DiffusionProgress(step = 2, totalSteps = 5, percent = 40)),
        )
    }

    @Test
    fun imageMarkdownUsesFileUriAndSafeAlt() {
        val f = File("/data/user/0/org.bindx.chat/files/generated_images/img_1.png")
        val md = GeneratedImageFiles.imageMarkdown("a [cat] (on)\nmat", f)
        // Host-JVM absolutePath differs on Windows; on device it is /data/user/0/... -> file:///data/...
        assertEquals("![a cat on mat](file://${f.absolutePath})", md)
        assertTrue(md.contains("](file://"))
        assertFalse(md.contains("data:image/"))
        assertEquals("image", GeneratedImageFiles.sanitizeAlt("  ()  "))
    }

    @Test
    fun previewFilesArePerStepAndDeletable() {
        val cache = tempDir()
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        val p1 = GeneratedImageFiles.writePreview(cache, "req:1", DiffusionPreview(1, 5, 512, 512, bytes = bytes))
        val p2 = GeneratedImageFiles.writePreview(cache, "req:1", DiffusionPreview(2, 5, 512, 512, bytes = bytes))
        val other = GeneratedImageFiles.writePreview(cache, "req:2", DiffusionPreview(1, 5, 512, 512, bytes = bytes))
        assertNotNull(p1)
        assertNotNull(p2)
        assertTrue(p1!!.name.endsWith(".jpg"))
        assertTrue(p1.path != p2!!.path)
        assertArrayEquals(bytes, p1.readBytes())
        GeneratedImageFiles.deletePreviews(cache, "req:1")
        assertFalse(p1.exists())
        assertFalse(p2.exists())
        assertTrue(other!!.exists())
    }

    @Test
    fun importFinalCopiesHubFileIntoSpokeStorage() {
        val hub = File(tempDir(), "img_hub.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())) }
        val files = tempDir()
        val image = GeneratedImage(filePath = hub.absolutePath, width = 512, height = 512, byteSize = hub.length())
        val copied = GeneratedImageFiles.importFinal(files, image, nowMs = 123L)
        assertNotNull(copied)
        assertEquals(File(File(files, GeneratedImageFiles.IMAGE_DIR), "img_123.png").absolutePath, copied!!.absolutePath)
        assertArrayEquals(hub.readBytes(), copied.readBytes())
    }

    @Test
    fun importFinalReturnsNullWhenNothingReadable() {
        val image = GeneratedImage(filePath = "/nonexistent/hub/img.png", width = 512, height = 512, byteSize = 1L)
        assertNull(GeneratedImageFiles.importFinal(tempDir(), image))
    }
}
