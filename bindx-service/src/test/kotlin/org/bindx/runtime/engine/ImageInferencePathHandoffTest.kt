package org.bindx.runtime.engine

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.GeneratedImage
import org.bindx.core.IInferenceCallback
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.service.ImageInferencePath
import org.bindx.runtime.service.InferenceMemoryStaging
import org.bindx.runtime.service.PipedCallback
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageInferencePathHandoffTest {
    @Test
    fun textUnloadPrecedesHandoffWhenEvictionDemandedAndAuditReferencesThePngFile() = runBlocking {
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        var dispatched = false
        var closedAfterDispatch = false
        every { writeEnd.close() } answers { closedAfterDispatch = dispatched }
        val order = mutableListOf<String>()
        val seen = slot<InferenceRequest>()
        val specJson = slot<String>()
        val image = File.createTempFile("bindx-img", ".png")
        image.writeBytes(byteArrayOf(1, 2, 3, 4))
        image.deleteOnExit()
        val audits = mutableListOf<InferenceAuditLog>()
        val path = path(audits, isLlmLoaded = true, lowMemory = true) { worker ->
            every { worker.unloadResident(any()) } answers { order += "unload:${invocation.args[0]}" }
            every { worker.executeInference(capture(seen), any(), any(), any(), capture(specJson)) } answers {
                dispatched = true
                order += "execute"
                assertNull(invocation.args[2])
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(
                    3,
                    0,
                    40L,
                    JSONObject()
                        .put("imageFile", image.absolutePath)
                        .put("promptTokens", 2)
                        .put("completionTokens", 4)
                        .put("appliedParamsJson", """{"loadDurationMs":9,"coldLoad":true}""")
                        .toString(),
                )
            }
        }
        path.execute(
            request = InferenceRequest(
                requestId = "img",
                prompt = "a cat",
                modality = Modality.TEXT_TO_IMAGE,
                imageParams = ImageGenerationParams(
                    steps = 20,
                    cfgScale = 4.5f,
                    seed = 99L,
                    negativePrompt = "none",
                    inspectAllSteps = true,
                ),
            ),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(mockk<IInferenceCallback>(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        assertEquals(listOf("unload:TEXT", "execute"), order)
        assertTrue(closedAfterDispatch)
        assertEquals(20, JSONObject(specJson.captured).getInt("steps"))
        assertEquals(4.5f, JSONObject(specJson.captured).getDouble("cfgScale").toFloat())
        assertEquals(99L, JSONObject(specJson.captured).getLong("seed"))
        assertEquals("none", JSONObject(specJson.captured).getString("negativePrompt"))
        assertTrue(JSONObject(specJson.captured).getBoolean("inspectAllSteps"))
        assertEquals(20, seen.captured.imageParams?.steps)
        val row = audits.single()
        assertEquals(2, row.promptTokens)
        assertEquals(4, row.completionTokens)
        assertEquals(40L, row.durationMs)
        // Audit references the PNG by file URI; inline Base64 froze the Inspector Raw view.
        assertEquals("![a cat](file://${image.absolutePath})\n\n", row.responseText)
        assertTrue(!row.responseText!!.contains("base64"))
        assertTrue(row.appliedParamsJson!!.contains("loadDurationMs"))
    }

    @Test
    fun typedImageEventsRelayToClientBeforeCompleteWithReadOnlyFd() = runBlocking {
        // Progress / preview / final image are typed Lane 1 events.
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        val image = File.createTempFile("bindx-img", ".png")
        image.writeBytes(byteArrayOf(1, 2, 3, 4))
        image.deleteOnExit()
        val progress = DiffusionProgress(step = 1, totalSteps = 2, percent = 50, elapsedMillis = 10L)
        val preview = DiffusionPreview(step = 1, totalSteps = 2, width = 512, height = 512, bytes = byteArrayOf(9, 9))
        val generated = GeneratedImage(
            filePath = image.absolutePath,
            width = 512,
            height = 512,
            byteSize = 4L,
            appliedParams = ImageGenerationParams(steps = 2, seed = 7L),
        )
        val path = path(mutableListOf()) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onDiffusionProgress(progress)
                callback.onDiffusionPreview(preview)
                callback.onImageGenerated(generated)
                callback.onExecutionFinished(
                    0,
                    0,
                    40L,
                    JSONObject()
                        .put("imageFile", image.absolutePath)
                        .put("promptTokens", 2)
                        .toString(),
                )
            }
        }
        val order = mutableListOf<String>()
        val client = mockk<IInferenceCallback>(relaxed = true)
        val relayed = slot<GeneratedImage>()
        every { client.onDiffusionProgress(any()) } answers { order += "progress:${(invocation.args[0] as DiffusionProgress).step}" }
        every { client.onDiffusionPreview(any()) } answers { order += "preview:${(invocation.args[0] as DiffusionPreview).bytes.size}" }
        every { client.onImageGenerated(capture(relayed)) } answers { order += "image" }
        every { client.onComplete(any()) } answers { order += "complete" }
        val fd = mockk<ParcelFileDescriptor>(relaxed = true)
        var fdClosed = false
        every { fd.close() } answers { fdClosed = true }
        val piped = PipedCallback(client, null)
        piped.openImageFd = { requested ->
            assertEquals(image.absolutePath, requested)
            fd
        }
        path.execute(
            request = InferenceRequest(requestId = "img4", prompt = "a cat", modality = Modality.TEXT_TO_IMAGE),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = piped,
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        assertEquals(listOf("progress:1", "preview:2", "image", "complete"), order)
        assertTrue(relayed.captured.imageFd === fd)
        assertEquals(image.absolutePath, relayed.captured.filePath)
        assertEquals(7L, relayed.captured.appliedParams?.seed)
        assertTrue("daemon closes its fd copy after the Binder write", fdClosed)
    }

    @Test
    fun dispatchFailureClosesTheWriteEnd() = runBlocking {
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        var dispatched = false
        var closedAfterDispatch = false
        every { writeEnd.close() } answers { closedAfterDispatch = dispatched }
        val path = path(mutableListOf()) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                dispatched = true
                throw IllegalStateException("transact failed")
            }
        }
        path.execute(
            request = InferenceRequest(requestId = "img2", prompt = "a cat", modality = Modality.TEXT_TO_IMAGE),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(mockk<IInferenceCallback>(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        assertTrue(closedAfterDispatch)
    }

    @Test
    fun coResidencyPreservedWhenLlmLoadedAndHeadroomPermits() = runBlocking {
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        val order = mutableListOf<String>()
        val image = File.createTempFile("bindx-img", ".png")
        image.writeBytes(byteArrayOf(1, 2, 3, 4))
        image.deleteOnExit()
        val audits = mutableListOf<InferenceAuditLog>()
        // Flagship device: 12GB total, 4.5GB avail -> permissible footprint fits 1.2GB diffusion without evicting 2GB LLM
        val path = path(
            audits,
            isLlmLoaded = true,
            lowMemory = false,
            availMemBytes = 4500L * 1024 * 1024,
            totalMemBytes = 12L * 1024 * 1024 * 1024,
        ) { worker ->
            every { worker.unloadResident(any()) } answers { order += "unload:${invocation.args[0]}" }
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                order += "execute"
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(
                    3,
                    0,
                    40L,
                    JSONObject()
                        .put("imageFile", image.absolutePath)
                        .put("promptTokens", 2)
                        .put("completionTokens", 4)
                        .put("appliedParamsJson", """{"loadDurationMs":9,"coldLoad":true}""")
                        .toString(),
                )
            }
        }
        path.execute(
            request = InferenceRequest(requestId = "img3", prompt = "a cat", modality = Modality.TEXT_TO_IMAGE),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(mockk<IInferenceCallback>(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        // Verified: zero unload:TEXT called! Co-residency preserved!
        assertEquals(listOf("execute"), order)
    }

    private fun path(
        audits: MutableList<InferenceAuditLog>,
        isLlmLoaded: Boolean = false,
        lowMemory: Boolean = false,
        availMemBytes: Long = 4L * 1024 * 1024 * 1024,
        totalMemBytes: Long = 12L * 1024 * 1024 * 1024,
        stubWorker: (IInferenceWorker) -> Unit,
    ): ImageInferencePath {
        val worker = mockk<IInferenceWorker>(relaxed = true)
        stubWorker(worker)
        val lifecycle = mockk<LifecycleManager>(relaxed = true)
        every { lifecycle.isModelLoaded } returns AtomicBoolean(isLlmLoaded)
        every { lifecycle.residentKinds() } returns if (isLlmLoaded) setOf(ResidencyEviction.TEXT) else emptySet()
        every { lifecycle.loadedModelId } returns if (isLlmLoaded) "gemma" else null
        every { lifecycle.loadedModelModality } returns if (isLlmLoaded) Modality.TEXT_LLM else null
        every { lifecycle.loadedModelSizeBytes } returns if (isLlmLoaded) 2L * 1024 * 1024 * 1024 else 0L
        val context = mockk<Context>(relaxed = true)
        val am = mockk<ActivityManager>(relaxed = true)
        every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns am
        every { am.getMemoryInfo(any()) } answers {
            val mi = invocation.args[0] as ActivityManager.MemoryInfo
            mi.availMem = availMemBytes
            mi.totalMem = totalMemBytes
            mi.lowMemory = lowMemory
        }
        val app = mockk<BindXApplication>(relaxed = true)
        every { app.lifecycleManager } returns lifecycle
        return ImageInferencePath(
            context = context,
            app = app,
            memory = InferenceMemoryStaging(context, app),
            activeJobs = ConcurrentHashMap<String, Job>(),
            openWorker = { worker },
            tuningPrefs = { mockk<SharedPreferences>(relaxed = true) },
            insertAudit = { audits += it },
            recordAppTokens = { _, _, _ -> },
        )
    }

    private fun model() = LocalModelEntity(
        modelId = "sd",
        displayName = "SD",
        modality = Modality.TEXT_TO_IMAGE,
        tier = "NANO",
        contextWindow = 0,
        fileUriString = "file:///tmp/sd.bin",
        sizeBytes = 10L,
    )

    private fun appInfo() = AuthorizedApp(
        packageName = "org.bindx.chat",
        certHash = "cert",
        appName = "Spoke",
        allowedModalities = Modality.TEXT_TO_IMAGE,
    )
}
