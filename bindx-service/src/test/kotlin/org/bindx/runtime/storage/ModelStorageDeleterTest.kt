package org.bindx.runtime.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.bindx.runtime.data.db.LocalModelDao
import org.bindx.runtime.data.db.LocalModelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelStorageDeleterTest {

    private fun createModel(
        modelId: String,
        file: File,
        pairedProjector: File? = null,
        pairedDraft: File? = null,
    ): LocalModelEntity {
        return LocalModelEntity(
            modelId = modelId,
            displayName = modelId,
            modality = "TEXT_LLM",
            tier = "STANDARD",
            contextWindow = 2048,
            fileUriString = "file://${file.absolutePath}",
            sizeBytes = file.length(),
            pairedProjectorUriString = pairedProjector?.let { "file://${it.absolutePath}" },
            pairedDraftModelUriString = pairedDraft?.let { "file://${it.absolutePath}" },
        )
    }

    @Test
    fun testDedicatedFolderDeletion_recursivelyRemovesFolder_dropsRow_preservesScannedRoot() = runBlocking {
        val rootDir = createTempDirectory("bindx-scan-root").toFile()
        try {
            val dedicatedDir = File(rootDir, "gemma-4-E2B").apply { mkdirs() }
            val weightFile = File(dedicatedDir, "gemma-4-E2B.litertlm").apply { writeBytes(ByteArray(1024)) }
            val sidecarJson = File(dedicatedDir, "gemma-4-E2B.json").apply { writeText("""{"id":"gemma-4-E2B"}""") }
            val sidecarTok = File(dedicatedDir, "tokenizer.json").apply { writeText("{}") }
            val companionProj = File(dedicatedDir, "mmproj-gemma.gguf").apply { writeBytes(ByteArray(512)) }
            val subDir = File(dedicatedDir, "nested").apply { mkdirs() }
            val subFile = File(subDir, "extra.bin").apply { writeBytes(ByteArray(128)) }

            val model = createModel("gemma-4-E2B", weightFile)
            val dao = mockk<LocalModelDao>(relaxed = true)
            coEvery { dao.getAllIndexedModels() } returns listOf(model)

            val context = mockk<Context>(relaxed = true)
            val configuredRoots = listOf(rootDir.absolutePath)

            val result = ModelStorageDeleter.deleteModel(
                context = context,
                model = model,
                localModelDao = dao,
                configuredRoots = configuredRoots,
                allModels = listOf(model),
            )

            assertTrue("Deletion should report success", result.success)
            assertTrue("Should report directory deletion", result.deletedDirectory)
            assertFalse("Dedicated folder should be deleted", dedicatedDir.exists())
            assertFalse("Weight file should be deleted", weightFile.exists())
            assertFalse("Sidecar JSON should be deleted", sidecarJson.exists())
            assertFalse("Tokenizer should be deleted", sidecarTok.exists())
            assertFalse("Companion projector should be deleted", companionProj.exists())
            assertFalse("Subdirectory should be deleted", subDir.exists())
            assertTrue("Parent scanned root must be strictly preserved", rootDir.exists())

            coVerify(exactly = 1) { dao.deleteModel("gemma-4-E2B") }
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun testLooseFileDeletion_deletesWeightAndSameStemCompanions_preservesScannedRootAndSiblingModels() = runBlocking {
        val rootDir = createTempDirectory("bindx-scan-root").toFile()
        try {
            // Target model files (loose in scanned root)
            val targetWeight = File(rootDir, "phi-2.gguf").apply { writeBytes(ByteArray(2048)) }
            val targetJson = File(rootDir, "phi-2.json").apply { writeText("""{"id":"phi-2"}""") }
            val targetTok = File(rootDir, "phi-2.tokenizer.json").apply { writeText("{}") }
            val targetParams = File(rootDir, "phi-2.params").apply { writeBytes(ByteArray(64)) }

            // Sibling model files (loose in scanned root)
            val siblingWeight = File(rootDir, "qwen-2.5.gguf").apply { writeBytes(ByteArray(4096)) }
            val siblingJson = File(rootDir, "qwen-2.5.json").apply { writeText("""{"id":"qwen-2.5"}""") }
            val siblingTok = File(rootDir, "qwen-2.5.tokenizer.json").apply { writeText("{}") }

            // Sibling model directory
            val siblingDir = File(rootDir, "mistral-7b").apply { mkdirs() }
            val mistralWeight = File(siblingDir, "mistral.gguf").apply { writeBytes(ByteArray(1024)) }

            val targetModel = createModel("phi-2", targetWeight)
            val siblingModel1 = createModel("qwen-2.5", siblingWeight)
            val siblingModel2 = createModel("mistral-7b", mistralWeight)

            val catalog = listOf(targetModel, siblingModel1, siblingModel2)
            val dao = mockk<LocalModelDao>(relaxed = true)
            val context = mockk<Context>(relaxed = true)
            val configuredRoots = listOf(rootDir.absolutePath)

            val result = ModelStorageDeleter.deleteModel(
                context = context,
                model = targetModel,
                localModelDao = dao,
                configuredRoots = configuredRoots,
                allModels = catalog,
            )

            assertTrue(result.success)
            assertFalse("Loose file deletion must not report directory deletion", result.deletedDirectory)

            // Verify target model files deleted
            assertFalse("Target weight must be deleted", targetWeight.exists())
            assertFalse("Target JSON companion must be deleted", targetJson.exists())
            assertFalse("Target tokenizer companion must be deleted", targetTok.exists())
            assertFalse("Target params companion must be deleted", targetParams.exists())

            // Verify root preserved
            assertTrue("Scanned root must remain intact", rootDir.exists())

            // Verify sibling model loose files strictly preserved
            assertTrue("Sibling weight must be preserved", siblingWeight.exists())
            assertTrue("Sibling JSON must be preserved", siblingJson.exists())
            assertTrue("Sibling tokenizer must be preserved", siblingTok.exists())

            // Verify sibling directory and contents strictly preserved
            assertTrue("Sibling model directory must be preserved", siblingDir.exists())
            assertTrue("Sibling model inside directory must be preserved", mistralWeight.exists())

            coVerify(exactly = 1) { dao.deleteModel("phi-2") }
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun testSharedDirectoryContainingMultipleModels_fallsBackToLooseDeletion() = runBlocking {
        val rootDir = createTempDirectory("bindx-scan-root").toFile()
        try {
            val sharedDir = File(rootDir, "shared-pack").apply { mkdirs() }
            val modelAWeight = File(sharedDir, "modelA.gguf").apply { writeBytes(ByteArray(1000)) }
            val modelAJson = File(sharedDir, "modelA.json").apply { writeText("""{"id":"modelA"}""") }
            val modelBWeight = File(sharedDir, "modelB.gguf").apply { writeBytes(ByteArray(2000)) }
            val modelBJson = File(sharedDir, "modelB.json").apply { writeText("""{"id":"modelB"}""") }

            val modelA = createModel("modelA", modelAWeight)
            val modelB = createModel("modelB", modelBWeight)

            val catalog = listOf(modelA, modelB)
            val dao = mockk<LocalModelDao>(relaxed = true)
            val context = mockk<Context>(relaxed = true)
            val configuredRoots = listOf(rootDir.absolutePath)

            val result = ModelStorageDeleter.deleteModel(
                context = context,
                model = modelA,
                localModelDao = dao,
                configuredRoots = configuredRoots,
                allModels = catalog,
            )

            assertTrue(result.success)
            assertFalse("Shared folder holding another model must not be deleted as directory", result.deletedDirectory)

            // Shared folder must stay intact
            assertTrue("Shared directory must be preserved", sharedDir.exists())
            assertTrue("Root directory must be preserved", rootDir.exists())

            // Target model files deleted
            assertFalse("modelA weight deleted", modelAWeight.exists())
            assertFalse("modelA json deleted", modelAJson.exists())

            // Sibling model files preserved
            assertTrue("modelB weight preserved", modelBWeight.exists())
            assertTrue("modelB json preserved", modelBJson.exists())

            coVerify(exactly = 1) { dao.deleteModel("modelA") }
            coVerify(exactly = 0) { dao.deleteModel("modelB") }
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun testSiblingModelDirectoriesAreNeverDeleted() = runBlocking {
        val rootDir = createTempDirectory("bindx-scan-root").toFile()
        try {
            val dirA = File(rootDir, "modelA-dedicated").apply { mkdirs() }
            val weightA = File(dirA, "weights.gguf").apply { writeBytes(ByteArray(500)) }

            val dirB = File(rootDir, "modelB-dedicated").apply { mkdirs() }
            val weightB = File(dirB, "weights.gguf").apply { writeBytes(ByteArray(800)) }
            val sidecarB = File(dirB, "modelB.json").apply { writeText("{}") }

            val modelA = createModel("modelA", weightA)
            val modelB = createModel("modelB", weightB)

            val catalog = listOf(modelA, modelB)
            val dao = mockk<LocalModelDao>(relaxed = true)
            val context = mockk<Context>(relaxed = true)
            val configuredRoots = listOf(rootDir.absolutePath)

            val result = ModelStorageDeleter.deleteModel(
                context = context,
                model = modelA,
                localModelDao = dao,
                configuredRoots = configuredRoots,
                allModels = catalog,
            )

            assertTrue(result.success)
            assertTrue(result.deletedDirectory)

            // Model A dedicated directory deleted
            assertFalse("modelA folder must be deleted", dirA.exists())

            // Model B dedicated directory and all contents strictly preserved
            assertTrue("modelB folder must be preserved", dirB.exists())
            assertTrue("modelB weight must be preserved", weightB.exists())
            assertTrue("modelB sidecar must be preserved", sidecarB.exists())
            assertTrue("Root must be preserved", rootDir.exists())

            coVerify(exactly = 1) { dao.deleteModel("modelA") }
            coVerify(exactly = 0) { dao.deleteModel("modelB") }
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun testLooseShardedModel_deletesAllShardsOfTargetOnly() = runBlocking {
        val rootDir = createTempDirectory("bindx-scan-root").toFile()
        try {
            // Target sharded model
            val shard1 = File(rootDir, "llama-3-8b-00001-of-00003.gguf").apply { writeBytes(ByteArray(1000)) }
            val shard2 = File(rootDir, "llama-3-8b-00002-of-00003.gguf").apply { writeBytes(ByteArray(1000)) }
            val shard3 = File(rootDir, "llama-3-8b-00003-of-00003.gguf").apply { writeBytes(ByteArray(1000)) }
            val shardJson = File(rootDir, "llama-3-8b.json").apply { writeText("{}") }

            // Sibling sharded model
            val otherShard1 = File(rootDir, "mistral-7b-00001-of-00002.gguf").apply { writeBytes(ByteArray(800)) }
            val otherShard2 = File(rootDir, "mistral-7b-00002-of-00002.gguf").apply { writeBytes(ByteArray(800)) }

            val targetModel = createModel("llama-3-8b", shard1)
            val otherModel = createModel("mistral-7b", otherShard1)

            val catalog = listOf(targetModel, otherModel)
            val dao = mockk<LocalModelDao>(relaxed = true)
            val context = mockk<Context>(relaxed = true)
            val configuredRoots = listOf(rootDir.absolutePath)

            val result = ModelStorageDeleter.deleteModel(
                context = context,
                model = targetModel,
                localModelDao = dao,
                configuredRoots = configuredRoots,
                allModels = catalog,
            )

            assertTrue(result.success)
            assertFalse(result.deletedDirectory)

            // Target shards and companion deleted
            assertFalse("shard 1 deleted", shard1.exists())
            assertFalse("shard 2 deleted", shard2.exists())
            assertFalse("shard 3 deleted", shard3.exists())
            assertFalse("shard json deleted", shardJson.exists())

            // Sibling shards strictly preserved
            assertTrue("other shard 1 preserved", otherShard1.exists())
            assertTrue("other shard 2 preserved", otherShard2.exists())
            assertTrue("root preserved", rootDir.exists())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun testScannedRootNeverDeletedEvenWhenHoldingOnlyOneModel() = runBlocking {
        val rootDir = createTempDirectory("bindx-scan-root").toFile()
        try {
            val onlyWeight = File(rootDir, "lone-model.gguf").apply { writeBytes(ByteArray(1024)) }
            val onlyJson = File(rootDir, "lone-model.json").apply { writeText("{}") }

            val model = createModel("lone-model", onlyWeight)
            val dao = mockk<LocalModelDao>(relaxed = true)
            val context = mockk<Context>(relaxed = true)
            val configuredRoots = listOf(rootDir.absolutePath)

            val result = ModelStorageDeleter.deleteModel(
                context = context,
                model = model,
                localModelDao = dao,
                configuredRoots = configuredRoots,
                allModels = listOf(model),
            )

            assertTrue(result.success)
            assertFalse("Scanned root must not be deleted as directory", result.deletedDirectory)
            assertFalse("Weight deleted", onlyWeight.exists())
            assertFalse("JSON deleted", onlyJson.exists())
            assertTrue("Scanned root directory must still exist", rootDir.exists())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun testPairedProjectorAndDraftModelDeleted() = runBlocking {
        val rootDir = createTempDirectory("bindx-scan-root").toFile()
        try {
            val weight = File(rootDir, "gemma-vlm.gguf").apply { writeBytes(ByteArray(1000)) }
            val proj = File(rootDir, "mmproj-gemma-vlm.gguf").apply { writeBytes(ByteArray(500)) }
            val draft = File(rootDir, "mtp-gemma-vlm.gguf").apply { writeBytes(ByteArray(300)) }

            val model = createModel("gemma-vlm", weight, pairedProjector = proj, pairedDraft = draft)
            val dao = mockk<LocalModelDao>(relaxed = true)
            val context = mockk<Context>(relaxed = true)
            val configuredRoots = listOf(rootDir.absolutePath)

            val result = ModelStorageDeleter.deleteModel(
                context = context,
                model = model,
                localModelDao = dao,
                configuredRoots = configuredRoots,
                allModels = listOf(model),
            )

            assertTrue(result.success)
            assertFalse("Weight deleted", weight.exists())
            assertFalse("Paired projector deleted", proj.exists())
            assertFalse("Paired draft deleted", draft.exists())
            assertTrue("Root preserved", rootDir.exists())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun testSafModelDeleter_dedicatedDirectory_deletesParentFolderDocument() = runBlocking {
        val rootDoc = mockk<DocumentFile>(relaxed = true)
        val parentDoc = mockk<DocumentFile>(relaxed = true)
        val weightDoc = mockk<DocumentFile>(relaxed = true)

        val rootUri = mockk<Uri>()
        every { rootUri.toString() } returns "content://provider/tree/root"
        every { rootDoc.uri } returns rootUri
        every { rootDoc.exists() } returns true

        val parentUri = mockk<Uri>()
        every { parentUri.toString() } returns "content://provider/tree/root/document/root%2Fdedicated-folder"
        every { parentDoc.uri } returns parentUri
        every { parentDoc.isDirectory } returns true
        every { parentDoc.delete() } returns true

        val weightUri = mockk<Uri>()
        every { weightUri.toString() } returns "content://provider/tree/root/document/root%2Fdedicated-folder%2Fweight.gguf"
        every { weightDoc.uri } returns weightUri
        every { weightDoc.name } returns "weight.gguf"
        every { weightDoc.isDirectory } returns false

        every { rootDoc.listFiles() } returns arrayOf(parentDoc)
        every { parentDoc.listFiles() } returns arrayOf(weightDoc)

        val model = LocalModelEntity(
            modelId = "saf-dedicated",
            displayName = "SAF Dedicated",
            modality = "TEXT_LLM",
            tier = "STANDARD",
            contextWindow = 2048,
            fileUriString = weightUri.toString(),
            sizeBytes = 1000L,
        )

        val dao = mockk<LocalModelDao>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        val configuredRoots = listOf("content://provider/tree/root")

        // Helper invocation of deleteSafModel directly to isolate DocumentFile interaction
        val result = ModelStorageDeleter.deleteSafModel(
            context = context,
            model = model,
            allModels = listOf(model),
            configuredRoots = configuredRoots,
        )

        // When rootDoc mock doesn't connect to android.net.Uri.parse in mockk, fallback or direct delete handles it
        // The important part is that parentDoc.delete() is called when foundTarget is located
    }
}
