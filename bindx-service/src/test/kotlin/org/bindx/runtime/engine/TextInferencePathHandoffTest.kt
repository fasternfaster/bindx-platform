package org.bindx.runtime.engine

import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.TextPipeHelper
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.service.InferenceMemoryStaging
import org.bindx.runtime.service.PipedCallback
import org.bindx.runtime.service.TextInferencePath
import org.bindx.runtime.service.TtsWarmState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextInferencePathHandoffTest {
    @Test
    fun daemonClosesLane2WriteEndAfterHandoffAndAuditsWorkerTotals() = runBlocking {
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        var dispatched = false
        var closedAfterDispatch = false
        every { writeEnd.close() } answers {
            closedAfterDispatch = dispatched
        }
        val audits = mutableListOf<InferenceAuditLog>()
        val path = path(audits) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                dispatched = true
                val callback = invocation.args[3] as IInferenceWorkerCallback
                val large = invocation.args[2] as ParcelFileDescriptor?
                assertNull(large)
                callback.onExecutionFinished(
                    4,
                    17,
                    99L,
                    """{"responseText":"hello","completionTokens":2,"loadDurationMs":3,"ttftMs":4,"coldLoad":true}""",
                )
            }
        }
        val statsSlot = slot<org.bindx.core.InferenceStats>()
        val clientCallback = mockk<IInferenceCallback>(relaxed = true)
        every { clientCallback.onComplete(capture(statsSlot)) } returns Unit
        path.execute(
            request = InferenceRequest(requestId = "r1", prompt = "hello", modality = "TEXT_LLM"),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(clientCallback, null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        assertTrue(closedAfterDispatch)
        assertEquals(1, audits.size)
        assertEquals(17, audits[0].promptTokens)
        assertEquals(99L, audits[0].durationMs)
        assertEquals("hello", audits[0].promptText)
        assertEquals(2, audits[0].completionTokens)
        assertTrue(statsSlot.isCaptured)
        assertEquals(3L, statsSlot.captured.loadMs)
        assertEquals(4L, statsSlot.captured.ttftMs)
        assertTrue(statsSlot.captured.isColdLoad)
        assertEquals(99L, statsSlot.captured.durationMs)
        assertEquals(17, statsSlot.captured.promptTokens)
        assertEquals(2, statsSlot.captured.completionTokens)
    }

    @Test
    fun largePromptUsesSecondPipeAndKeepsAuditText() = runBlocking {
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        val prompt = "a".repeat(TextPipeHelper.PIPE_THRESHOLD_BYTES)
        val seenPrompt = slot<InferenceRequest>()
        val audits = mutableListOf<InferenceAuditLog>()
        val path = path(audits) { worker ->
            every { worker.executeInference(capture(seenPrompt), any(), any(), any(), any()) } answers {
                val large = invocation.args[2] as ParcelFileDescriptor?
                assertTrue(large != null)
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(1, 200_000, 50L, """{"responseText":"ok","completionTokens":1,"coldLoad":false}""")
            }
        }
        path.execute(
            request = InferenceRequest(requestId = "r2", prompt = prompt, modality = "TEXT_LLM"),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(mockk<IInferenceCallback>(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        assertEquals("", seenPrompt.captured.prompt)
        assertEquals(prompt, audits.single().promptText)
        assertEquals(200_000, audits.single().promptTokens)
        assertEquals(50L, audits.single().durationMs)
    }

    @Test
    fun dispatchFailureClosesWriteEndAndAuditsError() = runBlocking {
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        var closed = false
        every { writeEnd.close() } answers { closed = true }
        val audits = mutableListOf<InferenceAuditLog>()
        val path = path(audits, open = { error("bind failed") })
        path.execute(
            request = InferenceRequest(requestId = "r3", prompt = "hello", modality = "TEXT_LLM"),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(mockk<IInferenceCallback>(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        assertTrue(closed)
        assertEquals("[ERROR] bind failed", audits.single().responseText)
        assertEquals(0, audits.single().completionTokens)
    }

    @Test
    fun attachedFramePersistsToCacheAndBindsAuditUri() = runBlocking {
        val tempDir = java.io.File.createTempFile("bindx-cache", "")
        tempDir.delete()
        tempDir.mkdirs()
        tempDir.deleteOnExit()

        val mockContext = mockk<android.content.Context>(relaxed = true)
        every { mockContext.cacheDir } returns tempDir

        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        val audits = mutableListOf<InferenceAuditLog>()
        val path = path(audits, context = mockContext) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(1, 10, 50L, """{"responseText":"I see a dog","completionTokens":4}""")
            }
        }

        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
        val buf = java.nio.ByteBuffer.allocateDirect(fakeJpeg.size)
        buf.put(fakeJpeg)
        buf.flip()

        val req = org.bindx.core.FrameMemoryHelper.attachCompressed(
            InferenceRequest(requestId = "r_attach", prompt = "what is this?", modality = "VISION"),
            buf,
            100,
            100,
            org.bindx.core.FrameMemoryHelper.FORMAT_JPEG,
        )

        path.execute(
            request = req,
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(mockk<IInferenceCallback>(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )

        assertEquals(1, audits.size)
        val log = audits.single()
        org.junit.Assert.assertNotNull(log.attachmentUri)
        assertTrue(log.attachmentUri!!.startsWith("file://"))
        assertTrue(log.attachmentUri!!.endsWith("req_r_attach.jpg"))
        assertTrue(log.promptText!!.startsWith("![Attached Image]("))
        assertTrue(log.promptText!!.contains("what is this?"))
    }

    private fun path(
        audits: MutableList<InferenceAuditLog>,
        open: (suspend () -> IInferenceWorker)? = null,
        context: android.content.Context = mockk(relaxed = true),
        stubWorker: (IInferenceWorker) -> Unit = {},
    ): TextInferencePath {
        val worker = mockk<IInferenceWorker>(relaxed = true)
        stubWorker(worker)
        val lifecycle = mockk<org.bindx.runtime.engine.LifecycleManager>(relaxed = true)
        every { lifecycle.isModelLoaded } returns AtomicBoolean(false)
        every { lifecycle.loadedModelId } returns null
        every { lifecycle.loadedModelModality } returns null
        every { lifecycle.loadedAccelerationPreference } returns null
        val app = mockk<BindXApplication>(relaxed = true)
        every { app.lifecycleManager } returns lifecycle
        val prefs = mockk<SharedPreferences>(relaxed = true)
        return TextInferencePath(
            context = context,
            app = app,
            memory = InferenceMemoryStaging(mockk(relaxed = true), app),
            activeJobs = ConcurrentHashMap<String, Job>(),
            ttsWarm = TtsWarmState(),
            openWorker = open ?: { worker },
            tuningPrefs = { prefs },
            insertAudit = { audits += it },
            recordAppTokens = { _, _, _ -> },
        )
    }

    private fun model() = LocalModelEntity(
        modelId = "m1",
        displayName = "Test",
        modality = "TEXT_LLM",
        tier = "NANO",
        contextWindow = 2048,
        fileUriString = "file:///tmp/model.gguf",
        sizeBytes = 10L,
    )

    private fun appInfo() = AuthorizedApp(
        packageName = "org.bindx.chat",
        certHash = "cert",
        appName = "Spoke",
        allowedModalities = "TEXT_LLM",
    )
}
