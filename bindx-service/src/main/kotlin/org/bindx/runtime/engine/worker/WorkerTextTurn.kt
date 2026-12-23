package org.bindx.runtime.engine.worker

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import org.bindx.core.AudioMemoryHelper
import org.bindx.core.BindXError
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.ExecutionMode
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.GeneratedImage
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.Modality
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.common.NonThinkingStream
import org.bindx.runtime.engine.AccelerationPreference
import org.bindx.runtime.engine.AudioClip
import org.bindx.runtime.engine.CompositeInferenceEngine
import org.bindx.runtime.engine.EngineConfig
import org.bindx.runtime.engine.EngineTurnCounts
import org.bindx.runtime.engine.HardwareDelegateFault
import org.bindx.runtime.engine.LiteRtLlmEngine
import org.bindx.runtime.engine.LlamaEngine
import org.bindx.runtime.engine.ModalityResidencyPolicy
import org.bindx.runtime.engine.ModelFormat
import org.bindx.runtime.engine.ModelPerfLog
import org.bindx.runtime.engine.SessionCache
import org.bindx.runtime.engine.SessionRole
import org.bindx.runtime.engine.SessionSlotMemory
import org.bindx.runtime.engine.TensorFoldEngine
import org.bindx.runtime.engine.TokenListener
import org.bindx.runtime.engine.VisionImage
import org.bindx.runtime.service.AdaptiveTokenMicroBatcher
import org.bindx.runtime.service.LargePromptFrame
import org.bindx.runtime.service.VideoInGate
import org.bindx.runtime.storage.Lfm3Family
import org.bindx.runtime.storage.SafModelLoader
import org.bindx.runtime.storage.SafTensorFoldBridge
import org.bindx.runtime.storage.TensorFoldPackPath
import org.json.JSONArray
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

    /** TTS-01.3 mixed audio chunk. */
    fun onAudioChunk(pcm: ByteArray, sampleRate: Int) = Unit
}

/**
 * One text or vision turn inside `:inference_worker`.
 * Maps Lane 3, reads a large prompt, and writes Lane 2. The daemon does not see token bytes.
 */

/** Why a turn that ended without a single token failed. One clear line, no retry hint. */
internal object EmptyTurnMessage {
    fun of(imageCount: Int, imageNoun: String, liteRt: Boolean, warm: Boolean, audioCount: Int = 0): String = when {
        audioCount > 0 && liteRt -> "Could not hear the ${SpeechInTurn.clipNoun(audioCount)} with the LiteRT audio encoder."
        audioCount > 0 -> "Could not hear the ${SpeechInTurn.clipNoun(audioCount)} with the projector's audio encoder."
        imageCount > 0 && liteRt -> "Could not read the $imageNoun with the LiteRT vision encoder."
        imageCount > 0 -> "Could not read the $imageNoun with the loaded vision projector."
        warm -> "The model ended its reply at the first token of this follow-up turn on the reused context. Nothing was generated."
        else -> "Inference engine failed to produce tokens for prompt."
    }
}

