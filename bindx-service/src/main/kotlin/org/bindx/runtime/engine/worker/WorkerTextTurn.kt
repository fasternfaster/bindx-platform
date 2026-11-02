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
import org.bindx.core.FrameMemoryHelper
import org.bindx.runtime.common.NonThinkingStream
import org.bindx.core.GeneratedImage
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.engine.AccelerationPreference
import org.bindx.runtime.engine.AudioClip
import org.bindx.runtime.engine.CompositeInferenceEngine
import org.bindx.runtime.engine.EngineConfig
import org.bindx.runtime.engine.EngineTurnCounts
import org.bindx.runtime.engine.EnginePrompt
import org.bindx.runtime.engine.HardwareAssetMatrix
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
import org.bindx.runtime.engine.VisionImage
import org.bindx.runtime.service.AdaptiveTokenMicroBatcher
import org.bindx.runtime.service.LargePromptFrame
import org.bindx.runtime.service.VideoInGate
import org.bindx.runtime.storage.Lfm3DepthManifest
import org.bindx.runtime.storage.SafModelLoader
import org.bindx.runtime.ui.models.ModelTuningPrefs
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
    internal val slots = SessionSlotMemory()

    /** True while the last llama turn read only a framed follow-up on the reused context. */
    private var lastTurnWarm = false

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
                    val reason = engine.llamaEngine.lastLoadError?.let { " $it" }.orEmpty()
                    fail(writer, events, BindXError.ERROR_INTERNAL, "Failed to load model '${spec.displayName}' into native engine.$reason")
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
            // Actual backend: LiteRT reports the cascade tier it landed on; llama.cpp uses OpenCL only for PREFER_GPU.
            val actualBackend = when {
                activeLiteRt != null -> activeLiteRt.getActiveBackendName()
                activeLlama != null -> if (spec.acceleration == AccelerationPreference.PREFER_GPU.name) "Qualcomm Adreno GPU (OpenCL)" else "CPU"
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
            // The media key ties the KV to these exact images. A follow-up that sends the same images
            // again reuses the KV and the images are not read twice. LiteRT keeps no media KV.
            val mediaKey = if (activeLlama != null) {
                SessionCache.mediaKey(images.map { it.pixels }, images.map { it.width }, images.map { it.height })
            } else {
                ""
            }
            if (activeLlama != null && !request.silent) staleLlama = activeLlama
            activeLlama?.contextBeat = { count -> events.onContextTokens(count) }
            activeLlama?.prefillBeat = { tokens, ms -> events.onPrefill(tokens, ms) }
            activeLiteRt?.contextBeat = { count -> events.onContextTokens(count) }
            activeLiteRt?.prefillBeat = { tokens, ms -> events.onPrefill(tokens, ms) }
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
            // Thinking off (budget 0): the client gets the answer only. Thought blocks and leaked thought
            // markers are dropped here for both engines; a reply that was only thought fails the turn.
            val answerOnly = if (spec.maxThoughtTokens == 0) NonThinkingStream { toClient.onToken(it) } else null
            val listener = answerOnly?.let { stream -> TokenListener { stream.push(it) } } ?: toClient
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
            val success = try {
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
                )
            } finally {
                activeLlama?.contextBeat = null
                activeLlama?.prefillBeat = null
                activeLiteRt?.contextBeat = null
                activeLiteRt?.prefillBeat = null
            }
            if (isCancelled()) {
                if (SpeechInTurn.isTranscription(request.silent, audio.size)) {
                    Log.i(tag, "TEST_STT_THROWAWAY_WORKER_CANCELLED requestId=${request.requestId}")
                }
                throw CancellationException("Generation stopped by user")
            }
            if (success && answerOnly != null) {
                answerOnly.finish()
                if (answerOnly.thoughtChars > 0) {
                    Log.w(tag, "TEST_THOUGHT_DROPPED thinking=off thoughtChars=${answerOnly.thoughtChars} answerChars=${answerOnly.answerChars}")
                }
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
            if (SpeechInTurn.commits(
                    silent = request.silent,
                    audioCount = audio.size,
                    imageCount = images.size,
                    llama = activeLlama != null,
                    oneShot = SessionCache.isOneShot(request.sessionId.orEmpty()),
                )
            ) {
                slots.commit(prompt, response.toString(), mediaKey)
            }
            staleLlama = null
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
                .put("finishReason", counts?.finishReason ?: EngineTurnCounts.FINISH_STOP)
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
     * LFM3 speech-out on the resident text model (counted once: chat, speech-in and speech-out share the
     * weights). Speech runs on its own llama context, so this turn does not save or clear the chat KV.
     * When a text reply is in flight the two calls take turns at a sentence boundary. WAV bytes go to the
     * client as `data:audio/wav;base64,` on Lane 2 as each chunk is decoded, the same URI Piper and Phonon
     * use. The cache file is the returned WAV with concrete RIFF sizes.
     */
    internal fun speakOut(
        request: InferenceRequest,
        llama: LlamaEngine,
        text: String,
        voiceId: String?,
        spec: WorkerLoadSpec,
        pipe: TokenPipeWriter,
        events: WorkerTurnEvents,
        started: Long,
        cold: Boolean,
        loadDurationMs: Long,
        isCancelled: () -> Boolean,
    ) {
        val voice = try {
            Lfm3Voice.parse(voiceId)
        } catch (e: IllegalArgumentException) {
            fail(pipe, events, BindXError.ERROR_BAD_REQUEST, e.message ?: "Unknown LFM3 voice")
            return
        }
        val depth = Lfm3DepthManifest.resolve(
            spec.modelUri,
            ModelTuningPrefs.ttsBackendOverride(ModelTuningPrefs.prefs(context), spec.modelId),
            HardwareAssetMatrix.getSocModel(),
        )
        llama.prepareSpeechDepth(depth)
        Log.i(
            tag,
            "LFM3_DEPTH prepare backend=${depth.backend} wrapper=${depth.wrapper?.absolutePath ?: "-"} err=${depth.error ?: "-"}",
        )
        val genStarted = System.currentTimeMillis()
        emit(events, InferenceStatus.GENERATING, spec, "", "", started)
        // Ceiling for one sentence. The native loop does not stop the turn when sentences add past this.
        val maxFrames = Lfm3Voice.maxFrames(text)
        Log.i(tag, "TEST_LFM3_TTS_WORKER model=${spec.modelId} voice=${voice.id} chars=${text.length} maxFrames=$maxFrames chatTurns=${slots.activeTurns.size}")
        var frames = 0
        var chunks = 0
        var prefixSent = false
        var staged = ByteArray(0)
        var firstAudioAt = 0L
        val wav = try {
            llama.speechOut(text, voice.locale, voice.gender, maxFrames, -1, object : LlamaEngine.SpeechOutProgress {
                override fun onFrame(n: Int): Boolean {
                    frames = n
                    return !isCancelled()
                }

                override fun onPcm(pcm: ByteArray, sampleRate: Int): Boolean {
                    if (isCancelled()) return false
                    if (pcm.isEmpty() || sampleRate <= 0) return true
                    if (firstAudioAt == 0L) firstAudioAt = System.currentTimeMillis()
                    if (!prefixSent) {
                        pipe.writeLane2("data:audio/wav;base64,")
                        chunks++
                        prefixSent = true
                    }
                    val merged = if (staged.isEmpty()) pcm else staged + pcm
                    val usable = merged.size - merged.size % 3
                    if (usable > 0) {
                        val slice = if (usable == merged.size) merged else merged.copyOf(usable)
                        pipe.writeLane2(
                            android.util.Base64.encodeToString(
                                slice,
                                android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING,
                            ),
                        )
                        chunks++
                    }
                    staged = if (usable == merged.size) ByteArray(0) else merged.copyOfRange(usable, merged.size)
                    return true
                }
            })
        } catch (e: IllegalStateException) {
            if (isCancelled()) throw CancellationException("Speech-out stopped by user")
            Log.e(tag, "TEST_LFM3_TTS_FAIL ${e.message}")
            fail(pipe, events, BindXError.ERROR_INTERNAL, e.message ?: "LFM3 speech-out failed")
            return
        }
        if (staged.isNotEmpty()) {
            pipe.writeLane2(android.util.Base64.encodeToString(staged, android.util.Base64.NO_WRAP))
            chunks++
        }
        val phases = llama.speechOutTimings()
        val file = java.io.File(context.cacheDir, "lfm3_tts_${request.requestId.take(40).replace(Regex("[^A-Za-z0-9_-]"), "_")}.wav")
        file.writeBytes(wav)
        val durationMs = (System.currentTimeMillis() - genStarted).coerceAtLeast(1L)
        val ttftMs = if (firstAudioAt > 0L) (firstAudioAt - genStarted).coerceAtLeast(1L) else durationMs
        val audioMs = ((wav.size - 44).coerceAtLeast(0) / 2) * 1000L / 24000L
        Log.i(tag, "TEST_LFM3_TTS_DONE voice=${voice.id} frames=$frames wavBytes=${wav.size} audioMs=$audioMs genMs=$durationMs ttftMs=$ttftMs promptMs=${phases.promptMs} framesMs=${phases.generationMs} file=${file.absolutePath}")
        emit(events, InferenceStatus.IDLE, spec, "", "", started)
        pipe.close()
        val promptTokens = llama.countTokens(text).coerceAtLeast(1)
        val audit = JSONObject()
            .put("responseText", "[LFM3 speech-out ${voice.id}: ${audioMs} ms, $frames frames]")
            .put("audioFile", file.absolutePath)
            .put("audioBytes", wav.size.toLong())
            .put("completionTokens", frames.coerceAtLeast(1))
            .put("finishReason", "STOP")
            .put("loadDurationMs", loadDurationMs)
            .put("ttftMs", ttftMs)
            .put("prefillMs", phases.promptMs)
            .put("generationMs", phases.generationMs.coerceAtLeast(1L))
            .put("coldLoad", cold)
            .put("voice", voice.id)
            .toString()
        events.onFinished(chunks, promptTokens, durationMs, audit)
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
    internal fun generateSession(
        request: InferenceRequest,
        liteRt: LiteRtLlmEngine?,
        llama: LlamaEngine?,
        engine: CompositeInferenceEngine,
        prompt: String,
        system: String?,
        spec: WorkerLoadSpec,
        images: List<VisionImage>,
        mediaKey: String,
        listener: TokenListener,
        audio: List<AudioClip> = emptyList(),
    ): Boolean {
        val sessionId = request.sessionId.orEmpty()
        val oneShot = SessionCache.isOneShot(sessionId)
        val permissible = permissibleBytes()
        val allowParkLite = SessionCache.keepParkedCopy(SessionCache.litertSlotBytes(spec.nCtx), permissible)
        if (SpeechInTurn.isTranscription(request.silent, audio.size)) {
            return generateTranscription(liteRt, llama, prompt, spec, audio, listener)
        }
        if (audio.isNotEmpty()) {
            return generateSpeechIn(sessionId, oneShot, liteRt, llama, prompt, system, spec, images, audio, listener, permissible)
        }
        if (images.isNotEmpty() && llama == null) {
            // LiteRT reads the images through its own conversation and keeps no media KV to reuse.
            slots.dropActive()
            liteRt?.dropSessions()
            return generate(liteRt, null, engine, prompt, system, spec, images, listener, null, null, false, false)
        }
        if (images.isNotEmpty() && llama != null) {
            // The images are in the KV as embeddings after this turn. The slot keeps them, so a follow-up
            // that sends the same images again reads only its new text, and anything else (a new image,
            // a regenerated turn, another branch, a reloaded worker) reads the whole prompt and every image.
            if (oneShot) {
                parkLeaving(sessionId, llama, null, permissible, false)
                llama.clearKv()
                slots.clearActiveTurns()
            } else {
                activateSlot(sessionId, llama, null, permissible, false)
            }
            val warmUser = if (oneShot) null else warmUserText(prompt, llama, clearTurnsOnMiss = true, mediaKey = mediaKey)
            if (warmUser == null) {
                llama.clearKv()
                slots.clearActiveTurns()
            }
            return generateChecked(
                null, llama, engine, prompt, system, spec, listener, warmUser,
                sessionKey = if (oneShot) null else sessionId,
                allowPark = false,
                keepTurns = false,
                images = images,
            )
        }
        if (request.silent && llama != null) {
            return generateSilentLlama(llama, engine, sessionId, oneShot, prompt, system, spec, listener, permissible)
        }
        if (request.silent && liteRt != null) {
            return liteRt.streamText(prompt, system, listener, silent = true, maxTokens = spec.maxTokens)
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

    /**
     * A speech-in turn reads the whole prompt, then every image, then every clip. It reuses no warm KV and
     * is not committed, so the session's next turn reads its full history again.
     */
    private fun generateSpeechIn(
        sessionId: String,
        oneShot: Boolean,
        liteRt: LiteRtLlmEngine?,
        llama: LlamaEngine?,
        prompt: String,
        system: String?,
        spec: WorkerLoadSpec,
        images: List<VisionImage>,
        audio: List<AudioClip>,
        listener: TokenListener,
        permissible: Long,
    ): Boolean {
        lastTurnWarm = false
        if (llama == null) {
            val lite = liteRt ?: throw IllegalStateException("No engine can hear the ${SpeechInTurn.clipNoun(audio.size)}.")
            slots.dropActive()
            return lite.streamWithMedia(prompt, images, audio, listener, system, maxTokens = spec.maxTokens)
        }
        if (oneShot) {
            parkLeaving(sessionId, llama, null, permissible, false)
        } else {
            activateSlot(sessionId, llama, null, permissible, false)
        }
        llama.clearKv()
        slots.clearActiveTurns()
        return llama.generate(
            prompt = EnginePrompt.join(prompt, system),
            maxTokens = spec.maxTokens,
            temperature = spec.temperature,
            topK = spec.topK,
            topP = spec.topP,
            images = images,
            applyChatTemplate = spec.applyChatTemplate,
            maxThoughtTokens = spec.maxThoughtTokens,
            warmSuffix = false,
            listener = listener,
            audio = audio,
        )
    }

    /**
     * STT transcription (Sprint 22 Task 15) on the loaded weights, with thinking off, in a throwaway session.
     * The chat's slot id, turns, media key and parked copies are not touched and nothing is committed, so the
     * chat's next turn is still a warm hit.
     * llama: the context has one sequence (n_seq_max=1), so this is the Sprint 18 in-RAM save/restore: save the
     * whole context state (llama_state_get_data) in RAM, clear the KV, read the clips, transcribe, put the saved
     * state back. Nothing is written to flash. A failed save fails the call before the chat KV is touched; a
     * failed restore clears the KV and the slot's turns, so the next chat turn reads its whole history.
     * LiteRT: a second conversation next to the chat's, closed after the call.
     */
    private fun generateTranscription(
        liteRt: LiteRtLlmEngine?,
        llama: LlamaEngine?,
        prompt: String,
        spec: WorkerLoadSpec,
        audio: List<AudioClip>,
        listener: TokenListener,
    ): Boolean {
        lastTurnWarm = false
        Log.i(
            tag,
            "TEST_STT_THROWAWAY_WORKER engine=${if (llama != null) "llama" else "litert"} clips=${audio.size} " +
                "ms=${audio.sumOf { it.durationMs }} thinking=off chatSlot=${slots.activeId != null} " +
                "chatTurns=${slots.activeTurns.size}",
        )
        if (llama == null) {
            val lite = liteRt ?: throw IllegalStateException("No engine can hear the ${SpeechInTurn.clipNoun(audio.size)}.")
            return lite.transcribe(prompt, audio, listener)
        }
        val kv = object : SpeechInTurn.ThrowawayKv {
            override fun save(): ByteArray? = llama.captureState()?.also {
                Log.i(tag, "TEST_STT_THROWAWAY_LLAMA savedStateBytes=${it.size}")
            }

            override fun clear() = llama.clearKv()

            override fun restore(saved: ByteArray): Boolean = restoreSilent(llama, saved)
        }
        return SpeechInTurn.throwaway(
            kv,
            slots,
            onRestoreFailed = {
                Log.e(tag, "TEST_STT_THROWAWAY_RESTORE_FAILED: chat KV cleared; the next chat turn reads its whole history")
            },
        ) {
            val asrPrompt = SpeechInTurn.transcriptionPrompt(prompt, llama.asrPreset(SpeechInTurn.ASR_LANGUAGE))
            Log.i(tag, "TEST_STT_PROMPT preset=${asrPrompt != prompt} prompt='${asrPrompt.replace("\n", "\\n")}'")
            llama.generate(
                prompt = asrPrompt,
                maxTokens = spec.maxTokens,
                temperature = spec.temperature,
                topK = spec.topK,
                topP = spec.topP,
                applyChatTemplate = spec.applyChatTemplate,
                maxThoughtTokens = 0,
                warmSuffix = false,
                listener = listener,
                audio = audio,
            )
        }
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
                generate(null, llama, engine, prompt, system, spec, emptyList(), listener, null, null, false, false)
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

    private fun warmUserText(
        prompt: String,
        llama: LlamaEngine?,
        clearTurnsOnMiss: Boolean,
        mediaKey: String = "",
    ): String? {
        val decision = slots.decide(prompt, mediaKey)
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
        images: List<VisionImage> = emptyList(),
    ): Boolean {
        var emitted = 0
        val counting = TokenListener { token ->
            emitted++
            listener.onToken(token)
        }
        // A warm suffix reads only text: the images are already in the KV. A full prefill reads them all.
        val firstImages = if (warmUser != null) emptyList() else images
        val ok = generate(liteRt, llama, engine, prompt, system, spec, firstImages, counting, warmUser, sessionKey, false, allowPark)
        if (ok || warmUser == null || llama == null || emitted > 0) return ok
        Log.i(tag, "TEST_RT_04_6_MISS")
        llama.clearKv()
        if (!keepTurns) slots.clearActiveTurns()
        return generate(liteRt, llama, engine, prompt, system, spec, images, listener, null, sessionKey, false, allowPark)
    }

    private fun generate(
        liteRt: LiteRtLlmEngine?,
        llama: LlamaEngine?,
        engine: CompositeInferenceEngine,
        prompt: String,
        system: String?,
        spec: WorkerLoadSpec,
        images: List<VisionImage>,
        listener: TokenListener,
        warmUser: String?,
        sessionKey: String?,
        silent: Boolean,
        allowPark: Boolean,
    ): Boolean = if (liteRt != null && images.isNotEmpty()) {
        liteRt.streamWithImages(prompt, images, listener, system, maxTokens = spec.maxTokens)
    } else if (liteRt != null) {
        liteRt.streamText(
            prompt,
            system,
            listener,
            sessionKey = sessionKey,
            warmUserText = warmUser,
            silent = silent,
            allowPark = allowPark,
            maxTokens = spec.maxTokens,
        )
    } else if (llama != null) {
        val warm = warmUser != null && images.isEmpty()
        lastTurnWarm = warm
        llama.generate(
            prompt = if (warm) warmUser!! else EnginePrompt.join(prompt, system),
            maxTokens = spec.maxTokens,
            temperature = spec.temperature,
            topK = spec.topK,
            topP = spec.topP,
            images = images,
            applyChatTemplate = if (warm) false else spec.applyChatTemplate,
            maxThoughtTokens = spec.maxThoughtTokens,
            thoughtContextReserve = spec.thoughtContextReserve,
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
