package org.bindx.runtime.privacy

import java.io.File
import org.bindx.runtime.data.db.InferenceAuditLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AuditDeletionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun log(
        id: Long,
        response: String?,
        attachment: String? = null,
        audio: String? = null,
        image: String? = null,
    ) = InferenceAuditLog(
        id = id,
        requestId = "r$id",
        sessionId = "s",
        packageName = "org.bindx.chat",
        appName = "Spoke",
        modality = "TEXT_TO_IMAGE",
        promptText = "p",
        responseText = response,
        promptTokens = 1,
        completionTokens = 1,
        routeUsed = "Local",
        durationMs = 1,
        attachmentUri = attachment,
        audioUri = audio,
        imageUri = image,
    )

    @Test
    fun onlyReturnsReferencedFilesInsideOwnedRoots() {
        val owned = tempFolder.newFolder("owned")
        val attachDir = File(owned, "attachment_cache").apply { mkdirs() }
        val outside = tempFolder.newFolder("outside")
        val img = File(owned, "generated_images/a.png").apply {
            parentFile!!.mkdirs()
            writeText("x")
        }
        val textOnlyImg = File(owned, "generated_images/text_only.png").apply {
            parentFile!!.mkdirs()
            writeText("x")
        }
        val wav = File(owned, "tts_audio/a.wav").apply {
            parentFile!!.mkdirs()
            writeText("x")
        }
        val textOnlyWav = File(owned, "stt_audio/b.wav").apply {
            parentFile!!.mkdirs()
            writeText("x")
        }
        val attach = File(attachDir, "req_1.jpg").apply { writeText("x") }
        val foreign = File(outside, "secret.png").apply { writeText("x") }
        val escape = "${owned.absolutePath}/../outside/secret.png"

        val files = AuditDeletion.referencedMediaFiles(
            logs = listOf(
                log(1, null, attachment = "req_1.jpg", image = "file://${img.absolutePath}"),
                log(2, null, image = "file://${foreign.absolutePath}"),
                log(3, null, attachment = "file:///does/not/exist.jpg", image = "file://$escape"),
                log(4, null, audio = "file://${wav.absolutePath}"),
                // Bracketed audio text and markdown file links are not references: only typed columns are.
                log(5, "[WAV Audio: 1 bytes, file: ${textOnlyWav.absolutePath}]"),
                log(6, "![textOnly](file://${textOnlyImg.absolutePath})"),
            ),
            roots = listOf(owned),
            attachmentDir = attachDir,
        ).map { it.canonicalFile }.toSet()

        assertEquals(setOf(img.canonicalFile, attach.canonicalFile, wav.canonicalFile), files)
        assertTrue(foreign.exists())
        assertTrue(textOnlyWav.exists())
        assertTrue(textOnlyImg.exists())
    }
}
