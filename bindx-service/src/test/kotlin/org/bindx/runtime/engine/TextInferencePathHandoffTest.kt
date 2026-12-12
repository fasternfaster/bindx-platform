package org.bindx.runtime.engine

import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.bindx.core.BindXError
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceAckReason
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.TextPipeHelper
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.WorkerProcessManager
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.service.CoupledSpeechAdmit
import org.bindx.runtime.service.InferenceMemoryStaging
import org.bindx.runtime.service.InferenceStatusNotifier
import org.bindx.runtime.service.PipedCallback
import org.bindx.runtime.service.TextInferencePath
import org.bindx.runtime.service.TtsWarmState
import org.bindx.runtime.service.coupledSpeechAdmit
import org.bindx.runtime.service.killsWorkerOnModelSwap
import org.bindx.runtime.service.loadDeathRetryContext
import org.bindx.runtime.service.overlapsResidentLlamaSpeech
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private suspend fun runTurnRecordingOrder(residentModelId: String?): List<String> {
        val order = mutableListOf<String>()
        val path = path(mutableListOf(), residentModelId = residentModelId) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                order += "worker"
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(1, 1, 1L, """{"responseText":"ok","completionTokens":1}""")
            }
        }
        val client = mockk<IInferenceCallback>(relaxed = true)
        every { client.onRoutingDecided(any()) } answers { order += "routing" }
        every { client.onStatusUpdate(any(), any(), any()) } answers { order += "status${invocation.args[0]}" }
        val piped = PipedCallback(client, null)
        piped.status = InferenceStatusNotifier(0L) { code, detail, elapsed -> piped.onStatusUpdate(code, detail, elapsed) }
        path.execute(
            request = InferenceRequest(requestId = "order", prompt = "hi", modality = "TEXT_LLM"),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = piped,
            startTime = System.currentTimeMillis(),
            tokenWriteEnd = mockk(relaxed = true),
        )
        return order
    }

    @Test
    fun aTurnThatNeedsALoadSaysLoadingBeforeRoutingAndBeforeTheWorkerIsEvenAsked() = runBlocking {
        // Phone 2026-10-27: the first Load status came 1.6 s after Send because the worker process was still
        // starting; the client counted Read until then.
        val order = runTurnRecordingOrder(residentModelId = null)
        assertEquals(listOf("status1", "routing", "worker"), order.take(3))
    }

    @Test
    fun aTurnOnAResidentModelSendsNoLoadStatusAtAll() = runBlocking {
        val order = runTurnRecordingOrder(residentModelId = "m1")
        assertEquals(listOf("routing", "worker"), order.take(2))
        assertFalse(order.any { it == "status1" || it == "status2" })
    }

    @Test
    fun modelSwapKillsTheWorkerBeforeTheNextLoad() = runBlocking {
        val order = mutableListOf<String>()
        val manager = mockk<WorkerProcessManager>(relaxed = true)
        coEvery { manager.recycleWorker(true) } answers { order += "kill" }
        val audits = mutableListOf<InferenceAuditLog>()
        val path = path(audits, residentModelId = "gemma-4-E2B-it", manager = manager) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                order += "load"
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(1, 1, 1L, """{"responseText":"ok","completionTokens":1}""")
            }
        }
        path.execute(
            request = InferenceRequest(requestId = "swap", prompt = "hi", modality = "TEXT_LLM"),
            selectedModel = model(id = "gemma-4-E4B-it"),
            appInfo = appInfo(),
            callback = PipedCallback(mockk<IInferenceCallback>(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
        assertEquals(listOf("kill", "load"), order)
        assertEquals(1, audits.size)
    }

    @Test
    fun preTokenDeathWalksDownBy2048AndKeepsThePipe() = runBlocking {
        val asked = 16384
        val stored = mutableMapOf<String, Any>()
        val prefs = recordingPrefs(stored, asked)
        val nCtxs = mutableListOf<Int>()
        var calls = 0
        val audits = mutableListOf<InferenceAuditLog>()
        val manager = mockk<WorkerProcessManager>(relaxed = true)
        every { manager.state() } returns WorkerConnectionState.DISCONNECTED
        val path = path(audits, manager = manager, prefs = prefs) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                calls++
                val nCtx = JSONObject(invocation.args[4] as String).getInt("nCtx")
                nCtxs += nCtx
                val callback = invocation.args[3] as IInferenceWorkerCallback
                if (nCtx > 10240) {
                    callback.onError(BindXError.ERROR_WORKER_CRASHED, "Inference worker process died")
                } else {
                    callback.onExecutionFinished(1, 1, 1L, """{"responseText":"ok","completionTokens":1}""")
                }
            }
        }
        val errors = mutableListOf<Int>()
        val acks = mutableListOf<InferenceAck>()
        val client = mockk<IInferenceCallback>(relaxed = true)
        every { client.onError(any(), any()) } answers { errors += invocation.args[0] as Int }
        every { client.onParamsAcknowledged(any()) } answers { acks += invocation.args[0] as InferenceAck }
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        var closedBeforeSuccess = 0
        every { writeEnd.close() } answers {
            if (calls < 4) closedBeforeSuccess++
        }
        path.execute(
            request = InferenceRequest(requestId = "die", prompt = "hi", modality = "VISION"),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(client, null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        assertEquals(listOf(16384, 14336, 12288, 10240), nCtxs)
        assertEquals(4, calls)
        assertEquals(emptyList<Int>(), errors)
        assertEquals(0, closedBeforeSuccess)
        assertEquals("ok", audits.single().responseText)
        io.mockk.coVerify(exactly = 0) { manager.recycleWorker(any()) }
        val cuts = acks.filter { InferenceAckReason.RESOURCE_CONSTRAINT in it.reasonList() }
        assertEquals(listOf(14336, 12288, 10240), cuts.map { it.providedContextTokens })
        assertTrue(cuts.all { it.askedContextTokens == asked })
        assertEquals(10240, stored[ModelTuningPrefs.ctxKey("m1")])
        assertEquals(asked, stored[ModelTuningPrefs.lmkdRejectedKey("m1")])
        assertEquals(true, stored[ModelTuningPrefs.lmkdFlagKey("m1")])
    }

    @Test
    fun deathAt512Surfaces510AndClosesThePipe() = runBlocking {
        val stored = mutableMapOf<String, Any>()
        val prefs = recordingPrefs(stored, 512)
        var calls = 0
        val audits = mutableListOf<InferenceAuditLog>()
        val path = path(audits, prefs = prefs) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                calls++
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onError(BindXError.ERROR_WORKER_CRASHED, "Inference worker process died")
            }
        }
        val errors = mutableListOf<Int>()
        val client = mockk<IInferenceCallback>(relaxed = true)
        every { client.onError(any(), any()) } answers { errors += invocation.args[0] as Int }
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        var clientClosed = false
        every { writeEnd.close() } answers { clientClosed = true }
        path.execute(
            request = InferenceRequest(requestId = "floor", prompt = "hi", modality = "TEXT_LLM"),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(client, null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        assertEquals(1, calls)
        assertEquals(listOf(BindXError.ERROR_WORKER_CRASHED), errors)
        assertTrue(clientClosed)
        assertFalse(stored.containsKey(ModelTuningPrefs.lmkdFlagKey("m1")))
    }

    @Test
    fun freshWorkerIsRecycledWhenTheDeadProcessIsStillConnected() = runBlocking {
        val order = mutableListOf<String>()
        val manager = mockk<WorkerProcessManager>(relaxed = true)
        every { manager.state() } returns WorkerConnectionState.READY
        io.mockk.coEvery { manager.recycleWorker(true) } answers { order += "recycle" }
        var calls = 0
        val audits = mutableListOf<InferenceAuditLog>()
        val path = path(audits, manager = manager) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                calls++
                order += "load"
                val callback = invocation.args[3] as IInferenceWorkerCallback
                if (calls == 1) {
                    callback.onError(BindXError.ERROR_WORKER_CRASHED, "Inference worker process died")
                } else {
                    callback.onExecutionFinished(1, 1, 1L, """{"responseText":"ok","completionTokens":1}""")
                }
            }
        }
        val errors = mutableListOf<Int>()
        val client = mockk<IInferenceCallback>(relaxed = true)
        every { client.onError(any(), any()) } answers { errors += invocation.args[0] as Int }
        path.execute(
            request = InferenceRequest(requestId = "fresh", prompt = "hi", modality = "TEXT_LLM"),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(client, null),
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
        assertEquals(listOf("load", "recycle", "load"), order)
        assertEquals(emptyList<Int>(), errors)
    }

    @Test
    fun otherErrorsDoNotBackoff() = runBlocking {
        var calls = 0
        val audits = mutableListOf<InferenceAuditLog>()
        val path = path(audits) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                calls++
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onError(BindXError.ERROR_INTERNAL, "load failed")
            }
        }
        val errors = mutableListOf<Int>()
        val client = mockk<IInferenceCallback>(relaxed = true)
        every { client.onError(any(), any()) } answers { errors += invocation.args[0] as Int }
        path.execute(
            request = InferenceRequest(requestId = "other", prompt = "hi", modality = "TEXT_LLM"),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(client, null),
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
        assertEquals(1, calls)
        assertEquals(listOf(BindXError.ERROR_INTERNAL), errors)
    }

    @Test
    fun splicedTokensDoNotRetryTheLoad() {
        assertNull(loadDeathRetryContext(4096, splicedBytes = 1))
        assertEquals(2048, loadDeathRetryContext(4096, splicedBytes = 0))
        assertNull(loadDeathRetryContext(512, splicedBytes = 0))
    }

    @Test
    fun sameModelKeepsTheWorker() {
        assertTrue(!killsWorkerOnModelSwap(null, "gemma-4-E4B-it"))
        assertTrue(!killsWorkerOnModelSwap("gemma-4-E4B-it", "gemma-4-E4B-it"))
        assertTrue(killsWorkerOnModelSwap("gemma-4-E2B-it", "gemma-4-E4B-it"))
    }

    @Test
    fun coupledSpeechWaitsUntilTheColdTextTurnPublishes() {
        assertEquals(CoupledSpeechAdmit.WAIT, coupledSpeechAdmit(overlapsResident = false, textHoldsMutex = true))
        assertEquals(CoupledSpeechAdmit.OVERLAP, coupledSpeechAdmit(overlapsResident = true, textHoldsMutex = true))
        assertEquals(CoupledSpeechAdmit.EXCLUSIVE, coupledSpeechAdmit(overlapsResident = false, textHoldsMutex = false))
        assertEquals(CoupledSpeechAdmit.EXCLUSIVE, coupledSpeechAdmit(overlapsResident = true, textHoldsMutex = false))
    }

    @Test
    fun residentLlamaSpeechOverlapsOnlyTheSameLoadedModel() {
        assertTrue(overlapsResidentLlamaSpeech("TTS", true, "lfm", "PREFER_GPU", "lfm", "PREFER_GPU"))
        assertTrue(overlapsResidentLlamaSpeech("tts", true, "lfm", "PREFER_GPU", "lfm", "PREFER_GPU"))
        assertFalse(overlapsResidentLlamaSpeech("TEXT_LLM", true, "lfm", "PREFER_GPU", "lfm", "PREFER_GPU"))
        assertFalse(overlapsResidentLlamaSpeech("TTS", false, "lfm", "PREFER_GPU", "lfm", "PREFER_GPU"))
        assertFalse(overlapsResidentLlamaSpeech("TTS", true, "lfm", "PREFER_GPU", "other", "PREFER_GPU"))
        assertFalse(overlapsResidentLlamaSpeech("TTS", true, "lfm", "PREFER_GPU", "lfm", "PREFER_NPU"))
        assertFalse(overlapsResidentLlamaSpeech("TTS", true, "lfm", "PREFER_GPU", null, null))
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

        // Two images in one request: the audit keeps a file per image, in order.
        val req = org.bindx.core.FrameMemoryHelper.attachFrames(
            InferenceRequest(requestId = "r_attach", prompt = "what is this?", modality = "VISION"),
            listOf(
                org.bindx.core.FrameMemoryHelper.FrameInput(buf.duplicate(), 100, 100, org.bindx.core.FrameMemoryHelper.FORMAT_JPEG),
                org.bindx.core.FrameMemoryHelper.FrameInput(buf.duplicate(), 100, 100, org.bindx.core.FrameMemoryHelper.FORMAT_JPEG),
            ),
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
        assertTrue(log.promptText!!.contains("req_r_attach_1.jpg"))
        assertEquals(2, Regex("""!\[Attached Image]\(""").findAll(log.promptText!!).count())
        assertTrue(log.promptText!!.contains("what is this?"))
    }

    private fun recordingPrefs(stored: MutableMap<String, Any>, savedCtx: Int): SharedPreferences {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        val key = ModelTuningPrefs.ctxKey("m1")
        every { prefs.contains(key) } returns true
        every { prefs.getInt(key, any()) } returns savedCtx
        every { prefs.edit() } returns editor
        every { editor.putInt(any(), any()) } answers {
            stored[invocation.args[0] as String] = invocation.args[1] as Int
            editor
        }
        every { editor.putBoolean(any(), any()) } answers {
            stored[invocation.args[0] as String] = invocation.args[1] as Boolean
            editor
        }
        every { editor.apply() } returns Unit
        return prefs
    }

    @Test
    fun concurrentTurnsAreSerializedByExecutionMutex() = runBlocking {
        val executionOrder = java.util.Collections.synchronizedList(mutableListOf<String>())
        val path = path(mutableListOf()) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                val req = invocation.args[0] as InferenceRequest
                executionOrder.add("start:" + req.requestId)
                Thread.sleep(50)
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(1, 1, 10L, null)
                executionOrder.add("end:" + req.requestId)
            }
        }
        val j1 = launch(kotlinx.coroutines.Dispatchers.IO) {
            path.execute(
                request = InferenceRequest(requestId = "turn1", prompt = "p1", modality = "TEXT_LLM"),
                selectedModel = model("m1"),
                appInfo = appInfo(),
                callback = PipedCallback(mockk(relaxed = true), null),
                startTime = 1L,
                tokenWriteEnd = mockk(relaxed = true),
            )
        }
        kotlinx.coroutines.delay(10)
        val j2 = launch(kotlinx.coroutines.Dispatchers.IO) {
            path.execute(
                request = InferenceRequest(requestId = "turn2", prompt = "p2", modality = "TEXT_LLM"),
                selectedModel = model("m1"),
                appInfo = appInfo(),
                callback = PipedCallback(mockk(relaxed = true), null),
                startTime = 1L,
                tokenWriteEnd = mockk(relaxed = true),
            )
        }
        j1.join()
        j2.join()
        assertEquals(listOf("start:turn1", "end:turn1", "start:turn2", "end:turn2"), executionOrder)
    }

    @Test
    fun growToCeilingStepsUpByMaxAnswerPlus512AndReportsStats() = runBlocking {
        val stored = mutableMapOf<String, Any>(
            ModelTuningPrefs.ctxKey("m1") to 8192,
            ModelTuningPrefs.growContextKey("m1") to true,
            ModelTuningPrefs.maxTokensKey("m1") to 1024,
        )
        val prefs = mapPrefs(stored)
        val capturedSpecs = mutableListOf<org.bindx.runtime.engine.worker.WorkerLoadSpec>()
        lateinit var lifecycle: LifecycleManager
        val path = path(
            mutableListOf(),
            residentModelId = "m1",
            residentNCtx = 2048,
            prefs = prefs,
            onLifecycleCreated = { lifecycle = it },
        ) { worker ->
            every { worker.countContextSuffix(any()) } returns 1500
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                capturedSpecs += org.bindx.runtime.engine.worker.WorkerLoadSpec.fromJson(invocation.args[4] as String)
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(1, 1500, 20L, """{"responseText":"ok","completionTokens":4}""")
            }
        }
        val statsSlot = slot<org.bindx.core.InferenceStats>()
        val client = mockk<IInferenceCallback>(relaxed = true)
        every { client.onComplete(capture(statsSlot)) } returns Unit
        val statuses = mutableListOf<Int>()
        every { client.onStatusUpdate(any(), any(), any()) } answers { statuses += invocation.args[0] as Int }
        val piped = PipedCallback(client, null).also {
            it.status = InferenceStatusNotifier(0L) { code, detail, elapsed -> it.onStatusUpdate(code, detail, elapsed) }
        }
        path.execute(
            request = InferenceRequest(requestId = "grow1", prompt = "long prompt", modality = "TEXT_LLM"),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = piped,
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
        assertEquals(3584, capturedSpecs.single().nCtx)
        assertTrue(statuses.contains(org.bindx.core.InferenceStatus.LOADING_WEIGHTS))
        assertTrue(statsSlot.captured.contextGrew)
        assertEquals(3584, statsSlot.captured.loadedContextTokens)
        io.mockk.verify { lifecycle.setModelLoaded("m1", "TEXT_LLM", "NANO", any(), 10L, 3584) }
    }

    @Test
    fun growDisabledLoadsAtSavedCeilingWithoutGrowing() = runBlocking {
        val stored = mutableMapOf<String, Any>(
            ModelTuningPrefs.ctxKey("m1") to 8192,
            ModelTuningPrefs.growContextKey("m1") to false,
            ModelTuningPrefs.maxTokensKey("m1") to 1024,
        )
        val prefs = mapPrefs(stored)
        val capturedSpecs = mutableListOf<org.bindx.runtime.engine.worker.WorkerLoadSpec>()
        val path = path(mutableListOf(), residentModelId = null, prefs = prefs) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                capturedSpecs += org.bindx.runtime.engine.worker.WorkerLoadSpec.fromJson(invocation.args[4] as String)
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(1, 5, 10L, """{"responseText":"ok","completionTokens":1}""")
            }
        }
        val statsSlot = slot<org.bindx.core.InferenceStats>()
        val client = mockk<IInferenceCallback>(relaxed = true)
        every { client.onComplete(capture(statsSlot)) } returns Unit
        path.execute(
            request = InferenceRequest(requestId = "nogrow", prompt = "hi", modality = "TEXT_LLM"),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(client, null),
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
        assertEquals(8192, capturedSpecs.single().nCtx)
        assertFalse(statsSlot.captured.contextGrew)
        assertEquals(8192, statsSlot.captured.loadedContextTokens)
    }

    @Test
    fun coupledSpeechOutPreservesLoadedWindowWhenGrowIsEnabled() = runBlocking {
        val stored = mutableMapOf<String, Any>(
            ModelTuningPrefs.ctxKey("m1") to 8192,
            ModelTuningPrefs.growContextKey("m1") to true,
        )
        val prefs = mapPrefs(stored)
        val capturedSpecs = mutableListOf<org.bindx.runtime.engine.worker.WorkerLoadSpec>()
        val path = path(
            mutableListOf(),
            residentModelId = "m1",
            residentNCtx = 2048,
            prefs = prefs,
        ) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                capturedSpecs += org.bindx.runtime.engine.worker.WorkerLoadSpec.fromJson(invocation.args[4] as String)
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(1, 5, 10L, """{"responseText":"","completionTokens":0}""")
            }
        }
        val statsSlot = slot<org.bindx.core.InferenceStats>()
        val client = mockk<IInferenceCallback>(relaxed = true)
        every { client.onComplete(capture(statsSlot)) } returns Unit
        path.execute(
            request = InferenceRequest(requestId = "tts1", prompt = "Speak this.", modality = org.bindx.core.Modality.TTS),
            selectedModel = model().copy(
                modalitiesCsv = "TEXT_LLM,TTS",
                pairedProjectorUriString = "file:///tmp/mmproj.gguf",
            ),
            appInfo = appInfo(),
            callback = PipedCallback(client, null),
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
        assertEquals(2048, capturedSpecs.single().nCtx)
        assertFalse(statsSlot.captured.contextGrew)
        assertEquals(2048, statsSlot.captured.loadedContextTokens)
    }

    private fun mapPrefs(stored: Map<String, Any>): SharedPreferences {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.contains(any()) } answers { stored.containsKey(firstArg()) }
        every { prefs.getInt(any(), any()) } answers { stored[firstArg()] as? Int ?: secondArg() }
        every { prefs.getBoolean(any(), any()) } answers { stored[firstArg()] as? Boolean ?: secondArg() }
        every { prefs.getString(any(), any()) } answers { stored[firstArg()] as? String ?: secondArg() }
        return prefs
    }

    @Test
    fun queuedTurnEmitsWorkerAliveWhileTheEngineMutexIsHeld() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val alive = CountDownLatch(1)
        val audits = mutableListOf<InferenceAuditLog>()
        val path = path(audits, waitBeatIntervalMs = 40L) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                val request = invocation.args[0] as InferenceRequest
                val callback = invocation.args[3] as IInferenceWorkerCallback
                if (request.requestId == "hold") {
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
                callback.onExecutionFinished(1, 1, 1L, """{"responseText":"ok","completionTokens":1}""")
            }
        }
        val holderError = AtomicReference<Throwable?>()
        val waiterError = AtomicReference<Throwable?>()
        val holder = thread(name = "hold-turn") {
            try {
                runBlocking { path.execute(turn("hold"), model(), appInfo(), piped(), 1L, writeEnd()) }
            } catch (t: Throwable) {
                holderError.set(t)
            }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val waiter = thread(name = "wait-turn") {
            try {
                val client = mockk<IInferenceCallback>(relaxed = true)
                every { client.onStatusUpdate(any(), any(), any()) } answers {
                    if (firstArg<Int>() == InferenceStatus.WORKER_ALIVE) alive.countDown()
                }
                runBlocking {
                    path.execute(turn("wait"), model(), appInfo(), piped(client), 1L, writeEnd())
                }
            } catch (t: Throwable) {
                waiterError.set(t)
            }
        }
        assertTrue("queued turn emitted no worker-alive beat", alive.await(2, TimeUnit.SECONDS))
        release.countDown()
        holder.join(5_000)
        waiter.join(5_000)
        assertNull(holderError.get())
        assertNull(waiterError.get())
    }

    private fun turn(id: String) = InferenceRequest(requestId = id, prompt = "hi", modality = "TEXT_LLM")

    private fun writeEnd(): ParcelFileDescriptor {
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        every { writeEnd.close() } returns Unit
        return writeEnd
    }

    private fun piped(client: IInferenceCallback = mockk(relaxed = true)): PipedCallback {
        val callback = PipedCallback(client, null)
        callback.status = InferenceStatusNotifier(1L) { code, detail, elapsed ->
            callback.onStatusUpdate(code, detail, elapsed)
        }
        return callback
    }

    private fun path(
        audits: MutableList<InferenceAuditLog>,
        open: (suspend () -> IInferenceWorker)? = null,
        waitBeatIntervalMs: Long = 10_000L,
        context: android.content.Context = mockk(relaxed = true),
        residentModelId: String? = null,
        residentNCtx: Int? = null,
        manager: WorkerProcessManager = mockk(relaxed = true),
        prefs: SharedPreferences = mockk(relaxed = true),
        onLifecycleCreated: (LifecycleManager) -> Unit = {},
        stubWorker: (IInferenceWorker) -> Unit = {},
    ): TextInferencePath {
        val worker = mockk<IInferenceWorker>(relaxed = true)
        stubWorker(worker)
        val lifecycle = mockk<org.bindx.runtime.engine.LifecycleManager>(relaxed = true)
        every { lifecycle.isModelLoaded } returns AtomicBoolean(residentModelId != null)
        every { lifecycle.loadedModelId } returns residentModelId
        every { lifecycle.loadedModelModality } returns null
        every { lifecycle.loadedAccelerationPreference } returns residentModelId?.let { ModelTuningPrefs.resolveAccelerationPreference(prefs, it) }
        every { lifecycle.loadedNCtx } returns (residentNCtx ?: if (residentModelId != null) 2048 else 0)
        onLifecycleCreated(lifecycle)
        val app = mockk<BindXApplication>(relaxed = true)
        every { app.lifecycleManager } returns lifecycle
        every { app.workerProcessManager } returns manager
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
            waitBeatIntervalMs = waitBeatIntervalMs,
        )
    }

    private fun model(id: String = "m1") = LocalModelEntity(
        modelId = id,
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
