package org.bindx.runtime.engine.worker

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import org.bindx.core.BindXError
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.GeneratedImage
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.engine.AccelerationPreference
import org.bindx.runtime.engine.CompositeInferenceEngine
import org.bindx.runtime.engine.EngineConfig
import org.bindx.runtime.engine.EnginePrompt
import org.bindx.runtime.engine.HardwareDelegateFault
import org.bindx.runtime.engine.LiteRtLlmEngine
import org.bindx.runtime.engine.LlamaEngine
import org.bindx.runtime.engine.ModalityResidencyPolicy
import org.bindx.runtime.engine.ModelFormat
import org.bindx.runtime.engine.ModelPerfLog
import org.bindx.runtime.engine.SessionCache
import org.bindx.runtime.engine.SessionSlotMemory
import org.bindx.runtime.engine.SlotDecision
import org.bindx.runtime.engine.TokenListener
import org.bindx.runtime.service.AdaptiveTokenMicroBatcher
import org.bindx.runtime.service.LargePromptFrame
import org.bindx.runtime.storage.SafModelLoader
import org.json.JSONObject

internal interface WorkerTurnEvents {
    fun onStatus(code: Int, detail: String, elapsedMs: Long)

    fun onError(code: Int, message: String)

    fun onFinished(chunksWritten: Int, promptTokens: Int, durationMs: Long, auditJson: String)

    /** TEXT_TO_IMAGE step progress. Other turns never call it. */
    fun onDiffusionProgress(progress: DiffusionProgress) = Unit

    /** TEXT_TO_IMAGE preview frame bytes. Other turns never call it. */
    fun onDiffusionPreview(preview: DiffusionPreview) = Unit

    /** TEXT_TO_IMAGE final image file, before [onFinished]. */
    fun onImageGenerated(image: GeneratedImage) = Unit

    /** ENG-01.4 live session occupancy. Text turns publish it. Other turns do not. */
    fun onContextTokens(contextTokens: Int) = Unit

    /** ENG-01.4 prompt eval. Text turns publish it once prefill finishes. Other turns do not. */
    fun onPrefill(promptTokens: Int, prefillMs: Long) = Unit
}

/**
 * One text or vision turn inside `:inference_worker`.
 * Maps Lane 3, reads a large prompt, and writes Lane 2. The daemon does not see token bytes.
 */
