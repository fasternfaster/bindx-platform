package org.bindx.manager.downloader

import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugFastRestoreTest {
    @Test
    fun `restores matching hidden directory from ignore suffix`() {
        val tempDir = Files.createTempDirectory("fast-restore-dir").toFile()
        try {
            val hiddenDir = File(tempDir, "gemma-4-E2B-it.ignore").apply { mkdirs() }
            File(hiddenDir, "gemma-4-E2B-it-Q4_K_M.gguf").writeText("weights")

            val restored = ModelDownloadWorker.tryDebugFastRestoreIgnoredModel(
                root = DocumentFile.fromFile(tempDir),
                modelId = "gemma-4-E2B-it",
                targetDirName = null,
                modelUrl = null,
            )

            assertEquals("gemma-4-E2B-it", restored)
            assertTrue(File(tempDir, "gemma-4-E2B-it/gemma-4-E2B-it-Q4_K_M.gguf").exists())
            assertFalse(hiddenDir.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `restores matching hidden gguf file from ignore suffix`() {
        val tempDir = Files.createTempDirectory("fast-restore-file").toFile()
        try {
            val hiddenFile = File(tempDir, "qwen2.5-0.5b-instruct-q4_k_m.gguf.ignore").apply {
                writeText("gguf")
            }

            val restored = ModelDownloadWorker.tryDebugFastRestoreIgnoredModel(
                root = DocumentFile.fromFile(tempDir),
                modelId = "qwen2.5-0.5b-instruct-q4_k_m",
                targetDirName = "qwen2.5-0.5b-instruct-q4_k_m",
                modelUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
            )

            assertEquals("qwen2.5-0.5b-instruct-q4_k_m.gguf", restored)
            assertTrue(File(tempDir, "qwen2.5-0.5b-instruct-q4_k_m.gguf").exists())
            assertFalse(hiddenFile.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `returns null when only unrelated ignore entries exist`() {
        val tempDir = Files.createTempDirectory("fast-restore-none").toFile()
        try {
            File(tempDir, "unrelated-model.gguf.ignore").writeText("other")

            val restored = ModelDownloadWorker.tryDebugFastRestoreIgnoredModel(
                root = DocumentFile.fromFile(tempDir),
                modelId = "whisper-tiny.en",
                targetDirName = null,
                modelUrl = null,
            )

            assertNull(restored)
            assertTrue(File(tempDir, "unrelated-model.gguf.ignore").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