internal class WorkerTextTurn(
    internal val context: Context,
    private val engines: () -> CompositeInferenceEngine = {
        CompositeInferenceEngine(context)
    },
    private val openModelFd: (Uri) -> Int = { uri -> SafModelLoader(context).openNativeFd(uri) },
) {
    internal val tag = "InferenceWorker"

    // Published to a TTS turn that failed to take textTurnMutex. A failed tryLock does not
    // synchronize with the holder, so these reads have to be volatile.
    @Volatile private var residentUri: String? = null

    @Volatile private var residentAccel: String? = null

    @Volatile private var residentVisionAccel: String? = null

    @Volatile private var residentDraft: String? = null

    /** Context window loaded on the resident lane (ENG-16.3.5). Zero until loaded or after unload. */
    @Volatile private var residentNCtx: Int = 0

    /** [LlamaEngine.weightsEpoch] observed when this lane last loaded. A newer epoch means another lane replaced the weights. */
    @Volatile private var residentWeightsEpoch: Long = 0
    private var opened = false
    internal val slots = SessionSlotMemory()
    private val tensorFoldSafBridge by lazy { SafTensorFoldBridge(context) }

    /** True while the last llama turn read only a framed follow-up on the reused context. */
    internal var lastTurnWarm = false

    /** Same GGUF already loaded. Does not call into native, so it does not wait on the text turn's lock. */
    internal fun canSpeakDuringText(spec: WorkerLoadSpec): Boolean = overlapBlockReason(spec) == null

    /** Null when [canSpeakDuringText] is true. A short reason otherwise, for the wait log. */
    internal fun overlapBlockReason(spec: WorkerLoadSpec): String? {
        val uri = residentUri
        if (uri == null) return "no-resident"
        if (uri != spec.modelUri) return "uri"
        if (residentAccel != spec.acceleration) return "accel"
        if (engines().activeEngine !is LlamaEngine) return "engine"
        return null
    }

    /**
     * Speech-out while a text turn holds the worker mutex. Arms the native yield before any
     * pipe work so the text reply stays inside generateTokens, then calls [speakOut] only.
     * Does not load, discard slots, or bind the session.
     */
    internal fun speakDuringText(
        request: InferenceRequest,
        outboundTokenPipe: ParcelFileDescriptor?,
        largePromptPipe: ParcelFileDescriptor?,
        spec: WorkerLoadSpec,
        events: WorkerTurnEvents,
        isCancelled: () -> Boolean,
    ) {
        val started = System.currentTimeMillis()
        val engine = engines()
        val llama = engine.activeEngine as? LlamaEngine
        if (llama == null || !canSpeakDuringText(spec)) {
            fail(null, events, BindXError.ERROR_INTERNAL, "Speech-out could not share the resident text model.")
            return
        }
        Log.i(tag, "LFM3_TURN speech overlaps resident text model=${spec.modelId}")
        llama.setSpeechPending(true)
        try {
            val promptPayload = if (largePromptPipe != null) LargePromptFrame.read(largePromptPipe) else null
            val prompt = promptPayload?.prompt?.takeIf { it.isNotEmpty() } ?: request.prompt
            val system = promptPayload?.system ?: request.systemPrompt
            if (outboundTokenPipe == null) {
                fail(null, events, BindXError.ERROR_INTERNAL, "Token pipe was not handed to the worker.")
                return
            }
            val writer = TokenPipeHelper.openWriter(outboundTokenPipe)
            if (engines().activeEngine !== llama || !canSpeakDuringText(spec)) {
                fail(writer, events, BindXError.ERROR_INTERNAL, "The text model changed before speech-out started.")
                return
            }
            speakOut(request, llama, prompt, system, spec, writer, events, started, cold = false, loadDurationMs = 0L, isCancelled)
        } finally {
            llama.setSpeechPending(false)
        }
    }

    fun unload() {
        slots.discardAll()
        tensorFoldSafBridge.closeAll()
        residentUri = null
        residentAccel = null
        residentVisionAccel = null
        residentDraft = null
        residentNCtx = 0
        residentWeightsEpoch = 0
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
        isCancelled: () -> Boolean = { false },
    ) {
        val started = System.currentTimeMillis()
        var frames: FrameMemoryHelper.MappedFrames? = null
        var audioMapped: AudioMemoryHelper.MappedClips? = null
        var writer: TokenPipeWriter? = null
        // Set while a llama turn has moved the KV past the stored turns and not yet committed them.
        // A turn that ends any other way (stop, error, closed pipe) leaves a KV the stored turns do not
        // describe, so the next turn must read the whole prompt again. Cleared on commit.
        var staleLlama: LlamaEngine? = null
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
            val budgetProblem = frameBudgetProblem(request.frameMemories, request.framesAreVideo)
            if (budgetProblem != null) {
                fail(writer, events, BindXError.ERROR_BAD_REQUEST, budgetProblem)
                return
            }
            frames = if (request.frameMemories.isEmpty()) {
                null
            } else {
                val mapped = FrameMemoryHelper.mapAll(request.frameMemories)
                mapped.frames.forEachIndexed { index, frame ->
                    Log.i(tag, "FRAME_MAPPED #$index width=${frame.width} height=${frame.height}")
                }
                mapped
            }
            val images = frames?.frames?.map { VisionImage(it.pixels, it.width, it.height, videoFrame = request.framesAreVideo) }.orEmpty()
            if (request.silent && images.isNotEmpty()) {
                fail(writer, events, BindXError.ERROR_BAD_REQUEST, "A silent turn cannot carry images.")
                return
            }
            val audioProblem = audioBudgetProblem(request.audioMemories)
            if (audioProblem != null) {
                fail(writer, events, BindXError.ERROR_BAD_REQUEST, audioProblem)
                return
            }
            audioMapped = if (request.audioMemories.isEmpty()) null else AudioMemoryHelper.mapAll(request.audioMemories)
            val audio = audioMapped?.clips?.map { AudioClip(it.samples, it.sampleCount) }.orEmpty()
            val transcriptionProblem = SpeechInTurn.transcriptionProblem(
                silent = request.silent,
                audioCount = audio.size,
                imageCount = images.size,
                maxThoughtTokens = spec.maxThoughtTokens,
            )
            if (transcriptionProblem != null) {
                Log.e(tag, "TEST_STT_THROWAWAY_FAIL $transcriptionProblem")
                fail(writer, events, BindXError.ERROR_BAD_REQUEST, transcriptionProblem)
                return
            }
            if (audio.isNotEmpty()) {
                Log.i(tag, "TEST_GEMMA_SPEECH_IN_WORKER clips=${audio.size} ms=${audio.joinToString(",") { it.durationMs.toString() }}")
            }
            opened = true
            val engine = engines()
            val weightsEpoch = engine.llamaEngine.weightsEpoch
            // A dictation load of a different pack leaves this lane's URI in place and the KV empty.
            val weightsReplaced = residentUri != null && weightsEpoch != residentWeightsEpoch
            val cold = weightsReplaced ||
                residentUri != spec.modelUri ||
                residentAccel != spec.acceleration ||
                residentVisionAccel != spec.visionAcceleration ||
                residentDraft != spec.draftUri.orEmpty() ||
                residentNCtx != spec.nCtx ||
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
                    residentUri = null
                    residentVisionAccel = null
                    residentNCtx = 0
                    val reason = engine.llamaEngine.lastLoadError?.let { " $it" }.orEmpty()
                    fail(writer, events, BindXError.ERROR_INTERNAL, "Failed to load model '${spec.displayName}' into native engine.$reason")
                    return
                }
                loadDurationMs = System.currentTimeMillis() - loadStarted
                residentUri = spec.modelUri
                residentAccel = spec.acceleration
                residentVisionAccel = spec.visionAcceleration
                residentDraft = spec.draftUri.orEmpty()
                residentNCtx = spec.nCtx
                residentWeightsEpoch = engine.llamaEngine.weightsEpoch
            }
            slots.bindModel(spec.modelId)
            if (!engine.isReady()) {
                fail(writer, events, BindXError.ERROR_INTERNAL, "Inference engine is not ready or resident.")
                return
            }
            val active = engine.activeEngine
            val activeLlama = active as? LlamaEngine
            val activeLiteRt = active as? LiteRtLlmEngine
            val activeTensorFold = active as? TensorFoldEngine
            // Actual backend: LiteRT reports the cascade tier it landed on. llama.cpp PREFER_GPU
            // is whichever device find_gpu_device() selected (OpenCL, or Vulkan when that prop is set).
            val actualBackend = when {
                activeTensorFold != null -> activeTensorFold.getActiveBackendName()
                activeLiteRt != null -> activeLiteRt.getActiveBackendName()
                activeLlama != null -> when (spec.acceleration) {
                    AccelerationPreference.PREFER_GPU.name -> "Qualcomm Adreno GPU"
                    AccelerationPreference.PREFER_NPU.name -> "Qualcomm Hexagon NPU"
                    else -> "CPU"
                }
                else -> ""
            }
            if (spec.requiredTier.isNotEmpty()) {
                val actualTier = org.bindx.runtime.engine.AccelerationProfile.tierOf(actualBackend)
                if (actualTier != spec.requiredTier) {
                    val on = actualBackend.ifBlank { "an unknown backend" }
                    Log.e(tag, "ACCEL_PROFILE_MISMATCH required=${spec.requiredTier} actual='$actualBackend' model=${spec.modelId}")
                    fail(
                        writer,
                        events,
                        BindXError.ERROR_BAD_REQUEST,
                        "${spec.requiredTier} was requested but '${spec.displayName}' loaded on $on. No fallback for an explicit acceleration profile.",
                    )
                    return
                }
            }
            if (request.executionMode == ExecutionMode.PRELOAD) {
                finishPreload(request, writer, events, spec, activeLlama, started, cold, loadDurationMs, actualBackend, isCancelled)
                return
            }
            if (images.isNotEmpty()) {
                val canSee = activeLiteRt != null || (activeLlama != null && activeLlama.hasVisionProjector())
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
                Log.i(tag, "TEST_VIS_01_4_FRAME count=${images.size} ${images.joinToString(",") { "${it.width}x${it.height}" }}")
            }
            val videoProblem = VideoInGate.engineProblem(
                framesAreVideo = request.framesAreVideo && images.isNotEmpty(),
                llama = activeLlama != null,
                llamaHasProjector = activeLlama?.hasVisionProjector() == true,
                modelName = spec.displayName,
            )
            if (videoProblem != null) {
                Log.e(tag, "TEST_LFM3_VIDEO_FAIL $videoProblem")
                fail(writer, events, BindXError.ERROR_BAD_REQUEST, videoProblem)
                return
            }
            if (request.framesAreVideo && images.isNotEmpty()) {
                Log.i(tag, "TEST_LFM3_VIDEO_WORKER frames=${images.size} model=${spec.displayName}")
            }
            val audioEngineProblem = SpeechInTurn.engineProblem(
                audioCount = audio.size,
                liteRt = activeLiteRt != null,
                liteRtHears = activeLiteRt?.hearsAudio == true,
                llama = activeLlama != null,
                llamaHasProjector = activeLlama?.hasVisionProjector() == true,
            )
            if (audioEngineProblem != null) {
                Log.e(tag, "TEST_GEMMA_SPEECH_IN_FAIL $audioEngineProblem")
                fail(writer, events, BindXError.ERROR_BAD_REQUEST, audioEngineProblem)
                return
            }
            if (request.modality.equals(org.bindx.core.Modality.TTS, ignoreCase = true)) {
                val llama = activeLlama
                if (llama == null) {
                    fail(writer, events, BindXError.ERROR_BAD_REQUEST, "${spec.displayName} cannot speak: LFM3 speech-out runs on a GGUF model.")
                    return
                }
                val pipe = writer ?: return
                writer = null
                speakOut(request, llama, prompt, system, spec, pipe, events, started, cold, loadDurationMs, isCancelled)
                return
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
            // WARMING_UP ends a real load and starts the prompt read. A turn on a resident model has no load to end.
            if (cold) emit(events, InferenceStatus.WARMING_UP, spec, "", "", started)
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
            // The media key ties the KV to these exact images. Both llama.cpp and LiteRT retain media KV.
            val mediaKey = if (images.isNotEmpty() && (activeLlama != null || activeLiteRt != null)) {
                SessionCache.mediaKey(images.map { it.pixels }, images.map { it.width }, images.map { it.height })
            } else {
                ""
            }
            if (activeLlama != null && !request.silent) staleLlama = activeLlama
            if (activeLlama != null && spec.mixedAudio) {
                val depth = org.bindx.runtime.storage.Lfm3DepthManifest.resolve(
                    spec.modelUri,
                    org.bindx.runtime.ui.models.ModelTuningPrefs.ttsBackendOverride(
                        org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(context),
                        spec.modelId,
                    ),
                    org.bindx.runtime.engine.HardwareAssetMatrix.getSocModel(),
                    context,
                )
                activeLlama.prepareSpeechDepth(depth)
            }
            activeLlama?.contextBeat = { count -> events.onContextTokens(count) }
            activeLlama?.prefillBeat = { tokens, ms -> events.onPrefill(tokens, ms) }
            activeLlama?.audioChunkBeat = { pcm, rate -> events.onAudioChunk(pcm, rate) }
            activeLiteRt?.contextBeat = { count -> events.onContextTokens(count) }
            activeLiteRt?.prefillBeat = { tokens, ms -> events.onPrefill(tokens, ms) }
            activeTensorFold?.contextBeat = { count -> events.onContextTokens(count) }
            activeTensorFold?.prefillBeat = { tokens, ms -> events.onPrefill(tokens, ms) }
            var sentReadStart = false
            activeTensorFold?.prefillProgressBeat = { done, total ->
                if (total > 0) {
                    val code = if (!sentReadStart) {
                        sentReadStart = true
                        InferenceStatus.WARMING_UP
                    } else {
                        InferenceStatus.WORKER_ALIVE
                    }
                    emit(events, code, spec, "", "", started, read = "$done/$total")
                }
            }
            val structured = structuredTurn(request, prompt, activeLlama, liteRt = activeLiteRt != null, tensorFold = activeTensorFold != null)
            if (structured.unsupported) {
                fail(pipe, events, BindXError.ERROR_BAD_REQUEST, "This model's chat template does not include tool calls.")
                return
            }
            val toClient = TokenListener { token ->
                // A cancelled job (the client cancelled the call) stops generation at the next token.
                if (isCancelled()) return@TokenListener false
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
            val toolCallFilter = if (activeTensorFold != null && !structured.toolsJson.isNullOrBlank()) {
                TensorFoldToolCallFilter { toClient.onToken(it) }
            } else {
                null
            }
            val clientTarget = toolCallFilter?.let { filter -> TokenListener { filter.push(it) } } ?: toClient
            // Thinking off (budget 0): the client gets the answer only. Thought blocks and leaked thought
            // markers are dropped here for both engines; a reply that was only thought fails the turn.
            val answerOnly = if (spec.maxThoughtTokens == 0) NonThinkingStream { clientTarget.onToken(it) } else null
            val baseListener = answerOnly?.let { stream -> TokenListener { stream.push(it) } } ?: clientTarget
            val loopGuard = org.bindx.runtime.common.LoopGuard(
                org.bindx.runtime.common.LoopGuardMode.fromStored(spec.loopGuardMode),
            )
            val listener = TokenListener { token ->
                if (!loopGuard.recoveredFromThinking) {
                    val hit = loopGuard.onToken(token)
                    if (hit != null) {
                        Log.w(
                            tag,
                            "LOOP_GUARD_TRIGGERED kind=${hit.kind} period=${hit.periodTokens} " +
                                "inThinking=${hit.inThinking} detail=${hit.detail}",
                        )
                        return@TokenListener false
                    }
                }
                baseListener.onToken(token)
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
            lastTurnWarm = false
            var success = try {
                try {
                    generateSession(
                        request,
                        activeLiteRt,
                        activeLlama,
                        engine,
                        prompt,
                        system,
                        spec,
                        images,
                        mediaKey,
                        listener,
                        audio,
                        structured.messagesJson,
                        structured.toolsJson,
                        loopGuard,
                    )
                } catch (_: MediaCacheMissException) {
                    fail(pipe, events, BindXError.ERROR_MEDIA_CACHE_MISS, BindXError.getMessage(BindXError.ERROR_MEDIA_CACHE_MISS))
                    return
                }
            } finally {
                activeLlama?.contextBeat = null
                activeLlama?.prefillBeat = null
                activeLiteRt?.contextBeat = null
                activeLiteRt?.prefillBeat = null
                activeTensorFold?.contextBeat = null
                activeTensorFold?.prefillBeat = null
                activeTensorFold?.prefillProgressBeat = null
            }
            // Vulkan on this Adreno throws during decode (device lost or a shader that will not
            // compile). That used to abort the worker. Catching it leaves the process up; reload
            // once on the next GPU device, which is OpenCL after the fault flag is set.
            if (!success && !generated && activeLlama?.vulkanGaveUp() == true && !isCancelled()) {
                Log.e(tag, "VULKAN_FAULT reloading on the next GPU device")
                residentUri = null
                try {
                    engine.unload()
                } catch (e: Exception) {
                    Log.w(tag, "unload after Vulkan fault: ${e.message}")
                }
                if (!load(engine, spec)) {
                    val reason = engine.llamaEngine.lastLoadError?.let { " $it" }.orEmpty()
                    fail(pipe, events, BindXError.ERROR_INTERNAL, "GPU faulted and the reload failed.$reason")
                    return
                }
                residentUri = spec.modelUri
                residentAccel = spec.acceleration
                residentVisionAccel = spec.visionAcceleration
                residentNCtx = spec.nCtx
                residentWeightsEpoch = engine.llamaEngine.weightsEpoch
                activeLlama.contextBeat = { count -> events.onContextTokens(count) }
                activeLlama.prefillBeat = { tokens, ms -> events.onPrefill(tokens, ms) }
                activeLlama.audioChunkBeat = { pcm, rate -> events.onAudioChunk(pcm, rate) }
                success = try {
                    generateSession(
                        request,
                        activeLiteRt,
                        activeLlama,
                        engine,
                        prompt,
                        system,
                        spec,
                        images,
                        mediaKey,
                        listener,
                        audio,
                        structured.messagesJson,
                        structured.toolsJson,
                        loopGuard,
                    )
                } finally {
                    activeLlama.contextBeat = null
                    activeLlama.prefillBeat = null
                }
            }
            if (isCancelled()) {
                if (SpeechInTurn.isTranscription(request.silent, audio.size)) {
                    Log.i(tag, "TEST_STT_THROWAWAY_WORKER_CANCELLED requestId=${request.requestId}")
                }
                throw CancellationException("Generation stopped by user")
            }
            if (success && loopGuard.detection != null && !loopGuard.recoveredFromThinking) {
                if (loopGuard.detection!!.inThinking && activeTensorFold == null) {
                    toClient.onToken("\n</think>\n")
                }
            }
            if (success && answerOnly != null) {
                answerOnly.finish()
                if (answerOnly.thoughtChars > 0) {
                    Log.w(tag, "TEST_THOUGHT_DROPPED thinking=off thoughtChars=${answerOnly.thoughtChars} answerChars=${answerOnly.answerChars}")
                }
            }
            if (success) {
                toolCallFilter?.finish()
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
            val counts = when {
                activeLlama != null -> activeLlama.takeTurnCounts()
                activeLiteRt != null -> activeLiteRt.takeTurnCounts()
                activeTensorFold != null -> activeTensorFold.takeTurnCounts()
                else -> null
            }
            val toolCalls = counts?.toolCallsJson.orEmpty().ifBlank {
                if (activeTensorFold != null && !structured.toolsJson.isNullOrBlank()) {
                    val rawToolSource = toolCallFilter?.capturedToolText()?.ifBlank { response.toString() } ?: response.toString()
                    parseTensorFoldToolCalls(rawToolSource)
                } else {
                    ""
                }
            }
            val toolOnly = toolCalls.isNotBlank()
            if (!success || (!toolOnly && (!generated || response.isEmpty()))) {
                val message = EmptyTurnMessage.of(
                    imageCount = images.size,
                    imageNoun = attachedImages(images.size),
                    liteRt = activeLiteRt != null,
                    warm = lastTurnWarm,
                    audioCount = audio.size,
                )
                Log.e(
                    tag,
                    "TEST_TURN_EMPTY warm=$lastTurnWarm images=${images.size} audio=${audio.size} success=$success generated=$generated",
                )
                fail(pipe, events, BindXError.ERROR_INTERNAL, message)
                return
            }
            // A Jinja tool prefill is not a string warm frame. Leave the KV unmatched so the next turn reads again.
            val keepWarm = structured.messagesJson.isNullOrBlank() && SpeechInTurn.commits(
                silent = request.silent,
                audioCount = audio.size,
                imageCount = images.size,
                llama = activeLlama != null,
                oneShot = SessionCache.isOneShot(request.sessionId.orEmpty()),
            )
            if (keepWarm) {
                val committedMediaKey = SessionCache.combineMediaKeys(slots.activeMediaKey(), mediaKey)
                slots.commit(prompt, response.toString(), committedMediaKey)
                staleLlama = null
            }
            val durationMs = (System.currentTimeMillis() - genStarted).coerceAtLeast(1L)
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
            val finishReason = when {
                toolCalls.isNotBlank() -> EngineTurnCounts.FINISH_TOOL_CALL
                loopGuard.detection != null && !loopGuard.recoveredFromThinking -> "loop"
                else -> counts?.finishReason ?: EngineTurnCounts.FINISH_STOP
            }
            val audit = JSONObject()
                .put("responseText", response.toString())
                .put("completionTokens", publishedCompletion)
                .put("contextTokens", counts?.contextTokens ?: 0)
                .put("finishReason", finishReason)
                .put("prefillMs", counts?.prefillMs ?: 0L)
                .put("imageCount", counts?.media?.imageCount ?: 0)
                .put("imageTokens", counts?.media?.imageTokens ?: 0)
                .put("imagePreprocessMs", counts?.media?.preprocessMs ?: 0L)
                .put("imageEncodeMs", counts?.media?.encodeMs ?: 0L)
                .put("audioCount", audio.size)
                .put("audioMs", audio.sumOf { it.durationMs })
                .put("audioTokens", counts?.media?.audioTokens ?: 0)
                .put("audioEncodeMs", counts?.media?.audioEncodeMs ?: 0L)
                .put("loadDurationMs", loadDurationMs)
                .put("ttftMs", ttftMs.coerceAtLeast(0L))
                // LLM ASR (LFM3): native audio encode + transcript decode; see SpeechInTurn.asrGenerationMs.
                .put(
                    "generationMs",
                    SpeechInTurn.asrGenerationMs(
                        transcription = SpeechInTurn.isTranscription(request.silent, audio.size),
                        audioEncodeMs = counts?.media?.audioEncodeMs ?: 0L,
                        durationMs = durationMs,
                        ttftMs = ttftMs,
                    ),
                )
                .put("coldLoad", cold)
                .put("systemPrompt", system ?: "")
                .put("backend", actualBackend)
                .put("toolCallsJson", toolCalls)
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
            staleLlama?.let {
                it.clearKv()
                slots.clearActiveTurns()
            }
            try {
                frames?.close()
            } catch (_: Exception) {
            }
            try {
                audioMapped?.close()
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

    /**
     * The weights are resident. A speech-in preload also builds the audio encoder and drops the
     * session it opened so the microphone can start one of its own. A speech-out preload speaks
     * one short phrase and discards it, which is what builds the speech graph.
     */
    private fun finishPreload(
        request: InferenceRequest,
        pipe: TokenPipeWriter?,
        events: WorkerTurnEvents,
        spec: WorkerLoadSpec,
        llama: LlamaEngine?,
        started: Long,
        cold: Boolean,
        loadDurationMs: Long,
        backend: String,
        isCancelled: () -> Boolean,
    ) {
        if (pipe == null) {
            fail(null, events, BindXError.ERROR_INTERNAL, "Token pipe was not handed to the worker.")
            return
        }
        if (isCancelled()) throw CancellationException("Preload stopped")
        if (request.modality.equals(Modality.STT, ignoreCase = true) && llama != null) {
            val startedAsr = llama.startLiveAsr(Lfm3Family.LIVE_ASR_PROMPT)
            val asrError = if (startedAsr) "" else llama.liveAsrError()
            if (startedAsr) llama.cancelLiveAsr()
            if (!LiveAsrPreload.warmed(startedAsr, asrError)) {
                fail(pipe, events, BindXError.ERROR_INTERNAL, asrError.ifBlank { "Speech-in did not warm up." })
                return
            }
            Log.i(tag, "TEST_PRELOAD_STT model=${spec.modelId} streaming=$startedAsr")
        }
        if (isCancelled()) throw CancellationException("Preload stopped")
        if (request.modality.equals(Modality.TTS, ignoreCase = true) && llama != null) {
            Log.i(tag, "TEST_PRELOAD_TTS model=${spec.modelId} cold=$cold")
            speakOut(
                request,
                llama,
                request.prompt.ifBlank { "Hi." },
                request.systemPrompt,
                spec,
                pipe,
                events,
                started,
                cold,
                loadDurationMs,
                isCancelled,
            )
            return
        }
        Log.i(tag, "TEST_PRELOAD_DONE modality=${request.modality} model=${spec.modelId} cold=$cold loadMs=$loadDurationMs")
        emit(events, InferenceStatus.IDLE, spec, "", "", started)
        pipe.close()
        val audit = JSONObject()
            .put("responseText", "")
            .put("completionTokens", 0)
            .put("contextTokens", 0)
            .put("finishReason", EngineTurnCounts.FINISH_STOP)
            .put("prefillMs", 0)
            .put("loadDurationMs", loadDurationMs)
            .put("ttftMs", 0)
            .put("coldLoad", cold)
            .put("generationMs", 0)
            .put("backend", backend)
            .toString()
        events.onFinished(0, 0, 1L, audit)
    }

    private fun load(engine: CompositeInferenceEngine, spec: WorkerLoadSpec): Boolean {
        val format = runCatching { ModelFormat.valueOf(spec.format) }.getOrDefault(ModelFormat.GGUF)
        val accel = runCatching { AccelerationPreference.valueOf(spec.acceleration) }
            .getOrDefault(AccelerationPreference.AUTO)
        val visionAccel = runCatching { AccelerationPreference.valueOf(spec.visionAcceleration) }
            .getOrDefault(if (format == ModelFormat.GGUF) AccelerationPreference.CPU_ONLY else AccelerationPreference.AUTO)
        if (format == ModelFormat.TENSORFOLD) {
            val dirPath =
                tensorFoldSafBridge.resolveReadableDirectory(spec.modelId, spec.modelUri)
                    ?: TensorFoldPackPath.directory(spec.modelUri)
                    ?: spec.modelUri
            val config = EngineConfig(
                contextLength = spec.nCtx,
                threadCount = spec.nThreads,
                temperature = spec.temperature,
                topP = spec.topP,
                topK = spec.topK,
                modelFormat = ModelFormat.TENSORFOLD,
                modelUri = dirPath,
                accelerationPreference = accel,
                visionAccelerationPreference = visionAccel,
                maxThoughtTokens = spec.maxThoughtTokens,
            )
            return engine.loadModel(-1, spec.sizeBytes, config)
        }
        val uri = Uri.parse(spec.modelUri)
        val fd = openModelFd(uri)
        val config = EngineConfig(
            contextLength = spec.nCtx,
            threadCount = spec.nThreads,
            temperature = spec.temperature,
            topP = spec.topP,
            topK = spec.topK,
            modelFormat = format,
            modelUri = spec.modelUri,
            accelerationPreference = accel,
            visionAccelerationPreference = visionAccel,
            projectorUri = if (format == ModelFormat.GGUF) spec.projectorUri else null,
            maxThoughtTokens = spec.maxThoughtTokens,
            draftUri = if (format == ModelFormat.GGUF) spec.draftUri else null,
        )
        return engine.loadModel(fd, spec.sizeBytes, config)
    }

    internal fun buildTensorFoldMessagesJson(
        prompt: String,
        system: String?,
        chatMessagesJson: String?,
    ): String {
        if (!chatMessagesJson.isNullOrBlank()) return chatMessagesJson
        val turns = SessionCache.parseTemplateTurns(prompt)
        val arr = JSONArray()
        val parsedSystem = turns.firstOrNull { it.role == SessionRole.SYSTEM }?.text
        val extraSystem = system?.trim()?.takeIf { it.isNotEmpty() }
        val combinedSystem = when {
            extraSystem != null && parsedSystem != null && extraSystem != parsedSystem -> "$extraSystem\n\n$parsedSystem"
            else -> extraSystem ?: parsedSystem
        }
        if (!combinedSystem.isNullOrBlank()) {
            arr.put(JSONObject().put("role", "system").put("content", combinedSystem))
        }
        var emittedNonSystem = false
        for (turn in turns) {
            val role = when (turn.role) {
                SessionRole.USER -> "user"
                SessionRole.ASSISTANT -> "assistant"
                SessionRole.SYSTEM, SessionRole.MEDIA -> continue
            }
            arr.put(JSONObject().put("role", role).put("content", turn.text))
            emittedNonSystem = true
        }
        if (!emittedNonSystem && prompt.trim().isNotEmpty()) {
            arr.put(JSONObject().put("role", "user").put("content", prompt.trim()))
        }
        return arr.toString()
    }

    /** Total RAM minus headroom, or free RAM minus headroom when Android reports low memory. */
    internal fun permissibleBytes(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val headroom = ModalityResidencyPolicy.targetHeadroom(info.totalMem)
        val base = if (info.lowMemory) info.availMem else info.totalMem
        return (base - headroom).coerceAtLeast(0L)
    }

    internal fun emit(
        events: WorkerTurnEvents,
        code: Int,
        spec: WorkerLoadSpec,
        swapFrom: String,
        swapTo: String,
        started: Long,
        read: String = "",
    ) {
        val detail = InferenceStatusDetail.encode(spec.modality, spec.modelId, swapFrom, swapTo, read = read)
        events.onStatus(code, detail, (System.currentTimeMillis() - started).coerceAtLeast(0L))
    }

    internal fun fail(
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

internal fun buildTensorFoldThinkingPrompt(
    messagesJson: String,
    maxThoughtTokens: Int,
    toolsJson: String? = null,
): String {
    val effort = when {
        maxThoughtTokens == 0 -> "off"
        maxThoughtTokens in 1..1024 -> "low"
        else -> "high"
    }
    val sb = StringBuilder()
    sb.append("<|im_start|>system\nReasoning effort is set to ").append(effort).append('.')
    if (!toolsJson.isNullOrBlank()) {
        val toolsArr = runCatching { JSONArray(toolsJson) }.getOrNull()
        if (toolsArr != null && toolsArr.length() > 0) {
            sb.append("\n\n# Tools\n\nYou may call one or more functions to assist with the user query.\n\n")
            sb.append("You are provided with function signatures within <tools></tools> XML tags:\n<tools>\n")
            for (i in 0 until toolsArr.length()) {
                val toolObj = toolsArr.optJSONObject(i) ?: continue
                val wrapped = if (toolObj.optString("type") == "function" && toolObj.has("function")) {
                    toolObj
                } else if (toolObj.has("function")) {
                    JSONObject().put("type", "function").put("function", toolObj.get("function"))
                } else {
                    JSONObject().put("type", "function").put("function", toolObj)
                }
                sb.append(wrapped.toString()).append('\n')
            }
            sb.append("</tools>\n\nIf you choose to call a function, use exactly this format:\n")
            sb.append("<tool_call>\n<function={function-name}>\n<parameter={parameter-name}>\n{parameter-value}\n</parameter>\n</function>\n</tool_call>\n\n")
            sb.append("<IMPORTANT>\nReminder:\n")
            sb.append("- Function calls MUST follow the specified format: an inner <function=...></function> block must be nested within <tool_call></tool_call> XML tags\n")
            sb.append("- Required parameters MUST be specified\n")
            sb.append("- Once you receive a <tool_response>, use it to answer the user directly instead of repeating the same tool call\n")
            sb.append("</IMPORTANT>")
        }
    }
    sb.append("<|im_end|>\n")
    val arr = JSONArray(messagesJson)
    var i = 0
    while (i < arr.length()) {
        val obj = arr.optJSONObject(i)
        if (obj == null) {
            i++
            continue
        }
        val rawRole = obj.optString("role")
        val role = if (rawRole == "developer") "system" else rawRole
        val content = obj.optString("content")
        when (role) {
            "system", "user" -> {
                sb.append("<|im_start|>").append(role).append('\n').append(content).append("<|im_end|>\n")
                i++
            }
            "assistant" -> {
                val trimmed = content.trim()
                sb.append("<|im_start|>assistant\n<think></think>").append(trimmed)
                val calls = obj.optJSONArray("tool_calls")
                if (calls != null && calls.length() > 0) {
                    if (trimmed.isNotEmpty()) sb.append('\n')
                    for (j in 0 until calls.length()) {
                        val call = calls.optJSONObject(j) ?: continue
                        val fn = call.optJSONObject("function")
                        val name = fn?.optString("name")?.ifBlank { null } ?: call.optString("name")
                        val rawArgs = fn?.opt("arguments") ?: call.opt("arguments")
                        val argsObj = when (rawArgs) {
                            is JSONObject -> rawArgs
                            is String -> runCatching { JSONObject(rawArgs) }.getOrNull()
                            else -> null
                        }
                        if (j > 0) sb.append('\n')
                        sb.append("<tool_call>\n<function=").append(name).append(">\n")
                        if (argsObj != null) {
                            val keys = argsObj.keys()
                            while (keys.hasNext()) {
                                val argName = keys.next()
                                val argVal = argsObj.opt(argName)
                                val valStr = if (argVal is String) argVal else argVal?.toString().orEmpty()
                                sb.append("<parameter=").append(argName).append(">\n")
                                    .append(valStr).append("\n</parameter>\n")
                            }
                        }
                        sb.append("</function>\n</tool_call>")
                    }
                    sb.append('\n')
                }
                sb.append("<|im_end|>\n")
                i++
            }
            "tool" -> {
                sb.append("<|im_start|>user\n")
                while (i < arr.length()) {
                    val toolObj = arr.optJSONObject(i)
                    val toolRole = toolObj?.optString("role")
                    if (toolRole != "tool") break
                    sb.append("<tool_response>\n")
                        .append(toolObj.optString("content"))
                        .append("\n</tool_response>\n")
                    i++
                }
                sb.append("<|im_end|>\n")
            }
            else -> i++
        }
    }
    sb.append("<|im_start|>assistant\n<think>")
    if (effort == "off") {
        sb.append("</think>")
    }
    return sb.toString()
}

private val TENSORFOLD_THINK_BLOCK_RE = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
private val TENSORFOLD_TOOL_CALL_RE = Regex("""<tool_call>([\s\S]*?)</tool_call>""", RegexOption.IGNORE_CASE)
private val TENSORFOLD_FUNCTION_RE = Regex("""<function=([^>\s]+)>([\s\S]*?)</function>?""", RegexOption.IGNORE_CASE)
private val TENSORFOLD_PARAM_RE = Regex("""<parameter=([^>\s]+)>([\s\S]*?)</parameter>""", RegexOption.IGNORE_CASE)

/**
 * Buffers streamed TensorFold tokens just enough to strip `<tool_call>...</tool_call>` and
 * `<function=...>...</function>` blocks outside `<think>...</think>` from visible client output,
 * while capturing them so [parseTensorFoldToolCalls] still extracts the structured call.
 */
internal class TensorFoldToolCallFilter(
    private val downstream: (String) -> Boolean,
) {
    private val pending = StringBuilder()
    private val capturedToolBlocks = StringBuilder()
    private var inThink = false
    private var inToolCall = false
    private var toolEndTag = ""
    private var skipLeadingNewlines = false

    fun push(token: String): Boolean {
        if (token.isEmpty()) return true
        pending.append(token)
        return drain(final = false)
    }

    fun finish(): Boolean = drain(final = true)

    fun capturedToolText(): String = capturedToolBlocks.toString()

    private fun drain(final: Boolean): Boolean {
        while (pending.isNotEmpty()) {
            val buf = pending.toString()
            if (inToolCall) {
                val endIdx = buf.indexOf(toolEndTag, ignoreCase = true)
                if (endIdx >= 0) {
                    val after = endIdx + toolEndTag.length
                    capturedToolBlocks.append(buf, 0, after)
                    pending.delete(0, after)
                    inToolCall = false
                    toolEndTag = ""
                    skipLeadingNewlines = true
                    continue
                }
                if (final) {
                    capturedToolBlocks.append(buf)
                    pending.clear()
                    val unclosed = capturedToolBlocks.toString()
                    if (parseTensorFoldToolCalls(unclosed).isBlank()) {
                        capturedToolBlocks.clear()
                        inToolCall = false
                        toolEndTag = ""
                        return downstream(unclosed)
                    }
                    inToolCall = false
                    toolEndTag = ""
                    return true
                }
                val hold = partialSuffixLen(buf, listOf(toolEndTag))
                val take = buf.length - hold
                if (take > 0) {
                    capturedToolBlocks.append(buf, 0, take)
                    pending.delete(0, take)
                }
                return true
            }

            if (skipLeadingNewlines) {
                var idx = 0
                while (idx < buf.length && (buf[idx] == '\n' || buf[idx] == '\r')) idx++
                if (idx > 0) {
                    pending.delete(0, idx)
                    if (pending.isNotEmpty()) {
                        skipLeadingNewlines = false
                    }
                    continue
                }
                skipLeadingNewlines = false
            }

            if (inThink) {
                val closeIdx = buf.indexOf("</think>", ignoreCase = true)
                if (closeIdx >= 0) {
                    val after = closeIdx + "</think>".length
                    val chunk = buf.substring(0, after)
                    pending.delete(0, after)
                    inThink = false
                    if (!downstream(chunk)) return false
                    continue
                }
                if (final) {
                    pending.clear()
                    return downstream(buf)
                }
                val hold = partialSuffixLen(buf, listOf("</think>"))
                val emitLen = buf.length - hold
                if (emitLen > 0) {
                    val chunk = buf.substring(0, emitLen)
                    pending.delete(0, emitLen)
                    if (!downstream(chunk)) return false
                }
                return true
            }

            val thinkIdx = buf.indexOf("<think>", ignoreCase = true)
            val tcIdx = buf.indexOf("<tool_call>", ignoreCase = true)
            val fnIdx = buf.indexOf("<function=", ignoreCase = true)
            val nextIdx = listOf(thinkIdx, tcIdx, fnIdx).filter { it >= 0 }.minOrNull() ?: -1
            if (nextIdx >= 0) {
                if (nextIdx > 0) {
                    val prefix = buf.substring(0, nextIdx)
                    pending.delete(0, nextIdx)
                    if (!downstream(prefix)) return false
                    continue
                }
                if (thinkIdx == 0) {
                    pending.delete(0, "<think>".length)
                    inThink = true
                    if (!downstream("<think>")) return false
                    continue
                }
                inToolCall = true
                toolEndTag = if (tcIdx == 0) "</tool_call>" else "</function>"
                capturedToolBlocks.append('\n')
                continue
            }

            if (final) {
                pending.clear()
                return downstream(buf)
            }
            val hold = partialSuffixLen(buf, OUTSIDE_OPEN_TAGS)
            val emitLen = buf.length - hold
            if (emitLen > 0) {
                val chunk = buf.substring(0, emitLen)
                pending.delete(0, emitLen)
                if (!downstream(chunk)) return false
            }
            return true
        }
        return true
    }

    private fun partialSuffixLen(text: String, tags: List<String>): Int {
        val lastLt = text.lastIndexOf('<')
        if (lastLt < 0) return 0
        val tail = text.substring(lastLt)
        for (tag in tags) {
            if (tail.length < tag.length && tag.startsWith(tail, ignoreCase = true)) {
                return tail.length
            }
        }
        return 0
    }

    private companion object {
        val OUTSIDE_OPEN_TAGS = listOf("<think>", "<tool_call>", "<function=")
    }
}

/**
 * Extracts Qwen 4 `<tool_call>` or bare `<function=...>` blocks outside `<think>...</think>` into the
 * JSON array expected by `InferenceStats.toolCallsJson` (`[{"id","name","arguments"}]`).
 * Note: TensorFold's `tokenizer.decode(..., skip_special_tokens=true)` strips `<tool_call>`/`</tool_call>`,
 * leaving bare `<function=name><parameter=k>v</parameter></function>` blocks.
 */
internal fun parseTensorFoldToolCalls(responseText: String): String {
    if (!responseText.contains("<function=", ignoreCase = true) &&
        !responseText.contains("<tool_call>", ignoreCase = true)
    ) {
        return ""
    }
    val outsideThink = TENSORFOLD_THINK_BLOCK_RE.replace(responseText, "")
    val out = JSONArray()
    TENSORFOLD_FUNCTION_RE.findAll(outsideThink).forEachIndexed { idx, fnMatch ->
        val fnName = fnMatch.groupValues[1].trim()
        if (fnName.isNotEmpty()) {
            val argsObj = JSONObject()
            TENSORFOLD_PARAM_RE.findAll(fnMatch.groupValues[2]).forEach { paramMatch ->
                val key = paramMatch.groupValues[1].trim()
                val value = paramMatch.groupValues[2].trim('\r', '\n')
                if (key.isNotEmpty()) argsObj.put(key, value)
            }
            out.put(
                JSONObject()
                    .put("id", "call-$idx")
                    .put("name", fnName)
                    .put("arguments", argsObj.toString()),
            )
        }
    }
    if (out.length() > 0) return out.toString()

    TENSORFOLD_TOOL_CALL_RE.findAll(outsideThink).forEachIndexed { idx, match ->
        val body = match.groupValues[1].trim()
        if (body.startsWith("{")) {
            val obj = runCatching { JSONObject(body) }.getOrNull()
            val fnObj = obj?.optJSONObject("function")
            val fnName = (fnObj?.optString("name")?.ifBlank { null } ?: obj?.optString("name").orEmpty()).trim()
            if (fnName.isNotEmpty()) {
                val rawArgs = fnObj?.opt("arguments") ?: obj?.opt("arguments")
                val argsJson = when (rawArgs) {
                    is JSONObject -> rawArgs.toString()
                    is String -> rawArgs.ifBlank { "{}" }
                    else -> "{}"
                }
                out.put(
                    JSONObject()
                        .put("id", obj?.optString("id")?.ifBlank { null } ?: "call-$idx")
                        .put("name", fnName)
                        .put("arguments", argsJson),
                )
            }
        }
    }
    return if (out.length() > 0) out.toString() else ""
}