internal class WorkerTextTurn(
    private val context: Context,
    private val engines: () -> CompositeInferenceEngine = {
        CompositeInferenceEngine(context)
    },
    private val openModelFd: (Uri) -> Int = { uri -> SafModelLoader(context).openNativeFd(uri) },
) {
    private val tag = "InferenceWorker"
    private var residentUri: String? = null
    private var residentAccel: String? = null
    private var opened = false
    private val slots = SessionSlotMemory()

    fun unload() {
        slots.discardAll()
        residentUri = null
        residentAccel = null
        if (!opened) return
        try {
            engines().unload()
        } catch (e: Exception) {
            Log.w(tag, "unload failed: ${e.message}")
        }
    }

    fun run(
        request: InferenceRequest,
        outboundTokenPipe: ParcelFileDescriptor?,
        largePromptPipe: ParcelFileDescriptor?,
        spec: WorkerLoadSpec,
        events: WorkerTurnEvents,
    ) {
        val started = System.currentTimeMillis()
        var frame: FrameMemoryHelper.MappedFrame? = null
        var writer: TokenPipeWriter? = null
        try {
            val promptPayload = if (largePromptPipe != null) {
                LargePromptFrame.read(largePromptPipe)
            } else {
                null
            }
            val prompt = promptPayload?.prompt?.takeIf { it.isNotEmpty() } ?: request.prompt
            val system = promptPayload?.system ?: request.systemPrompt
            if (outboundTokenPipe == null) {
                fail(null, events, BindXError.ERROR_INTERNAL, "Token pipe was not handed to the worker.")
                return
            }
            writer = TokenPipeHelper.openWriter(outboundTokenPipe)
            frame = request.frameMemory?.let { memory ->
                val mapped = FrameMemoryHelper.map(memory)
                Log.i(tag, "FRAME_MAPPED width=${mapped.width} height=${mapped.height}")
                mapped
            }
            opened = true
            val engine = engines()
            val cold = residentUri != spec.modelUri ||
                residentAccel != spec.acceleration ||
                !engine.isReady()
            var loadDurationMs = 0L
            if (cold) {
                slots.discardAll()
                emit(events, InferenceStatus.LOADING_WEIGHTS, spec, spec.swapFrom, spec.swapTo, started)
                if (spec.expectShaderCompile) {
                    emit(events, InferenceStatus.COMPILING_SHADERS, spec, "", "", started)
                }
                val loadStarted = System.currentTimeMillis()
                if (!load(engine, spec)) {
                    fail(writer, events, BindXError.ERROR_INTERNAL, "Failed to load model '${spec.displayName}' into native engine.")
                    return
                }
                loadDurationMs = System.currentTimeMillis() - loadStarted
                residentUri = spec.modelUri
                residentAccel = spec.acceleration
            }
            slots.bindModel(spec.modelId)
            if (!engine.isReady()) {
                fail(writer, events, BindXError.ERROR_INTERNAL, "Inference engine is not ready or resident.")
                return
            }
            val active = engine.activeEngine
            val activeLlama = active as? LlamaEngine
            val activeLiteRt = active as? LiteRtLlmEngine
            if (frame != null) {
                val canSee = activeLiteRt != null || (activeLlama != null && activeLlama.isMmprojResident())
                if (!canSee) {
                    Log.e(tag, "TEST_VIS_01_4_NO_PROJECTOR")
                    fail(
                        writer,
                        events,
                        BindXError.ERROR_INTERNAL,
                        "Attached image needs a LiteRT model or a loaded llama.cpp projector.",
                    )
                    return
                }
                Log.i(tag, "TEST_VIS_01_4_FRAME ${frame.width}x${frame.height}")
            }
            if (spec.applyChatTemplate && activeLlama != null && activeLlama.getChatTemplate() == null) {
                fail(
                    writer,
                    events,
                    BindXError.ERROR_INTERNAL,
                    "Model '${spec.displayName}' does not embed a chat template in its GGUF metadata and lacks recognized chat delimiter tokens.",
                )
                return
            }
            val pipe = writer ?: return
            if (org.bindx.runtime.BuildConfig.DEBUG && prompt.startsWith("\u0000BINDX_LANE2_FILL")) {
                pipe.writeLane2("x".repeat(8192))
            }
            emit(events, InferenceStatus.WARMING_UP, spec, "", "", started)
            var chunksWritten = 0
            var pieces = 0
            val response = StringBuilder()
            var ttftMs = -1L
            val genStarted = System.currentTimeMillis()
            val pipeClosed = AtomicReference<String?>(null)
            val pipeStalled = AtomicReference<String?>(null)
            val batcher = AdaptiveTokenMicroBatcher { chunk ->
                if (pipeStalled.get() != null || pipeClosed.get() != null) return@AdaptiveTokenMicroBatcher false
                try {
                    pipe.writeLane2(chunk)
                    chunksWritten++
                    true
                } catch (stalled: Lane2WriteTimeoutException) {
                    pipeStalled.compareAndSet(null, stalled.message ?: "Lane 2 write timed out")
                    false
                } catch (closed: Lane2PipeClosedException) {
                    pipeClosed.compareAndSet(null, closed.message ?: LANE2_EPIPE_MESSAGE)
                    false
                }
            }
            var generated = false
            activeLlama?.contextBeat = { count -> events.onContextTokens(count) }
            activeLlama?.prefillBeat = { tokens, ms -> events.onPrefill(tokens, ms) }
            activeLiteRt?.contextBeat = { count -> events.onContextTokens(count) }
            activeLiteRt?.prefillBeat = { tokens, ms -> events.onPrefill(tokens, ms) }
            val listener = TokenListener { token ->
                if (pipeStalled.get() != null || pipeClosed.get() != null) return@TokenListener false
                generated = true
                response.append(token)
                pieces++
                if (ttftMs < 0L) {
                    ttftMs = System.currentTimeMillis() - genStarted
                    emit(events, InferenceStatus.GENERATING, spec, "", "", started)
                }
                batcher.offer(token) && pipeStalled.get() == null && pipeClosed.get() == null
            }
            activeLiteRt?.updateConfig(
                EngineConfig(
                    contextLength = spec.nCtx,
                    threadCount = spec.nThreads,
                    temperature = spec.temperature,
                    topP = spec.topP,
                    topK = spec.topK,
                    modelFormat = runCatching { ModelFormat.valueOf(spec.format) }.getOrDefault(ModelFormat.GGUF),
                    modelUri = spec.modelUri,
                    accelerationPreference = runCatching { AccelerationPreference.valueOf(spec.acceleration) }
                        .getOrDefault(AccelerationPreference.AUTO),
                    projectorUri = spec.projectorUri,
                    maxThoughtTokens = spec.maxThoughtTokens,
                ),
            )
            val success = try {
                generateSession(
                    request,
                    activeLiteRt,
                    activeLlama,
                    engine,
                    prompt,
                    system,
                    spec,
                    frame,
                    listener,
                )
            } finally {
                activeLlama?.contextBeat = null
                activeLlama?.prefillBeat = null
                activeLiteRt?.contextBeat = null
                activeLiteRt?.prefillBeat = null
            }
            batcher.flush()
            val stalled = pipeStalled.get()
            if (stalled != null) {
                Log.w(tag, "TEST_IPC_02_3_WRITE_TIMEOUT")
                fail(pipe, events, BindXError.ERROR_TIMEOUT, stalled)
                return
            }
            val closed = pipeClosed.get()
            if (closed != null) {
                fail(pipe, events, BindXError.ERROR_PIPE_TRUNCATED, closed)
                return
            }
            if (!success || !generated || response.isEmpty()) {
                val message = when {
                    frame != null && activeLiteRt != null -> "Could not read the attached image with the LiteRT vision encoder."
                    frame != null -> "Could not read the attached image with the loaded vision projector."
                    else -> "Inference engine failed to produce tokens for prompt."
                }
                fail(pipe, events, BindXError.ERROR_INTERNAL, message)
                return
            }
            if (!request.silent && frame == null && !SessionCache.isOneShot(request.sessionId.orEmpty())) {
                slots.commit(prompt, response.toString())
            }
            val durationMs = (System.currentTimeMillis() - genStarted).coerceAtLeast(1L)
            val counts = when {
                activeLlama != null -> activeLlama.takeTurnCounts()
                activeLiteRt != null -> activeLiteRt.takeTurnCounts()
                else -> null
            }
            val promptTokens = counts?.promptTokens ?: (prompt.length / 4).coerceAtLeast(1)
            val publishedCompletion = counts?.completionTokens ?: pieces
            emit(events, InferenceStatus.IDLE, spec, "", "", started)
            pipe.close()
            writer = null
            ModelPerfLog.logSample(
                ModelPerfLog.Sample(
                    modelId = spec.modelId,
                    modality = spec.modality,
                    coldLoad = cold,
                    loadDurationMs = loadDurationMs,
                    ttftMs = ttftMs.coerceAtLeast(0L),
                    genDurationMs = durationMs,
                    requestId = request.requestId,
                    timestampMs = System.currentTimeMillis(),
                ),
            )
            val audit = JSONObject()
                .put("responseText", response.toString())
                .put("completionTokens", publishedCompletion)
                .put("contextTokens", counts?.contextTokens ?: 0)
                .put("prefillMs", counts?.prefillMs ?: 0L)
                .put("loadDurationMs", loadDurationMs)
                .put("ttftMs", ttftMs.coerceAtLeast(0L))
                .put("coldLoad", cold)
                .put("systemPrompt", system ?: "")
                .toString()
            events.onFinished(chunksWritten, promptTokens, durationMs, audit)
        } catch (e: CancellationException) {
            fail(writer, events, BindXError.ERROR_CANCELLED, "Generation stopped by user")
        } catch (e: Lane2WriteTimeoutException) {
            Log.w(tag, "TEST_IPC_02_3_WRITE_TIMEOUT")
            fail(writer, events, BindXError.ERROR_TIMEOUT, e.message ?: "Lane 2 write timed out")
        } catch (e: Lane2PipeClosedException) {
            fail(writer, events, BindXError.ERROR_PIPE_TRUNCATED, e.message ?: LANE2_EPIPE_MESSAGE)
        } catch (e: HardwareDelegateFault) {
            Log.e(tag, "HARDWARE_DELEGATE_FAULT tier=${e.tier} ${e.message}", e)
            val detail = InferenceStatusDetail.encode(spec.modality, spec.modelId, "", "")
            reportHardwareDelegateFailure(
                writer,
                events,
                e,
                detail,
                (System.currentTimeMillis() - started).coerceAtLeast(0L),
            )
            writer = null
        } catch (e: Exception) {
            Log.e(tag, "worker turn failed: ${e.message}", e)
            fail(writer, events, BindXError.ERROR_INTERNAL, e.message ?: "Inference worker failed")
        } finally {
            try {
                frame?.close()
            } catch (_: Exception) {
            }
            try {
                largePromptPipe?.close()
            } catch (_: Exception) {
            }
            try {
                writer?.close()
            } catch (_: Exception) {
            }
            try {
                outboundTokenPipe?.let { TokenPipeHelper.closePipe(it) }
            } catch (_: Exception) {
            }
        }
    }

    private fun load(engine: CompositeInferenceEngine, spec: WorkerLoadSpec): Boolean {
        val uri = Uri.parse(spec.modelUri)
        val fd = openModelFd(uri)
        val format = runCatching { ModelFormat.valueOf(spec.format) }.getOrDefault(ModelFormat.GGUF)
        val accel = runCatching { AccelerationPreference.valueOf(spec.acceleration) }
            .getOrDefault(AccelerationPreference.AUTO)
        val config = EngineConfig(
            contextLength = spec.nCtx,
            threadCount = spec.nThreads,
            temperature = spec.temperature,
            topP = spec.topP,
            topK = spec.topK,
            modelFormat = format,
            modelUri = spec.modelUri,
            accelerationPreference = accel,
            projectorUri = if (format == ModelFormat.GGUF) spec.projectorUri else null,
            maxThoughtTokens = spec.maxThoughtTokens,
        )
        return engine.loadModel(fd, spec.sizeBytes, config)
    }

    /**
     * Keep one text slot warm. A warm hit sends only the new user suffix.
     * A silent turn restores the KV it evaluated against and is not committed.
     */
    private fun generateSession(
        request: InferenceRequest,
        liteRt: LiteRtLlmEngine?,
        llama: LlamaEngine?,
        engine: CompositeInferenceEngine,
        prompt: String,
        system: String?,
        spec: WorkerLoadSpec,
        frame: FrameMemoryHelper.MappedFrame?,
        listener: TokenListener,
    ): Boolean {
        val sessionId = request.sessionId.orEmpty()
        val oneShot = SessionCache.isOneShot(sessionId)
        val permissible = permissibleBytes()
        val allowParkLite = SessionCache.keepParkedCopy(SessionCache.litertSlotBytes(spec.nCtx), permissible)
        if (frame != null) {
            slots.dropActive()
            llama?.clearKv()
            liteRt?.dropSessions()
            return generate(liteRt, llama, engine, prompt, system, spec, frame, listener, null, null, false, false)
        }
        if (request.silent && llama != null) {
            return generateSilentLlama(llama, engine, sessionId, oneShot, prompt, system, spec, listener, permissible)
        }
        if (request.silent && liteRt != null) {
            return liteRt.streamText(prompt, system, listener, silent = true)
        }
        if (oneShot) {
            parkLeaving(sessionId, llama, liteRt, permissible, allowParkLite)
            llama?.clearKv()
            slots.clearActiveTurns()
        } else if (llama != null || liteRt != null) {
            activateSlot(sessionId, llama, liteRt, permissible, allowParkLite)
        }
        val warmUser = if (oneShot) null else warmUserText(prompt, llama, clearTurnsOnMiss = true)
        return generateChecked(
            liteRt, llama, engine, prompt, system, spec, listener, warmUser,
            sessionKey = if (oneShot) null else sessionId,
            allowPark = allowParkLite,
            keepTurns = false,
        )
    }

    private fun generateSilentLlama(
        llama: LlamaEngine,
        engine: CompositeInferenceEngine,
        sessionId: String,
        oneShot: Boolean,
        prompt: String,
        system: String?,
        spec: WorkerLoadSpec,
        listener: TokenListener,
        permissible: Long,
    ): Boolean {
        if (oneShot) {
            val snap = llama.captureState()
            if (snap == null) {
                Log.w(tag, "TEST_RT_04_6_SILENT_UNSNAPSHOTED")
                return false
            }
            return try {
                generate(null, llama, engine, prompt, system, spec, null, listener, null, null, false, false)
            } finally {
                restoreSilent(llama, snap)
            }
        }
        val savedId = slots.activeId
        val savedTurns = slots.activeTurns.toList()
        val leaving = savedId != null && savedId != sessionId
        val resident = if (leaving) llama.captureState() else null
        if (leaving && resident == null) {
            Log.w(tag, "TEST_RT_04_6_SILENT_UNSNAPSHOTED")
            return false
        }
        val park = resident?.takeIf { SessionCache.keepParkedCopy(it.size.toLong(), permissible) }
        val switched = slots.switchTo(sessionId, park, permissible)
        if (switched is SessionSlotMemory.Switch.Restore &&
            switched.state.isNotEmpty() &&
            !llama.restoreState(switched.state)
        ) {
            if (resident != null) llama.restoreState(resident)
            slots.adopt(savedId, savedTurns)
            Log.w(tag, "TEST_RT_04_6_MISS")
            return false
        }
        if (switched is SessionSlotMemory.Switch.Fresh) llama.clearKv()
        val warmUser = warmUserText(prompt, llama, clearTurnsOnMiss = false)
        val snap = llama.captureState()
        if (snap == null) {
            Log.w(tag, "TEST_RT_04_6_SILENT_UNSNAPSHOTED")
            if (resident != null) llama.restoreState(resident)
            slots.adopt(savedId, savedTurns)
            return false
        }
        return try {
            generateChecked(null, llama, engine, prompt, system, spec, listener, warmUser, sessionId, false, keepTurns = true)
        } finally {
            val restored = restoreSilent(llama, snap)
            if (leaving) {
                if (restored) slots.reparkActive(snap, permissible) else slots.dropActive()
                if (resident != null) llama.restoreState(resident)
                slots.adopt(savedId, savedTurns)
            } else if (!restored) {
                slots.clearActiveTurns()
            }
        }
    }

    private fun restoreSilent(llama: LlamaEngine, snap: ByteArray): Boolean {
        if (llama.restoreState(snap)) return true
        Log.w(tag, "TEST_RT_04_6_SILENT_UNSNAPSHOTED")
        llama.clearKv()
        return false
    }

    private fun parkLeaving(
        sessionId: String,
        llama: LlamaEngine?,
        liteRt: LiteRtLlmEngine?,
        permissible: Long,
        allowParkLite: Boolean,
    ) {
        val leaving = slots.activeId != null && slots.activeId != sessionId
        if (!leaving) {
            if (slots.activeId == null && sessionId.isNotEmpty()) slots.switchTo(sessionId, null, permissible)
            return
        }
        if (llama != null) {
            val size = llama.stateSizeBytes()
            val capture = if (SessionCache.keepParkedCopy(size, permissible)) llama.captureState() else null
            slots.switchTo(sessionId, capture, permissible)
        } else if (liteRt != null) {
            slots.switchTo(sessionId, null, permissible, retainPrevious = allowParkLite)
        }
    }

    private fun activateSlot(
        sessionId: String,
        llama: LlamaEngine?,
        liteRt: LiteRtLlmEngine?,
        permissible: Long,
        allowParkLite: Boolean,
    ) {
        val leaving = slots.activeId != null && slots.activeId != sessionId
        val stateBytes = if (leaving && llama != null) llama.stateSizeBytes() else 0L
        val capture = if (SessionCache.keepParkedCopy(stateBytes, permissible)) llama?.captureState() else null
        val switched = slots.switchTo(
            sessionId,
            capture,
            permissible,
            retainPrevious = llama == null && liteRt != null && allowParkLite,
        )
        val slotKind = when (switched) {
            is SessionSlotMemory.Switch.Restore -> "restore"
            SessionSlotMemory.Switch.Fresh -> "fresh"
            SessionSlotMemory.Switch.Stay -> "stay"
        }
        Log.i(
            tag,
            "TEST_RT_04_6_SLOT $slotKind stateBytes=$stateBytes captured=${capture?.size ?: 0} permissible=$permissible",
        )
        when (switched) {
            is SessionSlotMemory.Switch.Restore -> {
                if (llama != null && switched.state.isNotEmpty() && !llama.restoreState(switched.state)) {
                    Log.w(tag, "TEST_RT_04_6_MISS")
                    llama.clearKv()
                    slots.clearActiveTurns()
                }
            }

            SessionSlotMemory.Switch.Fresh -> llama?.clearKv()

            SessionSlotMemory.Switch.Stay -> Unit
        }
    }

    private fun warmUserText(prompt: String, llama: LlamaEngine?, clearTurnsOnMiss: Boolean): String? {
        val decision = slots.decide(prompt)
        val user = (decision as? SlotDecision.WarmSuffix)?.userText ?: return null
        if (llama != null && !llama.thoughtSpanKnown()) {
            Log.i(tag, "TEST_RT_04_6_MISS")
            if (clearTurnsOnMiss) {
                llama.clearKv()
                slots.clearActiveTurns()
            }
            return null
        }
        return user
    }

    private fun generateChecked(
        liteRt: LiteRtLlmEngine?,
        llama: LlamaEngine?,
        engine: CompositeInferenceEngine,
        prompt: String,
        system: String?,
        spec: WorkerLoadSpec,
        listener: TokenListener,
        warmUser: String?,
        sessionKey: String?,
        allowPark: Boolean,
        keepTurns: Boolean,
    ): Boolean {
        var emitted = 0
        val counting = TokenListener { token ->
            emitted++
            listener.onToken(token)
        }
        val ok = generate(liteRt, llama, engine, prompt, system, spec, null, counting, warmUser, sessionKey, false, allowPark)
        if (ok || warmUser == null || llama == null || emitted > 0) return ok
        Log.i(tag, "TEST_RT_04_6_MISS")
        llama.clearKv()
        if (!keepTurns) slots.clearActiveTurns()
        return generate(liteRt, llama, engine, prompt, system, spec, null, listener, null, sessionKey, false, allowPark)
    }

    private fun generate(
        liteRt: LiteRtLlmEngine?,
        llama: LlamaEngine?,
        engine: CompositeInferenceEngine,
        prompt: String,
        system: String?,
        spec: WorkerLoadSpec,
        frame: FrameMemoryHelper.MappedFrame?,
        listener: TokenListener,
        warmUser: String?,
        sessionKey: String?,
        silent: Boolean,
        allowPark: Boolean,
    ): Boolean = if (liteRt != null && frame != null) {
        liteRt.streamWithImage(prompt, frame.pixels, frame.width, frame.height, listener, system)
    } else if (liteRt != null) {
        liteRt.streamText(
            prompt,
            system,
            listener,
            sessionKey = sessionKey,
            warmUserText = warmUser,
            silent = silent,
            allowPark = allowPark,
        )
    } else if (llama != null) {
        val warm = warmUser != null && frame == null
        llama.generate(
            prompt = if (warm) SessionCache.suffixText(warmUser!!) else EnginePrompt.join(prompt, system),
            maxTokens = spec.maxTokens,
            temperature = spec.temperature,
            topK = spec.topK,
            topP = spec.topP,
            frame = frame?.pixels,
            frameWidth = frame?.width ?: 0,
            frameHeight = frame?.height ?: 0,
            applyChatTemplate = if (warm) false else spec.applyChatTemplate,
            maxThoughtTokens = spec.maxThoughtTokens,
            warmSuffix = warm,
            listener = listener,
        )
    } else {
        val joined = EnginePrompt.join(prompt, system)
        var any = false
        engine.streamInference(joined) { token ->
            any = true
            listener.onToken(token)
        }
        any
    }

    /** Total RAM minus headroom, or free RAM minus headroom when Android reports low memory. */
    private fun permissibleBytes(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val headroom = ModalityResidencyPolicy.targetHeadroom(info.totalMem)
        val base = if (info.lowMemory) info.availMem else info.totalMem
        return (base - headroom).coerceAtLeast(0L)
    }

    private fun emit(
        events: WorkerTurnEvents,
        code: Int,
        spec: WorkerLoadSpec,
        swapFrom: String,
        swapTo: String,
        started: Long,
    ) {
        val detail = InferenceStatusDetail.encode(spec.modality, spec.modelId, swapFrom, swapTo)
        events.onStatus(code, detail, (System.currentTimeMillis() - started).coerceAtLeast(0L))
    }

    private fun fail(
        writer: TokenPipeWriter?,
        events: WorkerTurnEvents,
        code: Int,
        message: String,
    ) {
        try {
            writer?.close()
        } catch (_: Exception) {
        }
        events.onError(code, message)
    }
}
