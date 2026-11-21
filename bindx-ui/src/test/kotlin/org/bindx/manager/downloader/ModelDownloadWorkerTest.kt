package org.bindx.manager.downloader

import androidx.documentfile.provider.FakeDocumentFile
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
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
    fun testExecutePackageDownload_shortFileWithManifestIsNotFinished(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("short-pkg", true)
        val manifestFile = targetDir.createFile("application/json", ModelDownloadWorker.MANIFEST_FILE_NAME) as FakeDocumentFile
        manifestFile.outputStream.write("{}".toByteArray())
        val weightFile = targetDir.createFile("application/octet-stream", "weights.bin") as FakeDocumentFile
        weightFile.outputStream.write("no".toByteArray())

        var networkCalls = 0
        val client = OkHttpClient.Builder().addInterceptor { _ ->
            networkCalls++
            throw IOException("short file must continue")
        }.build()

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = client,
            targetDir = targetDir,
            modelId = "short-pkg",
            displayName = "Short",
            entries = listOf(ModelDownloadWorker.PackageFileEntry("weights.bin", "https://example.com/weights.bin", 13L)),
            manifestJson = null,
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
        )

        assertFalse(success)
        assertTrue(networkCalls > 0)
        assertFalse(weightIsComplete(2L, 13L, hasManifest = true))
        assertTrue(weightIsComplete(13L, 13L))
        assertFalse(weightIsComplete(8L, 0L))
        assertTrue(weightIsComplete(8L, 0L, hasManifest = true))
    }

    @Test
    fun testExecutePackageDownload_addonKeepsExistingManifest(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("phonon", true)
        val manifest = targetDir.createFile("application/json", ModelDownloadWorker.MANIFEST_FILE_NAME) as FakeDocumentFile
        manifest.outputStream.write("""{"id":"phonon"}""".toByteArray())
        val voices = targetDir.createDirectory("voices") as FakeDocumentFile
        val existing = voices.createFile("application/octet-stream", "Zoey (US).bin") as FakeDocumentFile
        existing.outputStream.write(ByteArray(8))

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("alfie-voice".toByteArray().toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = client,
            targetDir = targetDir,
            modelId = "phonon",
            displayName = "Phonon",
            entries = listOf(
                ModelDownloadWorker.PackageFileEntry(
                    "voices/Alfie (UK).safetensors",
                    "https://example.com/alfie",
                    11L,
                ),
            ),
            manifestJson = """{"id":"replaced"}""",
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
            keepExistingManifest = true,
        )

        assertTrue(success)
        val kept = targetDir.findFile(ModelDownloadWorker.MANIFEST_FILE_NAME) as FakeDocumentFile
        assertEquals("""{"id":"phonon"}""", kept.outputStream.toString("UTF-8"))
        assertEquals(1, targetDir.children.count { it.name == ModelDownloadWorker.MANIFEST_FILE_NAME && !it.isDeleted })
        assertNotNull(voices.findFile("Alfie (UK).safetensors"))
        assertNotNull(voices.findFile("Zoey (US).bin"))
    }

    @Test
    fun testExecutePackageDownload_addonFailureKeepsExistingManifest(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("phonon", true)
        val manifest = targetDir.createFile("application/json", ModelDownloadWorker.MANIFEST_FILE_NAME) as FakeDocumentFile
        manifest.outputStream.write("""{"id":"phonon"}""".toByteArray())

        val client = OkHttpClient.Builder().addInterceptor { _ ->
            throw IOException("addon failed")
        }.build()

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = client,
            targetDir = targetDir,
            modelId = "phonon",
            displayName = "Phonon",
            entries = listOf(
                ModelDownloadWorker.PackageFileEntry("voices/Alfie (UK).safetensors", "https://example.com/alfie", 11L),
            ),
            manifestJson = """{"id":"replaced"}""",
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
            keepExistingManifest = true,
        )

        assertFalse(success)
        val kept = targetDir.findFile(ModelDownloadWorker.MANIFEST_FILE_NAME) as FakeDocumentFile
        assertEquals("""{"id":"phonon"}""", kept.outputStream.toString("UTF-8"))
        assertNull(ModelDownloadWorker.findNestedDocumentFile(targetDir, "voices/Alfie (UK).safetensors"))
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

    @Test
    fun testExecutePackageDownload_stopDeletesThePartialAndSkipsTheManifest(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("stopped-pkg", true)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("partial-bytes".toByteArray().toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = client,
            targetDir = targetDir,
            modelId = "stopped-pkg",
            displayName = "Stopped",
            entries = listOf(ModelDownloadWorker.PackageFileEntry("weights.bin", "https://example.com/weights.bin", 13L)),
            manifestJson = "{}",
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
            shouldStop = { true },
            onError = { error("A stop is not a download failure: $it") },
        )

        assertFalse(success)
        assertNull(targetDir.findFile("weights.bin"))
        assertNull(targetDir.findFile(ModelDownloadWorker.MANIFEST_FILE_NAME))
    }

    @Test
    fun testExecutePackageDownload_pauseKeepsThePartial(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("paused-pkg", true)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("partial-bytes".toByteArray().toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = client,
            targetDir = targetDir,
            modelId = "paused-pkg",
            displayName = "Paused",
            entries = listOf(ModelDownloadWorker.PackageFileEntry("weights.bin", "https://example.com/weights.bin", 13L)),
            manifestJson = "{}",
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
            shouldStop = { true },
            discardPartialOnStop = { false },
        )

        assertFalse(success)
        assertNotNull(targetDir.findFile("weights.bin"))
        assertNull(targetDir.findFile(ModelDownloadWorker.MANIFEST_FILE_NAME))
    }

    @Test
    fun testResumeMath_keepsAnUnknownSizeAndReadsTheRealTotal() {
        assertEquals(5L, resumeFromByte(5L, 0L))
        assertEquals(-1L, resumeFromByte(13L, 13L))
        assertEquals(0L, resumeFromByte(0L, 13L))
        assertEquals(5L, storedByteCount(-1L, 5L))
        assertEquals(9L, storedByteCount(9L, 0L))
        assertEquals(16L, httpDownloadTotal(5L, 206, 11L, "bytes 5-15/16"))
        assertEquals(5_794_787_328L, resolvedDownloadTotal(-1L, 5_794_787_328L))
        assertEquals(807_694_464L, bestObservedTotal(-1L, 807_694_464L))
        assertEquals(300L, packageReportedTotal(listOf(100L, 200L), 0, 999L, 0L, 0L))
        assertEquals(800L, packageReportedTotal(listOf(0L, 0L), 0, 500L, 800L, 0L))
        assertEquals(700L, packageReportedTotal(listOf(0L, 0L), 1, 200L, 0L, 500L))
        assertTrue(rangeWasIgnored(5L, 200, 16L))
        assertFalse(rangeWasIgnored(5L, 200, 3L))
        assertFalse(rangeWasIgnored(5L, 206, 11L))
        assertTrue(rangeUnsatisfiedMeansComplete(63_221_984L, "bytes */63221984"))
        assertFalse(rangeUnsatisfiedMeansComplete(63_221_984L, "bytes */65011712"))
        assertFalse(rangeUnsatisfiedMeansComplete(63_221_984L, null))
        assertFalse(rangeUnsatisfiedMeansComplete(0L, null))
        assertTrue(rangeUnsatisfiedMeansComplete(13L, null, expectedSize = 13L))
        assertFalse(rangeUnsatisfiedMeansComplete(10L, "bytes */10", expectedSize = 13L))
        assertTrue(rangeUnsatisfiedMeansComplete(10L, "bytes */10"))
    }

    @Test
    fun testExecutePackageDownload_rangePastEndOfAShortFileDoesNotPublishIt(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("piper-en-us-joe", true)
        val existing = FakeDocumentFile("en_US-joe-medium.onnx", false, lengthBytes = 10L)
        targetDir.children.add(existing)
        val ranges = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            ranges += chain.request().header("Range")
            val body = "nope".toByteArray().toResponseBody("text/plain".toMediaType())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(416)
                .message("Range Not Satisfiable")
                .header("Content-Range", "bytes */10")
                .body(body)
                .build()
        }.build()

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = client,
            targetDir = targetDir,
            modelId = "piper-en-us-joe",
            displayName = "Piper Voice Joe",
            entries = listOf(ModelDownloadWorker.PackageFileEntry("en_US-joe-medium.onnx", "https://example.com/joe.onnx", 13L)),
            manifestJson = """{"manifest_version":1,"id":"piper-en-us-joe"}""",
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
            openAppendStream = { file -> (file as FakeDocumentFile).outputStream },
        )

        assertFalse(success)
        assertFalse(existing.isDeleted)
        assertEquals(listOf("bytes=10-"), ranges)
        assertNull(targetDir.findFile(ModelDownloadWorker.MANIFEST_FILE_NAME))
    }

    @Test
    fun testExecutePackageDownload_rangePastEndAtTheCatalogSizeKeepsTheFinishedFile(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("piper-en-us-joe", true)
        val existing = FakeDocumentFile("en_US-joe-medium.onnx", false, lengthBytes = 10L)
        targetDir.children.add(existing)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val body = "nope".toByteArray().toResponseBody("text/plain".toMediaType())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(416)
                .message("Range Not Satisfiable")
                .header("Content-Range", "bytes */10")
                .body(body)
                .build()
        }.build()

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = client,
            targetDir = targetDir,
            modelId = "piper-en-us-joe",
            displayName = "Piper Voice Joe",
            entries = listOf(ModelDownloadWorker.PackageFileEntry("en_US-joe-medium.onnx", "https://example.com/joe.onnx", 10L)),
            manifestJson = """{"manifest_version":1,"id":"piper-en-us-joe"}""",
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
            openAppendStream = { file -> (file as FakeDocumentFile).outputStream },
        )

        assertTrue(success)
        assertFalse(existing.isDeleted)
        assertNotNull(targetDir.findFile(ModelDownloadWorker.MANIFEST_FILE_NAME))
    }

    @Test
    fun testExecutePackageDownload_unknownSizeResumesInsteadOfRestarting(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("resume-pkg", true)
        val existing = FakeDocumentFile("weights.bin", false, lengthBytes = 5L)
        targetDir.children.add(existing)
        val ranges = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            ranges += chain.request().header("Range")
            val body = "56789".toByteArray().toResponseBody("application/octet-stream".toMediaType())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes 5-9/10")
                .body(body)
                .build()
        }.build()

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = client,
            targetDir = targetDir,
            modelId = "resume-pkg",
            displayName = "Resume",
            entries = listOf(ModelDownloadWorker.PackageFileEntry("weights.bin", "https://example.com/weights.bin", 0L)),
            manifestJson = "{}",
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
            openAppendStream = { file -> (file as FakeDocumentFile).outputStream },
            expectedTotalBytes = 10L,
        )

        assertTrue(success)
        assertFalse(existing.isDeleted)
        assertEquals(listOf("bytes=5-"), ranges)
        assertEquals("56789", existing.outputStream.toString("UTF-8"))
    }

    @Test
    fun testExecutePackageDownload_fullResponseSkipsTheSavedPrefix(): Unit = runBlocking {
        val targetDir = FakeDocumentFile("skip-pkg", true)
        val existing = FakeDocumentFile("weights.bin", false, lengthBytes = 5L)
        targetDir.children.add(existing)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val body = "0123456789".toByteArray().toResponseBody("application/octet-stream".toMediaType())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body)
                .build()
        }.build()

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = client,
            targetDir = targetDir,
            modelId = "skip-pkg",
            displayName = "Skip",
            entries = listOf(ModelDownloadWorker.PackageFileEntry("weights.bin", "https://example.com/weights.bin", 0L)),
            manifestJson = "{}",
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
            openAppendStream = { file -> (file as FakeDocumentFile).outputStream },
        )

        assertTrue(success)
        assertFalse(existing.isDeleted)
        assertEquals("56789", existing.outputStream.toString("UTF-8"))
    }

    @Test
    fun testExecutePackageDownload_unpacksTarBz2AndDeletesTheArchive(): Unit = runBlocking {
        val archive = sampleTarBz2()
        val targetDir = FakeDocumentFile("x-asr", true)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(archive.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()
        val manifestJson = JSONObject().apply {
            put("manifest_version", 1)
            put("id", "x-asr")
            put("engine", "SHERPA_ONNX")
            put(
                "entry_points",
                JSONObject().apply {
                    put("encoder", "encoder.int8.onnx")
                    put("decoder", "decoder.onnx")
                    put("joiner", "joiner.int8.onnx")
                    put("tokens", "tokens.txt")
                },
            )
        }.toString()
        val archiveName = "model.tar.bz2"

        val success = ModelDownloadWorker.executePackageDownload(
            httpClient = client,
            targetDir = targetDir,
            modelId = "x-asr",
            displayName = "X-ASR",
            entries = listOf(ModelDownloadWorker.PackageFileEntry(archiveName, "https://example.com/$archiveName", archive.size.toLong())),
            manifestJson = manifestJson,
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
            openInputStream = { file -> (file as FakeDocumentFile).outputStream.toByteArray().inputStream() },
        )

        assertTrue(success)
        assertNull(targetDir.findFile(archiveName))
        assertEquals("enc", (targetDir.findFile("encoder.int8.onnx") as FakeDocumentFile).outputStream.toString("UTF-8"))
        assertEquals("dec", (targetDir.findFile("decoder.onnx") as FakeDocumentFile).outputStream.toString("UTF-8"))
        assertEquals("joi", (targetDir.findFile("joiner.int8.onnx") as FakeDocumentFile).outputStream.toString("UTF-8"))
        assertEquals("tok", (targetDir.findFile("tokens.txt") as FakeDocumentFile).outputStream.toString("UTF-8"))
        val wavDir = targetDir.findFile("test_wavs")
        assertEquals("wav", (wavDir!!.findFile("0.wav") as FakeDocumentFile).outputStream.toString("UTF-8"))
        val manifest = JSONObject((targetDir.findFile("bindx.json") as FakeDocumentFile).outputStream.toString("UTF-8"))
        assertEquals("SHERPA_ONNX", manifest.getString("engine"))

        var networkCalls = 0
        val again = OkHttpClient.Builder().addInterceptor { chain ->
            networkCalls++
            chain.proceed(chain.request())
        }.build()
        val second = ModelDownloadWorker.executePackageDownload(
            httpClient = again,
            targetDir = targetDir,
            modelId = "x-asr",
            displayName = "X-ASR",
            entries = listOf(ModelDownloadWorker.PackageFileEntry(archiveName, "https://example.com/$archiveName", archive.size.toLong())),
            manifestJson = manifestJson,
            sidecarJson = null,
            createTargetFile = { parent, name -> parent.createFile("application/octet-stream", name) },
            openOutputStream = { file -> (file as FakeDocumentFile).outputStream },
            openInputStream = { file -> (file as FakeDocumentFile).outputStream.toByteArray().inputStream() },
        )
        assertTrue(second)
        assertEquals(0, networkCalls)
    }

    @Test
    fun buildPackageManifestJson_synthesizesCanonicalEntryPointsForSherpaPiperAndGguf() {
        val sherpa = JSONObject(
            buildPackageManifestJson(
                manifestJson = null,
                sidecarJson = null,
                modelId = "sample-sherpa",
                displayName = "Sample Sherpa",
                entries = listOf(
                    ModelDownloadWorker.PackageFileEntry("encoder.int8.onnx", "https://example.com/e"),
                    ModelDownloadWorker.PackageFileEntry("decoder.onnx", "https://example.com/d"),
                    ModelDownloadWorker.PackageFileEntry("joiner.int8.onnx", "https://example.com/j"),
                    ModelDownloadWorker.PackageFileEntry("tokens.txt", "https://example.com/t"),
                ),
            ),
        )
        assertEquals(1, sherpa.getInt("manifest_version"))
        assertEquals("SHERPA_ONNX", sherpa.getString("engine"))
        assertEquals("STT", sherpa.getString("modality"))
        val sherpaEp = sherpa.getJSONObject("entry_points")
        assertEquals("encoder.int8.onnx", sherpaEp.getString("encoder"))
        assertEquals("decoder.onnx", sherpaEp.getString("decoder"))
        assertEquals("joiner.int8.onnx", sherpaEp.getString("joiner"))
        assertEquals("tokens.txt", sherpaEp.getString("tokens"))

        val piper = JSONObject(
            buildPackageManifestJson(
                manifestJson = null,
                sidecarJson = null,
                modelId = "sample-piper",
                displayName = "Sample Piper",
                entries = listOf(
                    ModelDownloadWorker.PackageFileEntry("voice.onnx", "https://example.com/v.onnx"),
                    ModelDownloadWorker.PackageFileEntry("voice.onnx.json", "https://example.com/v.onnx.json"),
                ),
            ),
        )
        assertEquals(1, piper.getInt("manifest_version"))
        assertEquals("PIPER", piper.getString("engine"))
        assertEquals("TTS", piper.getString("modality"))
        val piperEp = piper.getJSONObject("entry_points")
        assertEquals("voice.onnx", piperEp.getString("model"))
        assertEquals("voice.onnx.json", piperEp.getString("config"))

        val gguf = JSONObject(
            buildPackageManifestJson(
                manifestJson = null,
                sidecarJson = null,
                modelId = "sample-vlm",
                displayName = "Sample VLM",
                entries = listOf(
                    ModelDownloadWorker.PackageFileEntry("model-q4.gguf", "https://example.com/w.gguf"),
                    ModelDownloadWorker.PackageFileEntry("mmproj-f16.gguf", "https://example.com/m.gguf"),
                    ModelDownloadWorker.PackageFileEntry("model-mtp.gguf", "https://example.com/d.gguf"),
                ),
            ),
        )
        assertEquals(1, gguf.getInt("manifest_version"))
        assertEquals("LLAMA_CPP", gguf.getString("engine"))
        val ggufEp = gguf.getJSONObject("entry_points")
        assertEquals("model-q4.gguf", ggufEp.getString("weights"))
        assertEquals("mmproj-f16.gguf", ggufEp.getString("mmproj"))
        assertEquals("model-mtp.gguf", ggufEp.getString("draft"))
    }

    private fun sampleTarBz2(): ByteArray {
        val bos = ByteArrayOutputStream()
        BZip2CompressorOutputStream(bos).use { bz ->
            TarArchiveOutputStream(bz).use { tar ->
                fun add(path: String, text: String) {
                    val bytes = text.toByteArray()
                    val entry = TarArchiveEntry(path)
                    entry.size = bytes.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(bytes)
                    tar.closeArchiveEntry()
                }
                add("sherpa-pack/encoder.int8.onnx", "enc")
                add("sherpa-pack/decoder.onnx", "dec")
                add("sherpa-pack/joiner.int8.onnx", "joi")
                add("sherpa-pack/tokens.txt", "tok")
                add("sherpa-pack/test_wavs/0.wav", "wav")
            }
        }
        return bos.toByteArray()
    }
}
