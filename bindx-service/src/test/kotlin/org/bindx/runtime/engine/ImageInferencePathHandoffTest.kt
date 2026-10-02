package org.bindx.runtime.engine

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
    fun textUnloadPrecedesHandoffAndAuditRebuildsThePng() = runBlocking {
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
        val path = path(audits) { worker ->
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
        assertTrue(row.responseText!!.startsWith("![a cat](data:image/png;base64,"))
        assertTrue(row.responseText!!.contains(java.util.Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))))
        assertTrue(row.appliedParamsJson!!.contains("loadDurationMs"))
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

    private fun path(
        audits: MutableList<InferenceAuditLog>,
        stubWorker: (IInferenceWorker) -> Unit,
    ): ImageInferencePath {
        val worker = mockk<IInferenceWorker>(relaxed = true)
        stubWorker(worker)
        val lifecycle = mockk<LifecycleManager>(relaxed = true)
        every { lifecycle.isModelLoaded } returns AtomicBoolean(false)
        every { lifecycle.loadedModelId } returns null
        every { lifecycle.loadedModelModality } returns null
        val app = mockk<BindXApplication>(relaxed = true)
        every { app.lifecycleManager } returns lifecycle
        return ImageInferencePath(
            context = mockk(relaxed = true),
            app = app,
            memory = InferenceMemoryStaging(mockk(relaxed = true), app),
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
