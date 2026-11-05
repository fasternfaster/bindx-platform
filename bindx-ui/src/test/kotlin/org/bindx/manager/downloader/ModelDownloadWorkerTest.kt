package org.bindx.manager.downloader

import androidx.documentfile.provider.FakeDocumentFile
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelDownloadWorkerTest {

    @Test
    fun testSubdirectoryProvisioning_singleLevel() {
        val root = FakeDocumentFile("root", true)
        val result = ModelDownloadWorker.getOrCreateSubdirectory(root, "voices")
        assertNotNull(result)
        assertTrue(result!!.isDirectory)
        assertEquals("voices", result.name)

        // Idempotent: re-lookup returns existing
        val reFound = ModelDownloadWorker.getOrCreateSubdirectory(root, "voices")
        assertEquals(result, reFound)
    }

    @Test
    fun testSubdirectoryProvisioning_nestedMultiLevel() {
        val root = FakeDocumentFile("root", true)
        val result = ModelDownloadWorker.getOrCreateSubdirectory(root, "a/b/c")
        assertNotNull(result)
        assertEquals("c", result!!.name)
        assertTrue(result.isDirectory)

        val foundA = root.findFile("a")
        assertNotNull(foundA)
        val foundB = foundA!!.findFile("b")
        assertNotNull(foundB)
        val foundC = foundB!!.findFile("c")
        assertEquals(result, foundC)
    }

    @Test
    fun testSubdirectoryProvisioning_collisionWithFileFails() {
        val root = FakeDocumentFile("root", true)
        root.createFile("text/plain", "voices") // file, not directory

        val result = ModelDownloadWorker.getOrCreateSubdirectory(root, "voices")
        assertNull(result)
    }

    @Test
    fun testFindNestedDocumentFile() {
        val root = FakeDocumentFile("root", true)
        val directFile = root.createFile("application/octet-stream", "model.onnx")

        val voicesDir = root.createDirectory("voices")!!
        val voiceFile = voicesDir.createFile("application/octet-stream", "default.safetensors")

        val foundDirect = ModelDownloadWorker.findNestedDocumentFile(root, "model.onnx")
        assertEquals(directFile, foundDirect)

        val foundNested = ModelDownloadWorker.findNestedDocumentFile(root, "voices/default.safetensors")
        assertEquals(voiceFile, foundNested)

        val notFound = ModelDownloadWorker.findNestedDocumentFile(root, "voices/missing.bin")
        assertNull(notFound)

        val missingDir = ModelDownloadWorker.findNestedDocumentFile(root, "other/missing.bin")
        assertNull(missingDir)
    }

    @Test
    fun testExecutePackageDownload_sequentialStreamingAndAtomicManifestEmission(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("phonon-test", true)

        val fakeClient = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            val content = when {
                url.contains("flow_lm.onnx") -> "mock-onnx-bytes"
                url.contains("default.safetensors") -> "mock-voice-bytes"
                else -> "mock-other"
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(content.toByteArray().toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()

        val progressUpdates = mutableListOf<Int>()

        val entries = listOf(
            ModelDownloadWorker.PackageFileEntry("flow_lm.onnx", "https://example.com/flow_lm.onnx", 15L),
            ModelDownloadWorker.PackageFileEntry("voices/default.safetensors", "https://example.com/voices/default.safetensors", 16L),
        )

        val manifestJson = JSONObject().apply {
            put("manifest_version", 1)
            put("id", "phonon-test")
            put("display_name", "Phonon Test")
            put("modality", "TEXT_TO_SPEECH")
            put("tier", "NANO")
        }.toString()

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = fakeClient,
            targetDir = targetDir,
            modelId = "phonon-test",
            displayName = "Phonon Test",
            entries = entries,
            manifestJson = manifestJson,
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
            onProgress = { progressUpdates.add(it) },
        )

        assertTrue(success)

        // Verify nested folder and files exist
        val flowLm = targetDir.findFile("flow_lm.onnx") as? FakeDocumentFile
        assertNotNull(flowLm)
        assertEquals("mock-onnx-bytes", flowLm!!.outputStream.toString("UTF-8"))

        val voicesDir = targetDir.findFile("voices") as? FakeDocumentFile
        assertNotNull(voicesDir)
        val voiceSafetensors = voicesDir!!.findFile("default.safetensors") as? FakeDocumentFile
        assertNotNull(voiceSafetensors)
        assertEquals("mock-voice-bytes", voiceSafetensors!!.outputStream.toString("UTF-8"))

        // Verify bindx.json exists and contains manifest_version 1
        val manifestDoc = targetDir.findFile(ModelDownloadWorker.MANIFEST_FILE_NAME) as? FakeDocumentFile
        assertNotNull(manifestDoc)
        val written = JSONObject(manifestDoc!!.outputStream.toString("UTF-8"))
        assertEquals(1, written.getInt("manifest_version"))
        assertEquals("phonon-test", written.getString("id"))
        assertEquals("Phonon Test", written.getString("display_name"))

        // Verify aggregate progress reached 100
        assertTrue(progressUpdates.contains(100))
    }

    @Test
    fun testExecutePackageDownload_alreadyDownloadedReturnsTrueImmediately(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("existing-pkg", true)

        val manifestFile = targetDir.createFile("application/json", ModelDownloadWorker.MANIFEST_FILE_NAME) as FakeDocumentFile
        manifestFile.outputStream.write("{}".toByteArray())

        val weightFile = targetDir.createFile("application/octet-stream", "weights.bin") as FakeDocumentFile
        weightFile.outputStream.write("bytes".toByteArray())

        var networkCalls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            networkCalls++
            chain.proceed(chain.request())
        }.build()

        val entries = listOf(
            ModelDownloadWorker.PackageFileEntry("weights.bin", "https://example.com/weights.bin", 5L),
        )

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = client,
            targetDir = targetDir,
            modelId = "existing-pkg",
            displayName = "Existing",
            entries = entries,
            manifestJson = null,
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
        )

        assertTrue(success)
        assertEquals(0, networkCalls)
    }

    @Test
    fun testExecutePackageDownload_networkFailureDeletesPartialFileAndOmitsBindxJson(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("failing-pkg", true)

        val failingClient = OkHttpClient.Builder().addInterceptor { _ ->
            throw IOException("Network connection aborted")
        }.build()

        val entries = listOf(
            ModelDownloadWorker.PackageFileEntry("flow_lm.onnx", "https://example.com/flow_lm.onnx", 100L),
        )

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = failingClient,
            targetDir = targetDir,
            modelId = "failing-pkg",
            displayName = "Failing",
            entries = entries,
            manifestJson = "{}",
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
        )

        assertFalse(success)

        // Target file was deleted upon failure
        val file = targetDir.findFile("flow_lm.onnx")
        assertNull(file)

        // bindx.json was NEVER created
        val manifest = targetDir.findFile(ModelDownloadWorker.MANIFEST_FILE_NAME)
        assertNull(manifest)
    }
}
