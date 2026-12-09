package org.bindx.chat.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatBackupManagerTest {
    @Test
    fun `defaultBackupFileName and normalizeBackupFileName format zip names cleanly`() {
        val date = LocalDate.of(2026, 12, 8)
        assertEquals("Spoke_Chat_Backup_2026-12-08.zip", ChatBackupManager.defaultBackupFileName(date))
        assertEquals("my_backup.zip", ChatBackupManager.normalizeBackupFileName("my_backup", date))
        assertEquals("custom.zip", ChatBackupManager.normalizeBackupFileName("custom.zip", date))
        assertEquals("Spoke_Chat_Backup_2026-12-08.zip", ChatBackupManager.normalizeBackupFileName("   ", date))
    }

    @Test
    fun `export and import round-trips trees, branches, pins, quotes, and local attachments`() {
        val tempRoot = Files.createTempDirectory("spoke_backup_test").toFile()
        try {
            val sourceFile = File(tempRoot, "note.txt").apply { writeText("attached text") }
            val tree = ConversationTree(sessionId = "sess-1", title = "Project Plan")
            val quote = InlineQuote(id = "q1", text = "Key requirement", sourceNodeId = "ai0")
            val u1 = tree.addRootMessage(
                sender = "USER",
                text = "Check [[quote:q1]]",
                attachments = listOf(
                    AttachmentItem(
                        name = "note.txt",
                        mimeType = "text/plain",
                        uriString = sourceFile.toURI().toString(),
                    ),
                ),
                quotes = listOf(quote),
            )
            val a1 = tree.appendChild(u1.id, "AI", "First answer")
            a1.branchName = "Main"
            a1.pinned = true
            val summary = SessionSummary("sess-1", "Project Plan", 1_700_000_000_000L)

            val zipOut = ByteArrayOutputStream()
            val exportRes = ChatBackupManager.exportToStream(listOf(summary to tree), zipOut)
            assertEquals(1, exportRes.sessionCount)
            assertEquals(1, exportRes.attachmentCount)

            val bytes = zipOut.toByteArray()
            val validation = ChatBackupManager.validateArchive(ByteArrayInputStream(bytes))
            assertTrue(validation is BackupValidationResult.Valid)
            assertEquals(1, (validation as BackupValidationResult.Valid).sessionCount)

            val restoredDir = File(tempRoot, "restored")
            val saved = mutableListOf<Pair<SessionSummary, ConversationTree>>()
            val restoreRes = ChatBackupManager.importFromStream(
                input = ByteArrayInputStream(bytes),
                existingSessionIds = setOf("sess-1"),
                attachmentsDir = restoredDir,
            ) { s, t -> saved.add(s to t) }

            assertEquals(1, restoreRes.restoredCount)
            assertEquals(1, restoreRes.renamedCount)
            assertEquals(1, restoreRes.attachmentCount)

            val (restoredSummary, restoredTree) = saved.single()
            assertTrue(restoredSummary.id != "sess-1")
            assertEquals("Project Plan", restoredSummary.title)
            val restoredUser = restoredTree.nodes.values.first { it.sender == "USER" }
            assertEquals(1, restoredUser.quotes.size)
            assertEquals("Key requirement", restoredUser.quotes[0].text)
            val restoredUri = restoredUser.attachments.single().uriString!!
            assertTrue(restoredUri.startsWith("file:"))
            val restoredFile = File(java.net.URI(restoredUri))
            assertTrue(restoredFile.exists())
            assertEquals("attached text", restoredFile.readText())
            val restoredAi = restoredTree.nodes.values.first { it.sender == "AI" }
            assertEquals("Main", restoredAi.branchName)
            assertTrue(restoredAi.pinned)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `validateArchive rejects zip-slip, missing manifest, and bad schema`() {
        val zipSlip = ByteArrayOutputStream()
        ZipOutputStream(zipSlip).use { zip ->
            zip.putNextEntry(ZipEntry("../evil.txt"))
            zip.write("bad".toByteArray())
            zip.closeEntry()
        }
        assertTrue(
            ChatBackupManager.validateArchive(ByteArrayInputStream(zipSlip.toByteArray()))
                is BackupValidationResult.Invalid,
        )

        val noManifest = ByteArrayOutputStream()
        ZipOutputStream(noManifest).use { zip ->
            zip.putNextEntry(ZipEntry("chats/a.json"))
            zip.write("{}".toByteArray())
            zip.closeEntry()
        }
        assertTrue(
            ChatBackupManager.validateArchive(ByteArrayInputStream(noManifest.toByteArray()))
                is BackupValidationResult.Invalid,
        )

        val badSchema = ByteArrayOutputStream()
        ZipOutputStream(badSchema).use { zip ->
            zip.putNextEntry(ZipEntry(ChatBackupManager.MANIFEST_ENTRY))
            zip.write("""{"schemaVersion":99,"app":"org.bindx.chat","sessions":[]}""".toByteArray())
            zip.closeEntry()
        }
        assertTrue(
            ChatBackupManager.validateArchive(ByteArrayInputStream(badSchema.toByteArray()))
                is BackupValidationResult.Invalid,
        )
    }
}
