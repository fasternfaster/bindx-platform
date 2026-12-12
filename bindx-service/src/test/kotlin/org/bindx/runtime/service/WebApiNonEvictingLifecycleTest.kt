package org.bindx.runtime.service

import android.content.Context
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.bindx.core.ExecutionMode
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStats
import org.bindx.core.InferenceStatus
import org.bindx.core.Modality
import org.bindx.core.TokenPipeHelper
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.cloud.CloudGatewayBridge
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.LifecycleManager
import org.bindx.runtime.engine.WorkerConnectionState
import org.bindx.runtime.engine.WorkerProcessManager
import org.bindx.runtime.internal.IInferenceWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebApiNonEvictingLifecycleTest {

    private fun cloudModel(id: String = "gpt-4o", provider: String = "OpenAI") = LocalModelEntity(
        modelId = id,
        displayName = "GPT-4o",
        modality = Modality.TEXT_LLM,
        tier = "LARGE",
        contextWindow = 128000,
        fileUriString = "webapi://default/$id",
        sizeBytes = 0L,
        isCloud = true,
        providerName = provider,
        apiProtocol = "OPENAI_CHAT",
    )

    private fun appInfo() = AuthorizedApp(
        packageName = "org.bindx.chat",
        certHash = "cert",
        appName = "Spoke",
        allowedModalities = Modality.TEXT_LLM,
        allowWebApi = true,
    )

    @Test
    fun preloadOnWebApiModelSucceedsImmediatelyAsNoOp() = runBlocking {
        val app = mockk<BindXApplication>(relaxed = true)
        val memory = mockk<InferenceMemoryStaging>(relaxed = true)
        val worker = mockk<IInferenceWorker>(relaxed = true)
        val cloudBridge = mockk<CloudGatewayBridge>(relaxed = true)

        val path = TextInferencePath(
            context = mockk(relaxed = true),
            app = app,
            memory = memory,
            activeJobs = ConcurrentHashMap<String, Job>(),
            ttsWarm = TtsWarmState(),
            openWorker = { worker },
            cloudBridge = cloudBridge,
        )

        val statuses = mutableListOf<Int>()
        val statsSlot = CompletableDeferred<InferenceStats>()
        val clientCallback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: InferenceStats) {
                statsSlot.complete(stats)
            }
            override fun onError(errorCode: Int, errorMessage: String?) {}
            override fun onConsentRequired(consentIntent: android.content.Intent) {}
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                statuses.add(statusCode)
            }
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val request = modelLoadRequest("req-preload", "gpt-4o", Modality.TEXT_LLM, voice = null)
        val piped = PipedCallback(clientCallback, null)
        piped.status = InferenceStatusNotifier(0L, clock = { 0L }) { code, detail, elapsed ->
            piped.onStatusUpdate(code, detail, elapsed)
        }

        path.execute(
            request = request,
            selectedModel = cloudModel(),
            appInfo = appInfo(),
            callback = piped,
            startTime = 0L,
            tokenWriteEnd = null,
        )

        // Preload must emit IDLE (0) and complete with STOP and 0 tokens
        assertTrue("Statuses should contain IDLE (0)", statuses.contains(InferenceStatus.IDLE))
        assertFalse("Statuses must NOT contain LOADING_WEIGHTS (1)", statuses.contains(InferenceStatus.LOADING_WEIGHTS))
        assertFalse("Statuses must NOT contain COMPILING_SHADERS (2)", statuses.contains(InferenceStatus.COMPILING_SHADERS))

        val stats = statsSlot.await()
        assertEquals("STOP", stats.finishReason)
        assertEquals(0, stats.promptTokens)
        assertEquals(0, stats.completionTokens)

        // Native memory staging and worker must never have been touched
        verify(exactly = 0) { memory.planTextLoad(any(), any()) }
        coVerify(exactly = 0) { worker.executeInference(any(), any(), any(), any(), any()) }
    }

    @Test
    fun webApiTurnBypassesMemoryStagingAndNativeWorkerEviction() = runBlocking {
        val residentId = "qwen2.5-7b-resident"
        val lifecycle = mockk<LifecycleManager>(relaxed = true)
        every { lifecycle.isModelLoaded } returns AtomicBoolean(true)
        every { lifecycle.loadedModelId } returns residentId

        val workerManager = mockk<WorkerProcessManager>(relaxed = true)
        every { workerManager.state() } returns WorkerConnectionState.READY
        val app = mockk<BindXApplication>(relaxed = true)
        every { app.lifecycleManager } returns lifecycle
        every { app.workerProcessManager } returns workerManager

        val memory = mockk<InferenceMemoryStaging>(relaxed = true)
        val cloudBridge = mockk<CloudGatewayBridge>(relaxed = true)

        // Mock cloud bridge streamInference returning a pipe with tokens
        val pipe = TokenPipeHelper.createPipe()
        coEvery { cloudBridge.streamInference(any(), any()) } answers {
            val bridgeCb = invocation.args[1] as IInferenceCallback
            bridgeCb.onPrefill(5, 42L)
            bridgeCb.onContextTokens(8)
            val writer = TokenPipeHelper.openWriter(pipe[1])
            writer.writeRaw("Hello")
            writer.writeRaw(" world")
            writer.close()
            bridgeCb.onContextTokens(15)
            bridgeCb.onComplete(InferenceStats("STOP", 5, 2, 100L, ttftMs = 42L, contextTokens = 15))
            pipe[0]
        }

        val audits = mutableListOf<InferenceAuditLog>()
        val path = TextInferencePath(
            context = mockk(relaxed = true),
            app = app,
            memory = memory,
            activeJobs = ConcurrentHashMap<String, Job>(),
            ttsWarm = TtsWarmState(),
            cloudBridge = cloudBridge,
            insertAudit = { audits.add(it) },
        )

        val clientPipe = TokenPipeHelper.createPipe()
        val completedStats = CompletableDeferred<InferenceStats>()
        val routed = CompletableDeferred<String>()
        val contextBeats = mutableListOf<Int>()
        val clientCallback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String) {
                routed.complete(route)
            }
            override fun onComplete(stats: InferenceStats) {
                completedStats.complete(stats)
            }
            override fun onError(errorCode: Int, errorMessage: String?) {}
            override fun onConsentRequired(consentIntent: android.content.Intent) {}
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {
                contextBeats.add(contextTokens)
            }
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val request = InferenceRequest(
            requestId = "req-web-1",
            sessionId = "session-1",
            prompt = "Hi there",
            modality = Modality.TEXT_LLM,
        )
        val piped = PipedCallback(clientCallback, clientPipe[1])
        piped.status = InferenceStatusNotifier(0L, clock = { 0L }) { code, detail, elapsed ->
            piped.onStatusUpdate(code, detail, elapsed)
        }

        path.execute(
            request = request,
            selectedModel = cloudModel("gpt-4o", "OpenAI"),
            appInfo = appInfo(),
            callback = piped,
            startTime = 0L,
            tokenWriteEnd = clientPipe[1],
        )

        val stats = completedStats.await()
        assertEquals("STOP", stats.finishReason)
        assertEquals(2, stats.completionTokens)
        assertEquals(15, stats.contextTokens)
        assertEquals(listOf(8, 15), contextBeats)

        val routeUsed = routed.await()
        assertTrue(routeUsed.contains("☁️ OpenAI (GPT-4o)"))

        // The Web API call does not stage RAM or take the native execution mutex.
        verify(exactly = 0) { memory.planTextLoad(any(), any()) }

        // A Web API text model drops the local worker that was holding text.
        coVerify(exactly = 1) { workerManager.recycleWorker(true) }
        verify(exactly = 1) { lifecycle.evictModel() }

        // Audit row was persisted
        assertEquals(1, audits.size)
        assertEquals("req-web-1", audits[0].requestId)
        assertEquals("Hello world", audits[0].responseText)
        assertTrue(audits[0].routeUsed.contains("☁️ OpenAI (GPT-4o)"))
    }

    @Test
    fun webApiTurnStatusSequenceSkipsLoadingWeightsAndCompilingShaders() = runBlocking {
        val app = mockk<BindXApplication>(relaxed = true)
        val memory = mockk<InferenceMemoryStaging>(relaxed = true)
        val cloudBridge = mockk<CloudGatewayBridge>(relaxed = true)

        val pipe = TokenPipeHelper.createPipe()
        coEvery { cloudBridge.streamInference(any(), any()) } answers {
            val writer = TokenPipeHelper.openWriter(pipe[1])
            writer.writeRaw("token1")
            writer.writeRaw(" token2")
            writer.close()
            pipe[0]
        }

        val path = TextInferencePath(
            context = mockk(relaxed = true),
            app = app,
            memory = memory,
            activeJobs = ConcurrentHashMap<String, Job>(),
            ttsWarm = TtsWarmState(),
            cloudBridge = cloudBridge,
        )

        val clientPipe = TokenPipeHelper.createPipe()
        val emittedCodes = mutableListOf<Int>()
        var prefillEmitted = false
        val clientCallback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: InferenceStats) {}
            override fun onError(errorCode: Int, errorMessage: String?) {}
            override fun onConsentRequired(consentIntent: android.content.Intent) {}
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                emittedCodes.add(statusCode)
            }
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {
                prefillEmitted = true
            }
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val request = InferenceRequest(
            requestId = "req-seq-1",
            prompt = "hello status sequence",
            modality = Modality.TEXT_LLM,
        )
        val piped = PipedCallback(clientCallback, clientPipe[1])
        piped.status = InferenceStatusNotifier(0L, clock = { 0L }) { code, detail, elapsed ->
            piped.onStatusUpdate(code, detail, elapsed)
        }

        path.execute(
            request = request,
            selectedModel = cloudModel(),
            appInfo = appInfo(),
            callback = piped,
            startTime = 0L,
            tokenWriteEnd = clientPipe[1],
        )

        // Verify: LOADING_WEIGHTS (1) and COMPILING_SHADERS (2) MUST be skipped
        assertFalse("Must skip LOADING_WEIGHTS (1)", emittedCodes.contains(InferenceStatus.LOADING_WEIGHTS))
        assertFalse("Must skip COMPILING_SHADERS (2)", emittedCodes.contains(InferenceStatus.COMPILING_SHADERS))

        // Verify: WARMING_UP (3) emitted
        assertTrue("Must emit WARMING_UP (3)", emittedCodes.contains(InferenceStatus.WARMING_UP))

        // Verify: onPrefill and GENERATING (4) emitted upon first token
        assertTrue("Must emit onPrefill", prefillEmitted)
        assertTrue("Must emit GENERATING (4)", emittedCodes.contains(InferenceStatus.GENERATING))

        // Verify: IDLE (0) emitted on completion
        assertTrue("Must emit IDLE (0)", emittedCodes.contains(InferenceStatus.IDLE))

        // First status code should be WARMING_UP (3)
        assertEquals(InferenceStatus.WARMING_UP, emittedCodes.first())
        // Last status code should be IDLE (0)
        assertEquals(InferenceStatus.IDLE, emittedCodes.last())
    }

    @Test
    fun webApiTurnEmitsAHeartbeatWhileTheCallIsOpen() = runBlocking {
        val app = mockk<BindXApplication>(relaxed = true)
        val cloudBridge = mockk<CloudGatewayBridge>(relaxed = true)
        val sawBeat = CountDownLatch(1)
        val pipe = TokenPipeHelper.createPipe()
        coEvery { cloudBridge.streamInference(any(), any()) } coAnswers {
            assertTrue(sawBeat.await(5, TimeUnit.SECONDS))
            val writer = TokenPipeHelper.openWriter(pipe[1])
            writer.writeRaw("ok")
            writer.close()
            pipe[0]
        }

        val path = TextInferencePath(
            context = mockk(relaxed = true),
            app = app,
            memory = mockk(relaxed = true),
            activeJobs = ConcurrentHashMap<String, Job>(),
            ttsWarm = TtsWarmState(),
            cloudBridge = cloudBridge,
            waitBeatIntervalMs = 20L,
        )
        val emittedCodes = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val clientPipe = TokenPipeHelper.createPipe()
        val clientCallback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: InferenceStats) {}
            override fun onError(errorCode: Int, errorMessage: String?) {}
            override fun onConsentRequired(consentIntent: android.content.Intent) {}
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {
                emittedCodes.add(statusCode)
                if (statusCode == InferenceStatus.WORKER_ALIVE) sawBeat.countDown()
            }
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }
        val piped = PipedCallback(clientCallback, clientPipe[1])
        piped.status = InferenceStatusNotifier(0L, clock = { 0L }) { code, detail, elapsed ->
            piped.onStatusUpdate(code, detail, elapsed)
        }
        path.execute(
            request = InferenceRequest(
                requestId = "req-beat-1",
                prompt = "a long prompt",
                modality = Modality.TEXT_LLM,
            ),
            selectedModel = cloudModel(),
            appInfo = appInfo(),
            callback = piped,
            startTime = 0L,
            tokenWriteEnd = clientPipe[1],
        )
        assertEquals(InferenceStatus.WARMING_UP, emittedCodes.first())
        assertTrue(emittedCodes.contains(InferenceStatus.WORKER_ALIVE))
        assertEquals(InferenceStatus.IDLE, emittedCodes.last())
    }

    @Test
    fun misclassifiedWebPreloadReleasesTheWorkerBeforeThe404() = runBlocking {
        val app = mockk<BindXApplication>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns app

        val lifecycle = mockk<LifecycleManager>(relaxed = true)
        every { lifecycle.checkModalityAllowed(any()) } returns true
        every { lifecycle.loadedModelId } returns "gemma-4-E4B-it"
        every { lifecycle.inflightTextModelId } returns null
        val workerManager = mockk<WorkerProcessManager>(relaxed = true)
        every { workerManager.state() } returns WorkerConnectionState.READY
        every { app.lifecycleManager } returns lifecycle
        every { app.workerProcessManager } returns workerManager

        val lfm = cloudModel(id = "LFM3-1.7B", provider = "llama-server").copy(
            displayName = "LFM3-1.7B-QAD-Q4_0",
            fileUriString = "webapi://649a31d2/LFM3-1.7B",
            classificationError = "failed to connect",
        )
        coEvery { app.syncIndexedModels() } returns listOf(lfm)

        val order = mutableListOf<String>()
        coEvery { workerManager.recycleWorker(any()) } coAnswers { order += "kill" }
        val clientCallback = mockk<IInferenceCallback>(relaxed = true)
        every { clientCallback.onError(any(), any()) } answers { order += "error" }

        val pipeline = InferencePipeline(context, mockk(relaxed = true))
        pipeline.executeApprovedInference(
            appInfo = appInfo(),
            request = modelLoadRequest("req-lfm", lfm.modelId, Modality.TEXT_LLM, voice = null),
            callback = clientCallback,
            scope = this,
        )

        assertEquals(listOf("kill", "error"), order)
        verify { clientCallback.onError(org.bindx.core.BindXError.ERROR_NOT_FOUND, match { it!!.contains("LFM3-1.7B-QAD-Q4_0") }) }
        verify(exactly = 1) { lifecycle.evictModel() }
    }

    @Test
    fun cancellationPropagatesToCloudGatewayBridge() {
        val app = mockk<BindXApplication>(relaxed = true)
        val bridge = mockk<CloudGatewayBridge>(relaxed = true)
        every { app.cloudGatewayBridge } returns bridge

        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns app

        val pipeline = InferencePipeline(context, mockk(relaxed = true))
        pipeline.cancelInference("req-cancel-123")

        // Verify cloud bridge cancelInference is called
        verify(exactly = 1) { bridge.cancelInference("req-cancel-123") }
    }

    @Test
    fun webApiReconstructsMultiTurnPromptFromSessionCache() = runBlocking {
        val app = mockk<BindXApplication>(relaxed = true)
        val cloudBridge = mockk<CloudGatewayBridge>(relaxed = true)
        var passedRequest: InferenceRequest? = null

        val pipe = TokenPipeHelper.createPipe()
        coEvery { cloudBridge.streamInference(any(), any()) } answers {
            passedRequest = firstArg()
            val writer = TokenPipeHelper.openWriter(pipe[1])
            writer.writeRaw("answer")
            writer.close()
            pipe[0]
        }

        val replayRows = listOf(
            org.bindx.runtime.engine.AuditReplayRow(promptText = "Turn 1 question", responseText = "Turn 1 answer"),
        )

        val path = TextInferencePath(
            context = mockk(relaxed = true),
            app = app,
            memory = mockk(relaxed = true),
            activeJobs = ConcurrentHashMap(),
            ttsWarm = TtsWarmState(),
            openWorker = { mockk(relaxed = true) },
            cloudBridge = cloudBridge,
            replayRows = { replayRows },
        )

        val request = InferenceRequest(
            requestId = "req-multi-1",
            prompt = "Turn 2 question",
            sessionId = "session-1",
            historyInPrompt = false,
        )

        val clientCallback = mockk<IInferenceCallback>(relaxed = true)
        val piped = PipedCallback(clientCallback, null)

        path.execute(
            request = request,
            selectedModel = cloudModel(),
            appInfo = appInfo(),
            callback = piped,
            startTime = System.currentTimeMillis(),
            tokenWriteEnd = null,
        )

        // Verify passedRequest prompt contains reconstructed multi-turn history
        assertTrue("Prompt must contain Turn 1 question", passedRequest!!.prompt.contains("Turn 1 question"))
        assertTrue("Prompt must contain Turn 1 answer", passedRequest!!.prompt.contains("Turn 1 answer"))
        assertTrue("Prompt must contain Turn 2 question", passedRequest!!.prompt.contains("Turn 2 question"))
    }

    @Test
    fun webApiRejectsAttachedFramesWhenModelNotVisionCapable() = runBlocking {
        val app = mockk<BindXApplication>(relaxed = true)
        val cloudBridge = mockk<CloudGatewayBridge>(relaxed = true)

        val path = TextInferencePath(
            context = mockk(relaxed = true),
            app = app,
            memory = mockk(relaxed = true),
            activeJobs = ConcurrentHashMap(),
            ttsWarm = TtsWarmState(),
            openWorker = { mockk(relaxed = true) },
            cloudBridge = cloudBridge,
        )

        var errorCodeReported = 0
        var errorMsgReported: String? = null
        val clientCallback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: InferenceStats) {}
            override fun onError(errorCode: Int, errorMessage: String?) {
                errorCodeReported = errorCode
                errorMsgReported = errorMessage
            }
            override fun onConsentRequired(consentIntent: android.content.Intent) {}
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val dummyMemory = mockk<android.os.SharedMemory>(relaxed = true)
        val request = InferenceRequest(
            requestId = "req-vision-reject",
            prompt = "What is this?",
            frameMemories = listOf(dummyMemory),
        )

        val piped = PipedCallback(clientCallback, null)

        path.execute(
            request = request,
            selectedModel = cloudModel(), // text-only model
            appInfo = appInfo(),
            callback = piped,
            startTime = System.currentTimeMillis(),
            tokenWriteEnd = null,
        )

        assertEquals(org.bindx.core.BindXError.ERROR_BAD_REQUEST, errorCodeReported)
        assertTrue(errorMsgReported!!.contains("does not support vision/image input"))
        coVerify(exactly = 0) { cloudBridge.streamInference(any(), any()) }
    }

    @Test
    fun webApiRecordsIdenticalRoomInferenceAuditLog() = runBlocking {
        val app = mockk<BindXApplication>(relaxed = true)
        val cloudBridge = mockk<CloudGatewayBridge>(relaxed = true)
        var insertedAudit: InferenceAuditLog? = null

        val pipe = TokenPipeHelper.createPipe()
        coEvery { cloudBridge.streamInference(any(), any()) } answers {
            val cb = secondArg<IInferenceCallback>()
            cb.onPrefill(10, 50L)
            cb.onComplete(InferenceStats("STOP", 10, 25, 200L, ttftMs = 50L))
            val writer = TokenPipeHelper.openWriter(pipe[1])
            writer.writeRaw("test completion")
            writer.close()
            pipe[0]
        }

        val path = TextInferencePath(
            context = mockk(relaxed = true),
            app = app,
            memory = mockk(relaxed = true),
            activeJobs = ConcurrentHashMap(),
            ttsWarm = TtsWarmState(),
            openWorker = { mockk(relaxed = true) },
            cloudBridge = cloudBridge,
            insertAudit = { log -> insertedAudit = log },
        )

        val request = InferenceRequest(
            requestId = "req-audit-1",
            prompt = "What is the capital of France?",
            sessionId = "session-paris",
        )

        val clientCallback = mockk<IInferenceCallback>(relaxed = true)
        val piped = PipedCallback(clientCallback, null)

        path.execute(
            request = request,
            selectedModel = cloudModel(id = "gpt-4o", provider = "OpenAI"),
            appInfo = appInfo(),
            callback = piped,
            startTime = System.currentTimeMillis(),
            tokenWriteEnd = null,
        )

        assertTrue("InferenceAuditLog must be recorded in Room", insertedAudit != null)
        assertEquals("req-audit-1", insertedAudit!!.requestId)
        assertEquals("☁️ OpenAI (GPT-4o)", insertedAudit!!.routeUsed)
        assertEquals("What is the capital of France?", insertedAudit!!.promptText)
        assertEquals("test completion", insertedAudit!!.responseText)
        assertEquals(10, insertedAudit!!.promptTokens)
        assertEquals(25, insertedAudit!!.completionTokens)
        assertTrue(insertedAudit!!.appliedParamsJson!!.contains("\"finishReason\":\"STOP\""))
        assertTrue(insertedAudit!!.appliedParamsJson!!.contains("\"coldLoad\":false"))
    }

    @Test
    fun multimodalWebApiModelWithTextCapabilityMatchesTextLlmTurn() = runBlocking {
        val app = mockk<BindXApplication>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns app

        val cloudBridge = mockk<CloudGatewayBridge>(relaxed = true)
        every { app.cloudGatewayBridge } returns cloudBridge

        val lfmAudio = LocalModelEntity(
            modelId = "LFM3-Audio-2B-Q4_K_M",
            displayName = "LFM3 Audio",
            modality = Modality.STT,
            modalitiesCsv = "${Modality.TEXT_LLM},${Modality.STT},${Modality.TTS}",
            tier = "LARGE",
            contextWindow = 8192,
            fileUriString = "webapi://default/LFM3-Audio-2B-Q4_K_M",
            sizeBytes = 0L,
            isCloud = true,
            isAvailable = true,
            providerName = "llama-server",
            apiProtocol = "OPENAI_CHAT",
        )

        coEvery { app.syncIndexedModels() } returns listOf(lfmAudio)
        every { app.lifecycleManager.checkModalityAllowed(any()) } returns true

        val pipeline = InferencePipeline(
            context = context,
            consentManager = mockk(relaxed = true),
        )

        val request = InferenceRequest(
            requestId = "req-lfm3-audio-text",
            prompt = "Hello",
            modality = Modality.TEXT_LLM,
            preferredModelId = "LFM3-Audio-2B-Q4_K_M",
        )

        val clientCallback = mockk<IInferenceCallback>(relaxed = true)
        pipeline.executeApprovedInference(
            appInfo = appInfo(),
            request = request,
            callback = clientCallback,
            scope = this,
        )

        // Must not be rejected with "Model 'LFM3-Audio-2B-Q4_K_M' is not installed."
        verify(exactly = 0) { clientCallback.onError(any(), match { it?.contains("not installed") == true }) }
    }

    @Test
    fun multimodalWebApiModelSupportsTtsRequestWithout404() = runBlocking {
        val app = mockk<BindXApplication>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns app

        val cloudBridge = mockk<CloudGatewayBridge>(relaxed = true)
        every { app.cloudGatewayBridge } returns cloudBridge

        val lfmOmni = LocalModelEntity(
            modelId = "LFM3-Omni-2B-Q4_K_M",
            displayName = "LFM3 Omni",
            modality = Modality.TEXT_LLM,
            modalitiesCsv = "${Modality.TEXT_LLM},${Modality.VISION},${Modality.STT},${Modality.TTS}",
            tier = "LARGE",
            contextWindow = 8192,
            fileUriString = "webapi://default/LFM3-Omni-2B-Q4_K_M",
            sizeBytes = 0L,
            isCloud = true,
            isAvailable = true,
            providerName = "llama-server",
            apiProtocol = "OPENAI_CHAT",
        )

        coEvery { app.syncIndexedModels() } returns listOf(lfmOmni)
        every { app.lifecycleManager.checkModalityAllowed(any()) } returns true

        val pipeline = InferencePipeline(
            context = context,
            consentManager = mockk(relaxed = true),
        )

        val request = InferenceRequest(
            requestId = "req-lfm3-omni-tts",
            prompt = "Hello world",
            modality = Modality.TTS,
            preferredModelId = "LFM3-Omni-2B-Q4_K_M",
            allowWebApi = true,
        )

        val clientCallback = mockk<IInferenceCallback>(relaxed = true)
        pipeline.executeApprovedInference(
            appInfo = appInfo(),
            request = request,
            callback = clientCallback,
            scope = this,
        )

        // Must not be rejected with 404 (BindXError.ERROR_NOT_FOUND) speechOutProblem
        verify(exactly = 0) { clientCallback.onError(org.bindx.core.BindXError.ERROR_NOT_FOUND, any()) }
    }

    @Test
    fun multimodalWebApiModelSupportsAudioInputWithout400() = runBlocking {
        val memory = mockk<InferenceMemoryStaging>(relaxed = true)
        val app = mockk<BindXApplication>(relaxed = true)
        val cloudBridge = mockk<CloudGatewayBridge>(relaxed = true)

        val pipe = TokenPipeHelper.createPipe()
        coEvery { cloudBridge.streamInference(any(), any()) } answers {
            val bridgeCb = invocation.args[1] as IInferenceCallback
            val writer = TokenPipeHelper.openWriter(pipe[1])
            writer.writeRaw("Transcript")
            writer.close()
            bridgeCb.onComplete(InferenceStats("STOP", 5, 1, 50L))
            pipe[0]
        }

        val path = TextInferencePath(
            context = mockk(relaxed = true),
            app = app,
            memory = memory,
            activeJobs = ConcurrentHashMap<String, Job>(),
            ttsWarm = TtsWarmState(),
            openWorker = { mockk<IInferenceWorker>(relaxed = true) },
            cloudBridge = cloudBridge,
        )

        val lfmOmni = LocalModelEntity(
            modelId = "LFM3-Omni-2B-Q4_K_M",
            displayName = "LFM3 Omni",
            modality = Modality.TEXT_LLM,
            modalitiesCsv = "${Modality.TEXT_LLM},${Modality.STT},${Modality.TTS}",
            tier = "LARGE",
            contextWindow = 8192,
            fileUriString = "webapi://default/LFM3-Omni-2B-Q4_K_M",
            sizeBytes = 0L,
            isCloud = true,
            isAvailable = true,
        )

        val sampleRate = 16000
        val samples = FloatArray(sampleRate) { 0.1f }
        val audioInput = org.bindx.core.AudioMemoryHelper.AudioInput(
            samples = samples,
            sampleRate = sampleRate,
            channels = 1,
        )
        val baseReq = InferenceRequest(
            requestId = "req-audio-stt",
            prompt = "Transcribe audio",
            preferredModelId = "LFM3-Omni-2B-Q4_K_M",
            modality = Modality.TEXT_LLM,
            allowWebApi = true,
        )
        val reqWithAudio = org.bindx.core.AudioMemoryHelper.attachAudio(baseReq, listOf(audioInput))

        val clientCallback = mockk<IInferenceCallback>(relaxed = true)
        val piped = PipedCallback(clientCallback, null)

        path.execute(
            request = reqWithAudio,
            selectedModel = lfmOmni,
            appInfo = appInfo(),
            callback = piped,
            startTime = 0L,
            tokenWriteEnd = null,
        )

        // Must not be rejected with 400 (ERROR_BAD_REQUEST - "does not support audio input")
        verify(exactly = 0) { clientCallback.onError(org.bindx.core.BindXError.ERROR_BAD_REQUEST, match { it?.contains("audio input") == true }) }
    }

    @Test
    fun webApiTurnResolvesHubThinkingBudgetAndForwardsToCloudBridge() = runBlocking {
        val app = mockk<BindXApplication>(relaxed = true)
        val cloudBridge = mockk<CloudGatewayBridge>(relaxed = true)
        var capturedRequest: InferenceRequest? = null
        var insertedAudit: InferenceAuditLog? = null

        val pipe = TokenPipeHelper.createPipe()
        coEvery { cloudBridge.streamInference(any(), any()) } answers {
            capturedRequest = firstArg()
            val cb = secondArg<IInferenceCallback>()
            cb.onPrefill(12, 30L)
            cb.onComplete(InferenceStats("STOP", 12, 18, 120L, ttftMs = 30L))
            val writer = TokenPipeHelper.openWriter(pipe[1])
            writer.writeRaw("<think>\nstep 1\n</think>\n42")
            writer.close()
            pipe[0]
        }

        val prefs = mockk<android.content.SharedPreferences>(relaxed = true)
        val modelId = "qwen3-8b-api"
        every { prefs.contains(org.bindx.runtime.ui.models.ModelTuningPrefs.thoughtTierKey(modelId)) } returns true
        every { prefs.getString(org.bindx.runtime.ui.models.ModelTuningPrefs.thoughtTierKey(modelId), any()) } returns "low"
        every { prefs.getInt(org.bindx.runtime.ui.models.ModelTuningPrefs.thoughtCustomKey(modelId), any()) } returns 0
        every { prefs.getBoolean(org.bindx.runtime.ui.models.ModelTuningPrefs.maxThoughtTokensImportantKey(modelId), any()) } returns true
        every { prefs.contains(org.bindx.runtime.ui.models.ModelTuningPrefs.maxTokensKey(modelId)) } returns true
        every { prefs.getInt(org.bindx.runtime.ui.models.ModelTuningPrefs.maxTokensKey(modelId), any()) } returns 4096

        val path = TextInferencePath(
            context = mockk(relaxed = true),
            app = app,
            memory = mockk(relaxed = true),
            activeJobs = ConcurrentHashMap(),
            ttsWarm = TtsWarmState(),
            openWorker = { mockk(relaxed = true) },
            tuningPrefs = { prefs },
            cloudBridge = cloudBridge,
            insertAudit = { log -> insertedAudit = log },
        )

        val request = InferenceRequest(
            requestId = "req-web-thinking-1",
            prompt = "Solve 6 * 7",
            sessionId = "session-math",
            textParams = org.bindx.core.TextGenerationParams(
                thoughtTier = "high", // Should be overridden by Hub Important! lock ("low")
            ),
        )

        val clientCallback = mockk<IInferenceCallback>(relaxed = true)
        val piped = PipedCallback(clientCallback, null)

        path.execute(
            request = request,
            selectedModel = cloudModel(id = modelId, provider = "Local Server"),
            appInfo = appInfo(),
            callback = piped,
            startTime = System.currentTimeMillis(),
            tokenWriteEnd = null,
        )

        org.junit.Assert.assertNotNull("Request must be forwarded to cloudBridge", capturedRequest)
        assertEquals("low", capturedRequest!!.textParams?.thoughtTier)
        assertEquals(2048, capturedRequest!!.maxThoughtTokens)
        assertEquals(2048, capturedRequest!!.textParams?.maxThoughtTokens)
        assertEquals(4096, capturedRequest!!.textParams?.maxTokens)
        assertTrue(insertedAudit!!.appliedParamsJson!!.contains("\"thoughtTier\":\"low\""))
        assertTrue(insertedAudit!!.appliedParamsJson!!.contains("\"thoughtBudget\":2048"))
    }
}
