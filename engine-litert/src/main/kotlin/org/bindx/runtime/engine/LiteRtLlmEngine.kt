package org.bindx.runtime.engine

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.ToolProvider
import com.google.ai.edge.litertlm.tool
import com.google.ai.edge.litertlm.EngineConfig as LiteRtEngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException as JvmCancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.runBlocking
import org.bindx.runtime.common.ThoughtChannelEncoder
import org.bindx.runtime.common.frame.RgbaFrame
import org.bindx.runtime.common.UriUtils

/**
 * LiteRT-LM hardware-accelerated inference engine for .litertlm model bundles.
 * Cascade order is NPU, GPU, then CPU. A thrown NPU or GPU delegate stops the
 * cascade so this turn does not load CPU. A skipped tier still continues.
 */
internal object LiteRtVisionAccounting {
    /** Milliseconds of a benchmark mark; 0 when absent. */
    fun benchmarkMarkMs(marks: Map<String, Double>, key: String): Long =
        marks[key]?.takeIf { it > 0.0 }?.let { Math.round(it * 1000.0).coerceAtLeast(1L) } ?: 0L

    /** Estimates visual patch tokens across attached frames (`VIS-01.5`). */
    fun estimateVisionTokens(dimensions: List<Pair<Int, Int>>): Int =
        dimensions.sumOf { (w, h) -> RgbaFrame.estimateSoftTokens(w, h) }
}

class LiteRtLlmEngine(
    private val context: Context,
) : InferenceEngine {
    companion object {
        private const val TAG = "LiteRtLlmEngine"

        /** LiteRT-LM BenchmarkInfo mark timed around the audio encoder (runtime/core/session_basic.cc). */
        private const val AUDIO_ENCODE_MARK = "audio_executor"

        /** LiteRT-LM BenchmarkInfo mark timed around the vision encoder. */
        private const val VISION_ENCODE_MARK = "vision_executor"

        init {
            try {
                System.loadLibrary("litertlm_jni")
                Log.d(TAG, "liblitertlm_jni.so loaded successfully.")
            } catch (t: Throwable) {
                Log.w(TAG, "Could not explicitly preload litertlm_jni: ${t.message}")
            }
            try {
                val nativeDir = System.getProperty("java.library.path") ?: ""
                Log.d(TAG, "LiteRtLlmEngine initialized with native library path: $nativeDir")
            } catch (t: Throwable) {
                Log.w(TAG, "Could not inspect native library path: ${t.message}")
            }
        }
    }

    private var activeEngine: Engine? = null
    private var activeConversation: Conversation? = null
    private var activeSessionKey: String? = null
    private val parkedConversations = LinkedHashMap<String, Conversation>()
    private var loadedModelPath: String? = null

    /** The loaded engine was built with a CPU audio backend for the bundle's audio encoder. */
    private var loadedHearsAudio = false
    private var activeBackendName: String = "NPU"
    private var activeConfig: EngineConfig? = null
    private var ownedFd: Int = -1

    /** Live session occupancy. The worker relays this on Lane 1. */
    var contextBeat: ((Int) -> Unit)? = null

    /** Prompt tokens and prefill time, once prompt eval finishes. Null outside a turn. */
    var prefillBeat: ((Int, Long) -> Unit)? = null

    @Volatile
    private var turnCounts: EngineTurnCounts? = null

    /** Conversation whose [residentContextTokens] were measured. A new conversation starts at 0. */
    private var countedConversation: Conversation? = null
    private var residentContextTokens = 0

    /** Counts from the turn that just finished, or null when benchmark info was unavailable. */
    fun takeTurnCounts(): EngineTurnCounts? = turnCounts

    fun isAvailable(): Boolean = true

    fun getActiveBackendName(): String = activeBackendName

    fun updateConfig(config: EngineConfig) {
        val old = activeConfig
        activeConfig = config
        // If sampling, temperature, or thought budget changed while a conversation is open,
        // drop sessions so the next turn opens a fresh conversation with the updated ConversationConfig.
        if (old != null && (
                old.temperature != config.temperature ||
                    old.topP != config.topP ||
                    old.topK != config.topK ||
                    old.maxThoughtTokens != config.maxThoughtTokens
                )
        ) {
            Log.i(TAG, "Tuning parameters changed (thoughtBudget ${old.maxThoughtTokens}->${config.maxThoughtTokens}, temp ${old.temperature}->${config.temperature}); dropping warm LiteRT sessions")
            dropSessions()
        }
    }

    override fun loadModel(
        fd: Int,
        fileSize: Long,
        params: EngineConfig,
    ): Boolean {
        unload()
        ownedFd = fd
        activeConfig = params

        val modelPath = resolveModelPath(fd, params)
        if (modelPath.isNullOrBlank() || (!modelPath.startsWith("fd:") && !isReadableFile(File(modelPath)))) {
            val err = "LiteRtLlmEngine: Model file not accessible at path: $modelPath (fd=$fd, uri=${params.modelUri})"
            Log.e(TAG, err)
            throw InferenceException(err)
        }

        val isFlagshipSnapdragon = HardwareAssetMatrix.isSnapdragonFlagship()
        val pref = params.accelerationPreference
        Log.i(TAG, "Attempting to load .litertlm model from '$modelPath' (pref=$pref, isFlagshipSnapdragon=$isFlagshipSnapdragon)")

        val maxTokens = params.contextLength.takeIf { it > 0 }
        val litertCacheDir = java.io.File(context.cacheDir, "litert_cache").apply { mkdirs() }
        val cacheDir = litertCacheDir.absolutePath
        val canAccel = canAffordAcceleratorLoad(fileSize)
        // The Gemma audio encoder runs on the CPU only. A bundle without one gets no audio backend,
        // so it is never built (and a speech-in turn on it fails in streamWithMedia).
        val hearsAudio = hasAudioEncoder(modelPath)
        val audioBackend: Backend? = if (hearsAudio) Backend.CPU() else null
        val seesVision = hasVisionEncoder(modelPath)
        if (!canAccel) {
            Log.w(TAG, "Skipping GPU/NPU for this load: MemoryInfo.lowMemory=true.")
        }
        fun resolveVisionBackend(defaultBackend: Backend): Backend? =
            if (!seesVision) {
                null
            } else {
                when (params.visionAccelerationPreference) {
                    AccelerationPreference.CPU_ONLY -> Backend.CPU(if (params.threadCount > 0) params.threadCount else null)
                    AccelerationPreference.PREFER_GPU -> if (canAccel) Backend.GPU() else defaultBackend
                    AccelerationPreference.PREFER_NPU ->
                        if (canAccel && isFlagshipSnapdragon) Backend.NPU(context.applicationInfo.nativeLibraryDir) else defaultBackend
                    AccelerationPreference.AUTO -> defaultBackend
                }
            }

        /**
         * Attempt one LiteRT backend. On any failure, close the local Engine.
         * Only publish to activeEngine/activeConversation after full success.
         */
        @OptIn(ExperimentalApi::class)
        fun tryBackend(
            label: String,
            backendName: String,
            buildEngine: () -> Engine,
        ): Boolean {
            var engine: Engine? = null
            return try {
                ExperimentalFlags.enableBenchmark = true
                Log.i(TAG, "Attempting LiteRT-LM with $label...")
                engine = buildEngine()
                engine!!.initialize()
                val conversation = createConversationWithConfig(engine!!, params, system = null)
                activeEngine = engine
                activeConversation = conversation
                loadedModelPath = modelPath
                loadedHearsAudio = hearsAudio
                activeBackendName = backendName
                engine = null // ownership transferred to activeEngine
                Log.i(TAG, "Successfully loaded model '$modelPath' onto $backendName!")
                true
            } catch (t: Throwable) {
                Log.w(TAG, "$label failed (${t.message}). Closed that engine.", t)
                try {
                    engine?.close()
                } catch (closeEx: Exception) {
                    Log.w(TAG, "Error closing failed LiteRT engine ($label): ${closeEx.message}")
                }
                val msg = t.message.orEmpty()
                if (msg.contains("PERMISSION_DENIED", ignoreCase = true) ||
                    msg.contains("Permission denied", ignoreCase = true)
                ) {
                    throw InferenceException("LiteRT model file is not readable at '$modelPath': $msg", t)
                }
                false
            }
        }

        fun tryGpu(): AcceleratorStep {
            if (!canAccel) {
                Log.w(TAG, "Backend.GPU skipped: MemoryInfo.lowMemory=true.")
                return AcceleratorStep.SKIPPED
            }
            val ok = tryBackend(
                label = "Backend.GPU() (Adreno OpenCL/MLDrift)",
                backendName = "Qualcomm Adreno GPU",
            ) {
                val gpu = Backend.GPU()
                Engine(
                    LiteRtEngineConfig(
                        modelPath = modelPath,
                        backend = gpu,
                        visionBackend = resolveVisionBackend(gpu),
                        audioBackend = audioBackend,
                        maxNumTokens = maxTokens,
                        cacheDir = cacheDir,
                    ),
                )
            }
            return if (ok) AcceleratorStep.SUCCESS else AcceleratorStep.FAULT
        }

        fun tryNpu(): AcceleratorStep {
            if (!canAccel) {
                Log.w(TAG, "Backend.NPU skipped: MemoryInfo.lowMemory=true.")
                return AcceleratorStep.SKIPPED
            }
            if (!isFlagshipSnapdragon) {
                Log.w(TAG, "Backend.NPU skipped: device is not a Qualcomm flagship SoC.")
                return AcceleratorStep.SKIPPED
            }
            val nativeLibDir = context.applicationInfo.nativeLibraryDir
            val ok = tryBackend(
                label = "Backend.NPU('$nativeLibDir')",
                backendName = "Qualcomm Hexagon NPU",
            ) {
                val npu = Backend.NPU(nativeLibDir)
                Engine(
                    LiteRtEngineConfig(
                        modelPath = modelPath,
                        backend = npu,
                        visionBackend = resolveVisionBackend(npu),
                        audioBackend = audioBackend,
                        maxNumTokens = maxTokens,
                        cacheDir = cacheDir,
                    ),
                )
            }
            return if (ok) AcceleratorStep.SUCCESS else AcceleratorStep.FAULT
        }

        fun tryCpu(): AcceleratorStep {
            val ok = tryBackend(
                label = "Backend.CPU()",
                backendName = "CPU",
            ) {
                val cpu = Backend.CPU(if (params.threadCount > 0) params.threadCount else null)
                Engine(
                    LiteRtEngineConfig(
                        modelPath = modelPath,
                        backend = cpu,
                        visionBackend = resolveVisionBackend(cpu),
                        audioBackend = audioBackend,
                        maxNumTokens = maxTokens,
                        cacheDir = cacheDir,
                    ),
                )
            }
            return if (ok) AcceleratorStep.SUCCESS else AcceleratorStep.FAULT
        }

        val hasAuxNpu = pref == AccelerationPreference.AUTO && hasTfLiteAux(modelPath)
        Log.i(TAG, "TEST_GEMMA_AUDIO_BACKEND hearsAudio=$hearsAudio audioBackend=${if (hearsAudio) "CPU" else "none"}")
        Log.i(
            TAG,
            "LiteRT cascade pref=$pref hasTfLiteAux=$hasAuxNpu isFlagshipSnapdragon=$isFlagshipSnapdragon",
        )
        val winner = try {
            AcceleratorCascade.run(
                AcceleratorCascade.order(pref, isFlagshipSnapdragon, hasAuxNpu),
            ) { tier ->
                when (tier) {
                    AcceleratorTier.NPU -> tryNpu()
                    AcceleratorTier.GPU -> tryGpu()
                    AcceleratorTier.CPU -> tryCpu()
                }
            }
        } catch (fault: HardwareDelegateFault) {
            Log.e(TAG, "HARDWARE_DELEGATE_FAULT tier=${fault.tier} ${fault.message}")
            throw fault
        }
        if (winner != null) return true

        val err = "LiteRtLlmEngine failed to load model '$modelPath' across attempted tiers for preference $pref."
        Log.e(TAG, err)
        throw InferenceException(err)
    }

    fun hasWarmConversation(sessionKey: String): Boolean =
        (activeSessionKey == sessionKey && activeConversation != null) ||
            parkedConversations.containsKey(sessionKey)

    /**
     * Lane 3 images are sent as JPEG beside the text, all in one user message, in the order given.
     * The vision encoder is the one already inside the `.litertlm`; there is no separate projector
     * file. [images] must not be empty.
     */
    fun streamWithImages(
        prompt: String,
        images: List<VisionImage>,
        callback: TokenListener,
        system: String? = null,
        sessionKey: String? = null,
        warmUserText: String? = null,
        allowPark: Boolean = false,
        maxTokens: Int = 0,
    ): Boolean {
        require(images.isNotEmpty()) { "streamWithImages needs at least one image" }
        val jpegs = jpegsOf(images)
        pendingTurnImageCount = images.size
        pendingTurnImageTokens = LiteRtVisionAccounting.estimateVisionTokens(images.map { it.width to it.height })
        Log.i(TAG, "TEST_LITERT_IMAGE_COUNT ${jpegs.size}")
        return stream(
            prompt,
            jpegs,
            callback,
            system,
            sessionKey = sessionKey,
            warmUserText = warmUserText,
            allowPark = allowPark,
            maxTokens = maxTokens,
        )
    }

    /** True when the loaded bundle has an audio encoder and the engine was built with an audio backend. */
    val hearsAudio: Boolean get() = activeEngine != null && loadedHearsAudio

    /**
     * A speech-in turn: every image (JPEG) and every clip (as a 16 kHz mono PCM16 WAV in
     * `Content.AudioBytes`) in one user message, images first, then the clips in recorded order, then the
     * text. Fails when the loaded bundle has no audio encoder. [audio] must not be empty.
     */
    fun streamWithMedia(
        prompt: String,
        images: List<VisionImage>,
        audio: List<AudioClip>,
        callback: TokenListener,
        system: String? = null,
        maxTokens: Int = 0,
    ): Boolean {
        require(audio.isNotEmpty()) { "streamWithMedia needs at least one audio clip" }
        if (!hearsAudio) {
            throw InferenceException("This LiteRT model has no audio encoder, so it cannot hear the attached audio.")
        }
        val jpegs = jpegsOf(images)
        val wavs = audio.map { it.toWav() }
        pendingTurnImageCount = images.size
        pendingTurnImageTokens = LiteRtVisionAccounting.estimateVisionTokens(images.map { it.width to it.height })
        Log.i(
            TAG,
            "TEST_GEMMA_SPEECH_IN_LITERT clips=${wavs.size} ms=${audio.sumOf { it.durationMs }} " +
                "wavBytes=${wavs.sumOf { it.size }} images=${jpegs.size}",
        )
        return stream(prompt, jpegs, callback, system, audioWav = wavs, maxTokens = maxTokens)
    }

    /**
     * STT transcription (Sprint 22 Task 15): the clips through a second conversation on the loaded weights, with
     * thinking off. The chat's active and parked conversations stay open and untouched, and the second one is
     * closed after the call. If LiteRT will not open it next to the chat's, the call fails: the chat conversation
     * is never closed to make room (that would be TEST_STT_THROWAWAY_EVICTS_CHAT, which this does not do).
     */
    fun transcribe(
        prompt: String,
        audio: List<AudioClip>,
        callback: TokenListener,
        system: String? = null,
    ): Boolean {
        require(audio.isNotEmpty()) { "transcribe needs at least one audio clip" }
        if (!hearsAudio) {
            throw InferenceException("This LiteRT model has no audio encoder, so it cannot hear the attached audio.")
        }
        val engine = activeEngine ?: throw InferenceException("LiteRtLlmEngine is not ready: activeEngine is null.")
        val config = (activeConfig ?: EngineConfig()).copy(maxThoughtTokens = 0, temperature = 0f)
        val wavs = audio.map { it.toWav() }
        val chatOpen = activeConversation != null
        Log.i(
            TAG,
            "TEST_STT_THROWAWAY_LITERT clips=${wavs.size} ms=${audio.sumOf { it.durationMs }} thinking=off " +
                "chatConversationOpen=$chatOpen parked=${parkedConversations.size}",
        )
        val throwaway = try {
            createConversationWithConfig(engine, config, system, topKOverride = 1)
        } catch (t: Throwable) {
            Log.e(
                TAG,
                "TEST_STT_THROWAWAY_NO_SECOND_SESSION chatConversationOpen=$chatOpen: ${t.message}. " +
                    "The chat conversation was left open; the transcription did not run.",
            )
            throw InferenceException(
                "LiteRT could not open a transcription session next to the chat session: ${t.message}",
                t,
            )
        }
        return try {
            collectFromConversation(throwaway, prompt, emptyList(), callback, wavs)
        } finally {
            closeConversation(throwaway)
            Log.i(TAG, "TEST_STT_THROWAWAY_LITERT_CLOSED chatConversationOpen=${activeConversation != null}")
        }
    }

    private fun jpegsOf(images: List<VisionImage>): List<ByteArray> = images.map { image ->
        val rgba = image.pixels
        val isJpeg = isJpegBuffer(rgba)
        val jpeg = if (isJpeg) {
            val bytes = ByteArray(rgba.remaining())
            val dup = rgba.duplicate()
            dup.get(bytes)
            bytes
        } else {
            encodeJpeg(rgba, image.width, image.height)
        }
        Log.i(TAG, "TEST_LITERT_IMAGE_BYTES ${image.width}x${image.height} jpeg=${jpeg.size} directJpeg=$isJpeg")
        jpeg
    }

    private fun isJpegBuffer(buf: ByteBuffer): Boolean {
        if (buf.remaining() < 3) return false
        val dup = buf.duplicate()
        val b0 = dup.get().toInt() and 0xFF
        val b1 = dup.get().toInt() and 0xFF
        val b2 = dup.get().toInt() and 0xFF
        return b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF
    }

    fun streamText(
        prompt: String,
        system: String?,
        callback: TokenListener,
        sessionKey: String? = null,
        warmUserText: String? = null,
        silent: Boolean = false,
        allowPark: Boolean = false,
        maxTokens: Int = 0,
    ): Boolean = stream(prompt, emptyList(), callback, system, sessionKey, warmUserText, silent, allowPark, maxTokens = maxTokens)

    /**
     * One tool round. Schemas are registered with automatic execution off, so a call comes back
     * for Spoke to run. The transcript is the whole history, so this turn opens a new conversation.
     */
    fun streamStructured(
        messagesJson: String,
        toolsJson: String?,
        system: String?,
        callback: TokenListener,
        maxTokens: Int = 0,
        images: List<VisionImage> = emptyList(),
    ): Boolean {
        val engine = activeEngine ?: throw InferenceException("LiteRtLlmEngine is not ready: activeEngine is null.")
        val config = activeConfig ?: EngineConfig()
        val imagesJpeg = if (images.isNotEmpty()) jpegsOf(images) else emptyList()
        pendingTurnImageCount = imagesJpeg.size
        pendingTurnImageTokens = if (images.isNotEmpty()) {
            LiteRtVisionAccounting.estimateVisionTokens(images.map { it.width to it.height })
        } else {
            0
        }
        val plan = try {
            LiteRtTranscript.plan(messagesJson, toolsJson, system)
        } catch (t: Throwable) {
            throw InferenceException("LiteRT could not read the tool transcript: ${t.message}", t)
        }
        dropSessions()
        val providers = plan.toolSpecs.map { schemaTool(it.descriptionJson) }
        val baseHistory = plan.history.map { toLitertMessage(it) }
        val (history, outgoing) = if (imagesJpeg.isEmpty()) {
            baseHistory to toLitertMessage(plan.outgoing)
        } else {
            val imageContents = imagesJpeg.map { Content.ImageBytes(it) }
            when (val out = plan.outgoing) {
                is LiteRtTranscript.Turn.User -> {
                    val msg = Message.user(Contents.of(imageContents + Content.Text(out.text.ifBlank { " " })))
                    baseHistory to msg
                }
                is LiteRtTranscript.Turn.Tool -> {
                    val msg = Message.user(
                        Contents.of(imageContents + Content.Text("Inspect the zoomed image region(s) above and answer or continue.")),
                    )
                    (baseHistory + toLitertMessage(out)) to msg
                }
                else -> baseHistory to toLitertMessage(out)
            }
        }
        fun open(topKOverride: Int?) = createConversationWithConfig(
            engine,
            config,
            plan.system,
            topKOverride = topKOverride,
            maxTokens = maxTokens,
            initialMessages = history,
            tools = providers,
        )
        val conversation = open(null)
        activeConversation = conversation
        Log.i(TAG, "TEST_LITERT_TOOLS specs=${providers.size} history=${history.size}")
        return try {
            collectFromConversation(
                conversation,
                prompt = "",
                imagesJpeg = emptyList(),
                callback = callback,
                maxTokens = maxTokens,
                outgoing = outgoing,
            )
        } catch (e: Exception) {
            if (e is CancellationException || e is JvmCancellationException) throw e
            val samplerError = e.message?.contains("OpenCL", ignoreCase = true) == true ||
                e.message?.contains("sampler", ignoreCase = true) == true
            if (!samplerError) {
                throw acceleratorFaultOrInference("LiteRT-LM inference failed: ${e.message}", e)
            }
            Log.w(TAG, "GPU sampler encountered OpenCL error (${e.message}). Falling back to greedy decoding (topK=1)...")
            try {
                val greedy = open(1)
                closeConversation(conversation)
                activeConversation = greedy
                collectFromConversation(
                    greedy,
                    prompt = "",
                    imagesJpeg = emptyList(),
                    callback = callback,
                    maxTokens = maxTokens,
                    outgoing = outgoing,
                )
            } catch (fallback: Exception) {
                if (fallback is CancellationException || fallback is JvmCancellationException) throw fallback
                throw acceleratorFaultOrInference(
                    "LiteRT-LM stream failed on both custom and greedy sampler: ${fallback.message}",
                    fallback,
                )
            }
        }
    }

    private fun schemaTool(descriptionJson: String): ToolProvider = tool(
        object : OpenApiTool {
            override fun getToolDescriptionJsonString(): String = descriptionJson

            override fun execute(paramsJsonString: String): String = """{"error":"Spoke runs this tool."}"""
        },
    )

    private fun toLitertMessage(turn: LiteRtTranscript.Turn): Message = when (turn) {
        is LiteRtTranscript.Turn.User -> Message.user(turn.text.ifBlank { " " })
        is LiteRtTranscript.Turn.Model -> {
            val calls = turn.calls.map { ToolCall(it.name, it.arguments) }
            if (turn.text.isBlank()) {
                Message.model(toolCalls = calls)
            } else {
                Message.model(Contents.of(turn.text), toolCalls = calls)
            }
        }
        is LiteRtTranscript.Turn.Tool -> Message.tool(
            Contents.of(Content.ToolResponse(turn.name, turn.result)),
        )
    }

    /** Drop parked text sessions. The loaded weights stay. */
    fun dropSessions() {
        parkedConversations.values.forEach { closeConversation(it) }
        parkedConversations.clear()
        activeSessionKey = null
        val current = activeConversation
        activeConversation = null
        if (current != null) closeConversation(current)
    }

    override fun streamInference(
        prompt: String,
        callback: TokenListener,
    ) {
        stream(prompt, emptyList(), callback, null)
    }

    private fun stream(
        prompt: String,
        imagesJpeg: List<ByteArray>,
        callback: TokenListener,
        system: String?,
        sessionKey: String? = null,
        warmUserText: String? = null,
        silent: Boolean = false,
        allowPark: Boolean = false,
        audioWav: List<ByteArray> = emptyList(),
        maxTokens: Int = 0,
    ): Boolean {
        val engine = activeEngine ?: throw InferenceException("LiteRtLlmEngine is not ready: activeEngine is null.")
        val config = activeConfig ?: EngineConfig()
        if (imagesJpeg.isEmpty()) {
            pendingTurnImageCount = 0
            pendingTurnImageTokens = 0
        }
        if (audioWav.isNotEmpty()) {
            // Speech-in reads the clips through their own conversation, like images, and keeps no warm session.
            dropSessions()
            val flatPlan = LiteRtTranscript.planFlatPrompt(prompt, system)
            val historyMessages = flatPlan.history.map { toLitertMessage(it) }
            val outgoingText = (flatPlan.outgoing as? LiteRtTranscript.Turn.User)?.text ?: prompt
            val conversation = openStatelessConversation(
                engine,
                config,
                flatPlan.system,
                maxTokens = maxTokens,
                initialMessages = historyMessages,
            )
            return runTurn(
                engine,
                config,
                flatPlan.system,
                conversation,
                outgoingText,
                imagesJpeg,
                callback,
                audioWav,
                maxTokens = maxTokens,
                initialMessages = historyMessages,
            )
        }
        if (imagesJpeg.isEmpty() && silent) {
            val throwaway = createConversationWithConfig(engine, config, system)
            return try {
                collectFromConversation(throwaway, prompt, imagesJpeg, callback, maxTokens = maxTokens)
            } finally {
                closeConversation(throwaway)
            }
        }
        if (warmUserText != null && sessionKey != null) {
            val warm = conversationFor(sessionKey, allowPark)
            if (warm != null) {
                Log.i(
                    TAG,
                    if (imagesJpeg.isEmpty()) "TEST_RT_04_6_WARM" else "TEST_VIS_04_LITERT_WARM_APPEND images=${imagesJpeg.size}",
                )
                return collectFromConversation(warm, warmUserText, imagesJpeg, callback, maxTokens = maxTokens)
            }
        }
        parkCurrent(allowPark)
        val flatPlan = LiteRtTranscript.planFlatPrompt(prompt, system)
        val historyMessages = flatPlan.history.map { toLitertMessage(it) }
        val outgoingText = (flatPlan.outgoing as? LiteRtTranscript.Turn.User)?.text ?: prompt
        val conversation = openStatelessConversation(
            engine,
            config,
            flatPlan.system,
            maxTokens = maxTokens,
            initialMessages = historyMessages,
        )
        activeSessionKey = sessionKey
        Log.i(TAG, "TEST_RT_04_6_PREFILL")
        return runTurn(
            engine,
            config,
            flatPlan.system,
            conversation,
            outgoingText,
            imagesJpeg,
            callback,
            maxTokens = maxTokens,
            initialMessages = historyMessages,
        )
    }

    private fun runTurn(
        engine: Engine,
        config: EngineConfig,
        system: String?,
        conversation: Conversation,
        prompt: String,
        imagesJpeg: List<ByteArray>,
        callback: TokenListener,
        audioWav: List<ByteArray> = emptyList(),
        maxTokens: Int = 0,
        initialMessages: List<Message> = emptyList(),
    ): Boolean = try {
        collectFromConversation(conversation, prompt, imagesJpeg, callback, audioWav, maxTokens = maxTokens)
    } catch (e: Exception) {
        if (e is CancellationException || e is JvmCancellationException) {
            throw e
        }
        val isSamplerOrOpenClError =
            e.message?.contains("OpenCL", ignoreCase = true) == true ||
                e.message?.contains("sampler", ignoreCase = true) == true
        if (isSamplerOrOpenClError) {
            Log.w(TAG, "GPU sampler encountered OpenCL error (${e.message}). Falling back to greedy decoding (topK=1)...")
            try {
                val greedyConv = createConversationWithConfig(
                    engine,
                    config,
                    system,
                    topKOverride = 1,
                    maxTokens = maxTokens,
                    initialMessages = initialMessages,
                )
                try {
                    activeConversation?.close()
                } catch (closeEx: Exception) {
                    Log.w(TAG, "Error closing previous conversation before fallback: ${closeEx.message}")
                }
                activeConversation = greedyConv
                activeSessionKey = null
                collectFromConversation(greedyConv, prompt, imagesJpeg, callback, audioWav, maxTokens = maxTokens)
            } catch (fallbackEx: Exception) {
                if (fallbackEx is CancellationException || fallbackEx is JvmCancellationException) {
                    throw fallbackEx
                }
                Log.e(TAG, "Greedy topK=1 fallback stream failed: ${fallbackEx.message}", fallbackEx)
                throw acceleratorFaultOrInference(
                    "LiteRT-LM stream failed on both custom and greedy sampler: ${fallbackEx.message}",
                    fallbackEx,
                )
            }
        } else {
            Log.e(TAG, "Exception during LiteRT-LM inference: ${e.message}", e)
            throw acceleratorFaultOrInference("LiteRT-LM inference failed: ${e.message}", e)
        }
    }

    private fun collectFromConversation(
        conv: Conversation,
        prompt: String,
        imagesJpeg: List<ByteArray>,
        callback: TokenListener,
        audioWav: List<ByteArray> = emptyList(),
        maxTokens: Int = 0,
        outgoing: Message? = null,
    ): Boolean {
        var shouldContinue = true
        var receivedTokens = 0
        var thoughtTokens = 0
        var answerTokens = 0
        var hitMaxTokens = false
        val requestedThoughtBudget = activeConfig?.maxThoughtTokens ?: -1
        val thoughtCutByMaxTokens = maxTokens > 0 && requestedThoughtBudget > maxTokens
        val allowedAnswerTokens = if (thoughtCutByMaxTokens) {
            512
        } else if (maxTokens > 0) {
            maxTokens
        } else {
            0
        }
        turnCounts = null
        val text = prompt.ifBlank { if (audioWav.isNotEmpty()) "Answer what I said." else "Describe this image." }
        val capturedCalls = ArrayList<LiteRtTranscript.Call>()
        val messages = when {
            outgoing != null -> conv.sendMessageAsync(outgoing)
            imagesJpeg.isEmpty() && audioWav.isEmpty() -> conv.sendMessageAsync(text)
            else -> conv.sendMessageAsync(
                Contents.of(
                    imagesJpeg.map { Content.ImageBytes(it) } +
                        audioWav.map { Content.AudioBytes(it) } +
                        Content.Text(text),
                ),
            )
        }
        val thoughts = ThoughtChannelEncoder()
        val rendered = StringBuilder()
        val started = System.currentTimeMillis()
        var firstPieceMs = -1L
        // getTokenCount takes the executor decode holds for the whole turn, so a
        // poll does not return until generation stops. Count streamed chunks
        // instead. getBenchmarkInfo stays on the prefill thread: on this
        // collector it stalls the callback Flow and trySend drops chunks.
        val live = LiveContextCount(residentBase(conv))
        val prefillWatch = watchPrefill(conv) { tokens -> emitContext(live.onPrefill(tokens)) }
        try {
            runBlocking(Dispatchers.IO) {
                messages.collect { message ->
                    if (shouldContinue) {
                        if (message.toolCalls.isNotEmpty()) {
                            capturedCalls.clear()
                            message.toolCalls.forEach { call ->
                                capturedCalls.add(LiteRtTranscript.Call(call.name, call.arguments))
                            }
                        }
                        val answer =
                            message.contents.contents
                                .filterIsInstance<Content.Text>()
                                .joinToString("") { it.text }
                        val thought = message.channels["thought"]
                        val inThinking = !thought.isNullOrEmpty()
                        val isAnswer = !inThinking && answer.isNotEmpty()
                        if (inThinking) thoughtTokens++
                        if (isAnswer) answerTokens++
                        if (!thought.isNullOrEmpty() || answer.isNotEmpty()) {
                            emitContext(live.onDecodeStep())
                        }
                        val piece = thoughts.onChunk(thought, answer)
                        if (piece.isNotEmpty()) {
                            if (firstPieceMs < 0L) {
                                firstPieceMs = System.currentTimeMillis() - started
                                prefillWatch.noteOutputStarted()
                            }
                            rendered.append(piece)
                            receivedTokens++
                            val keepGoing = callback.onToken(piece)
                            if (!keepGoing) {
                                shouldContinue = false
                                conv.cancelProcess()
                            } else if (isAnswer && allowedAnswerTokens > 0 && answerTokens >= allowedAnswerTokens) {
                                shouldContinue = false
                                hitMaxTokens = true
                                Log.i(TAG, "LiteRT reached max answer tokens ($answerTokens >= $allowedAnswerTokens). Cancelling turn.")
                                conv.cancelProcess()
                            }
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            if (hitMaxTokens) {
                Log.i(TAG, "LiteRT turn ended cleanly at maxTokens ($receivedTokens tokens): ${e.message}")
            } else if (!shouldContinue || e is JvmCancellationException || e is CancellationException) {
                Log.i(TAG, "LiteRT stream cancelled cleanly: ${e.message}")
                throw CancellationException("Generation stopped by user")
            } else {
                throw e
            }
        } finally {
            prefillWatch.close()
        }
        val tail = thoughts.finish()
        if (tail.isNotEmpty()) {
            if (firstPieceMs < 0L) {
                firstPieceMs = System.currentTimeMillis() - started
                prefillWatch.noteOutputStarted()
            }
            rendered.append(tail)
            callback.onToken(tail)
        }
        if (hitMaxTokens) {
            activeSessionKey = null
        }
        val elapsed = System.currentTimeMillis() - started
        Log.i(
            TAG,
            "LiteRT stream pieces=$receivedTokens chars=${rendered.length} " +
                "firstPieceMs=$firstPieceMs elapsedMs=$elapsed hitMaxTokens=$hitMaxTokens " +
                "preview=${rendered.toString().replace("\n", " ").take(180)}",
        )
        val finalHitMaxTokens = hitMaxTokens || thoughtCutByMaxTokens
        val callsJson = LiteRtTranscript.callsJson(capturedCalls)
        recordTurn(conv, finalHitMaxTokens, callsJson)
        turnCounts?.contextTokens?.takeIf { it > 0 }?.let { contextBeat?.invoke(it) }
        return receivedTokens > 0 || callsJson.isNotEmpty()
    }

    private var pendingTurnImageCount: Int = 0
    private var pendingTurnImageTokens: Int = 0

    /** Milliseconds of the "audio_executor" benchmark mark; 0 when the turn encoded no audio. */
    private fun audioEncodeMs(marks: Map<String, Double>): Long =
        LiteRtVisionAccounting.benchmarkMarkMs(marks, AUDIO_ENCODE_MARK)

    /** Milliseconds of the "vision_executor" benchmark mark; 0 when the turn encoded no images. */
    private fun visionEncodeMs(marks: Map<String, Double>): Long =
        LiteRtVisionAccounting.benchmarkMarkMs(marks, VISION_ENCODE_MARK)

    @OptIn(ExperimentalApi::class)
    private fun recordTurn(conv: Conversation, hitMaxTokens: Boolean = false, toolCallsJson: String = "") {
        val imageCount = pendingTurnImageCount
        val imageTokens = pendingTurnImageTokens
        pendingTurnImageCount = 0
        pendingTurnImageTokens = 0
        val reason = when {
            toolCallsJson.isNotBlank() -> EngineTurnCounts.FINISH_TOOL_CALL
            hitMaxTokens -> EngineTurnCounts.FINISH_LENGTH
            else -> EngineTurnCounts.FINISH_STOP
        }
        val info = try {
            conv.getBenchmarkInfo()
        } catch (_: Throwable) {
            null
        }
        val context = try {
            conv.getTokenCount()
        } catch (t: Throwable) {
            Log.w(TAG, "LiteRT getTokenCount failed; context total not published", t)
            0
        }
        if (context > 0) residentContextTokens = context
        if (info == null) {
            val media = if (imageCount > 0 || imageTokens > 0) {
                MediaReadCounts(imageCount = imageCount, imageTokens = imageTokens)
            } else {
                MediaReadCounts.NONE
            }
            turnCounts = EngineTurnCounts(
                promptTokens = imageTokens,
                completionTokens = 0,
                contextTokens = residentContextTokens,
                prefillMs = 0L,
                finishReason = reason,
                media = media,
                toolCallsJson = toolCallsJson,
            )
            Log.i(TAG, "LiteRT counts without benchmarkInfo: context=$residentContextTokens imageTokens=$imageTokens finishReason=$reason")
            return
        }
        val prefillCount = info.lastPrefillTokenCount
        val prefillMs = prefillDurationMs(prefillCount, info.lastPrefillTokensPerSecond)
        // Native encoder times: LiteRT-LM's SessionBasic marks "audio_executor" / "vision_executor".
        val audioEncodeMs = audioEncodeMs(info.markDurationsInSecond)
        val visionEncodeMs = visionEncodeMs(info.markDurationsInSecond)
        val media = if (imageCount > 0 || imageTokens > 0 || visionEncodeMs > 0L || audioEncodeMs > 0L) {
            MediaReadCounts(
                imageCount = imageCount,
                imageTokens = imageTokens,
                encodeMs = visionEncodeMs,
                audioEncodeMs = audioEncodeMs,
            )
        } else {
            MediaReadCounts.NONE
        }
        turnCounts = EngineTurnCounts(
            promptTokens = maxOf(prefillCount, imageTokens),
            completionTokens = info.lastDecodeTokenCount,
            contextTokens = context,
            prefillMs = prefillMs,
            finishReason = reason,
            media = media,
            toolCallsJson = toolCallsJson,
        )
        Log.i(
            TAG,
            "LiteRT counts prompt=$prefillCount prefillMs=$prefillMs " +
                "completion=${info.lastDecodeTokenCount} " +
                "decodeTps=${info.lastDecodeTokensPerSecond} context=$context finishReason=$reason",
        )
    }

    private class PrefillWatch(
        private val thread: Thread,
        private val outputStarted: AtomicBoolean,
        private val stop: AtomicBoolean,
    ) {
        fun noteOutputStarted() {
            outputStarted.set(true)
        }

        fun close() {
            stop.set(true)
            thread.interrupt()
            thread.join(1_000)
        }
    }

    /**
     * LiteRT records the prefill turn before decode starts, but the Kotlin API
     * has no prefill callback. Poll benchmark info off the collector until that
     * turn changes, then stop. A matching previous turn is published once output
     * has started, which is after prefill has been recorded.
     */
    private fun residentBase(conv: Conversation): Int {
        if (countedConversation !== conv) {
            countedConversation = conv
            residentContextTokens = 0
        }
        return residentContextTokens
    }

    private fun emitContext(count: Int?) {
        if (count == null) return
        Log.i(TAG, "LiteRT context contextTokens=$count")
        contextBeat?.invoke(count)
    }

    @OptIn(ExperimentalApi::class)
    private fun watchPrefill(conv: Conversation, onTokens: (Int) -> Unit): PrefillWatch {
        val before = try {
            val info = conv.getBenchmarkInfo()
            info.lastPrefillTokenCount to info.lastPrefillTokensPerSecond
        } catch (_: Throwable) {
            null
        }
        val outputStarted = AtomicBoolean(false)
        val stop = AtomicBoolean(false)
        val thread = Thread {
            while (!stop.get()) {
                // Sample this before the read. A first token means prefill is
                // already recorded, so this read is not the previous turn.
                val sawOutput = outputStarted.get()
                val info = try {
                    conv.getBenchmarkInfo()
                } catch (_: Throwable) {
                    null
                }
                if (stop.get()) return@Thread
                if (info != null && info.lastPrefillTokenCount > 0) {
                    val changed = before == null ||
                        info.lastPrefillTokenCount != before.first ||
                        info.lastPrefillTokensPerSecond != before.second
                    if (changed || sawOutput) {
                        val count = info.lastPrefillTokenCount
                        val prefillMs = prefillDurationMs(count, info.lastPrefillTokensPerSecond)
                        Log.i(TAG, "LiteRT prefill prompt=$count prefillMs=$prefillMs")
                        prefillBeat?.invoke(count, prefillMs)
                        onTokens(count)
                        return@Thread
                    }
                }
                try {
                    Thread.sleep(15)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }
        thread.name = "litert-prefill"
        thread.isDaemon = true
        thread.start()
        return PrefillWatch(thread, outputStarted, stop)
    }

    private fun prefillDurationMs(count: Int, tokensPerSecond: Double): Long {
        if (tokensPerSecond <= 0.0) return 0L
        return ((count.toDouble() / tokensPerSecond) * 1000.0).toLong()
    }

    private fun acceleratorFaultOrInference(message: String, cause: Exception): RuntimeException {
        if (cause is CancellationException || cause is JvmCancellationException) {
            return (cause as? RuntimeException) ?: RuntimeException(cause)
        }
        val tier = when (activeBackendName) {
            "Qualcomm Hexagon NPU" -> AcceleratorTier.NPU
            "Qualcomm Adreno GPU" -> AcceleratorTier.GPU
            else -> null
        }
        if (tier == null) return InferenceException(message, cause)
        Log.e(TAG, "HARDWARE_DELEGATE_FAULT tier=$tier $message", cause)
        return HardwareDelegateFault(tier, message, cause)
    }

    private fun encodeJpeg(
        rgba: ByteBuffer,
        width: Int,
        height: Int,
    ): ByteArray {
        if (width <= 0 || height <= 0) {
            throw InferenceException("Image size must be positive")
        }
        val pixels = width * height
        val src = rgba.duplicate()
        if (src.remaining() < pixels * 4) {
            throw InferenceException("RGBA byte count ${src.remaining()} is short for ${width}x$height")
        }
        val argb = IntArray(pixels)
        var i = 0
        while (i < pixels) {
            val r = src.get().toInt() and 0xFF
            val g = src.get().toInt() and 0xFF
            val b = src.get().toInt() and 0xFF
            src.get()
            argb[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            i++
        }
        val bitmap = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
        return try {
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) {
                throw InferenceException("JPEG encode failed")
            }
            out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun conversationFor(sessionKey: String, allowPark: Boolean): Conversation? {
        if (sessionKey == activeSessionKey && activeConversation != null) return activeConversation
        val resumed = parkedConversations.remove(sessionKey) ?: return null
        parkCurrent(allowPark)
        activeConversation = resumed
        activeSessionKey = sessionKey
        return resumed
    }

    private fun parkCurrent(allowPark: Boolean) {
        val previous = activeConversation ?: return
        val key = activeSessionKey
        activeConversation = null
        activeSessionKey = null
        if (allowPark && !key.isNullOrBlank()) {
            val displaced = parkedConversations.put(key, previous)
            if (displaced != null && displaced !== previous) closeConversation(displaced)
            while (parkedConversations.size > 1) {
                val eldest = parkedConversations.entries.first()
                parkedConversations.remove(eldest.key)
                closeConversation(eldest.value)
            }
        } else {
            closeConversation(previous)
        }
    }

    private fun closeConversation(conv: Conversation) {
        try {
            conv.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing LiteRT conversation: ${e.message}")
        }
    }

    private fun openStatelessConversation(
        engine: Engine,
        config: EngineConfig,
        system: String?,
        maxTokens: Int = 0,
        initialMessages: List<Message> = emptyList(),
    ): Conversation {
        val fresh = createConversationWithConfig(
            engine,
            config,
            system,
            maxTokens = maxTokens,
            initialMessages = initialMessages,
        )
        val previous = activeConversation
        activeConversation = fresh
        if (previous != null && previous !== fresh) {
            try {
                previous.close()
            } catch (e: Exception) {
                Log.w(TAG, "Error closing previous LiteRT conversation: ${e.message}")
            }
        }
        Log.i(TAG, "LiteRT conversation opened for this turn only")
        return fresh
    }

    private fun createConversationWithConfig(
        engine: Engine,
        params: EngineConfig,
        system: String?,
        topKOverride: Int? = null,
        maxTokens: Int = 0,
        initialMessages: List<Message> = emptyList(),
        tools: List<ToolProvider> = emptyList(),
    ): Conversation {
        val topK = topKOverride ?: if (params.topK > 0) params.topK else 40
        val sampler =
            com.google.ai.edge.litertlm.SamplerConfig(
                topK,
                params.topP.toDouble(),
                params.temperature.toDouble(),
                0,
            )
        val instruction = system?.trim()?.takeIf { it.isNotEmpty() }?.let { Contents.of(it) }
        val enableThinking = params.maxThoughtTokens != 0
        val requestedBudget = if (params.maxThoughtTokens > 0) params.maxThoughtTokens else -1
        val thinkingBudget = if (enableThinking && maxTokens > 0 && requestedBudget > maxTokens) {
            maxTokens
        } else {
            requestedBudget
        }
        val structured = tools.isNotEmpty() || initialMessages.isNotEmpty()
        fun conversationConfig(withThinking: Boolean, withSampler: Boolean) =
            com.google.ai.edge.litertlm.ConversationConfig(
                systemInstruction = instruction,
                initialMessages = initialMessages,
                tools = tools,
                samplerConfig = if (withSampler) sampler else null,
                automaticToolCalling = tools.isEmpty(),
                thinkingConfig = if (withThinking) {
                    com.google.ai.edge.litertlm.ThinkingConfig(
                        enableThinking = enableThinking,
                        thinkingTokenBudget = thinkingBudget,
                    )
                } else {
                    null
                },
            )
        return try {
            engine.createConversation(conversationConfig(withThinking = true, withSampler = true))
        } catch (t: Throwable) {
            if (!enableThinking) {
                // Without ThinkingConfig the model would think: thinking off is not dropped silently.
                throw InferenceException("LiteRT refused a conversation with thinking off: ${t.message}", t)
            }
            Log.w(TAG, "createConversation with thinking failed (${t.message}). Retrying without it.", t)
            try {
                engine.createConversation(conversationConfig(withThinking = false, withSampler = true))
            } catch (fallback: Throwable) {
                if (structured) {
                    if (tools.isEmpty() && initialMessages.isNotEmpty()) {
                        Log.w(TAG, "createConversation with SamplerConfig failed (${fallback.message}). Retrying without sampler.")
                        engine.createConversation(conversationConfig(withThinking = false, withSampler = false))
                    } else {
                        throw InferenceException("LiteRT refused a tool conversation: ${fallback.message}", fallback)
                    }
                } else {
                    Log.w(TAG, "createConversation with SamplerConfig failed (${fallback.message}). Using default conversation.", fallback)
                    engine.createConversation()
                }
            }
        }
    }

    override fun unload() {
        dropSessions()

        try {
            activeEngine?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing LiteRT engine", e)
        } finally {
            activeEngine = null
            loadedModelPath = null
            loadedHearsAudio = false
            activeConfig = null
            if (ownedFd >= 0) {
                runCatching { android.os.ParcelFileDescriptor.adoptFd(ownedFd).close() }
                ownedFd = -1
            }
        }
    }

    override fun isReady(): Boolean = activeEngine != null && activeConversation != null

    /**
     * GPU/NPU is attempted unless Android reports low memory.
     * Weight-file size does not skip the accelerator. A thrown GPU or NPU
     * attempt closes that Engine and fails the turn. CPU is not loaded in
     * that same process. A low-memory skip still continues to the next tier.
     */
    private fun canAffordAcceleratorLoad(modelSizeBytes: Long): Boolean {
        return try {
            val am =
                context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                    ?: return true
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val margin = LiteRtAccelAffordance.getMarginBytes(context)
            val ok = LiteRtAccelAffordance.allowed(info.lowMemory, info.availMem, modelSizeBytes, margin)
            Log.i(
                TAG,
                "Accelerator affordance: availMem=${info.availMem} lowMemory=${info.lowMemory} " +
                    "marginMb=${margin / (1024 * 1024)} modelSize=$modelSizeBytes -> " +
                    if (ok) "attempt" else "skip",
            )
            ok
        } catch (t: Throwable) {
            Log.w(TAG, "canAffordAcceleratorLoad failed (${t.message}); allowing accelerator attempt")
            true
        }
    }

    private fun isReadableFile(file: File): Boolean =
        file.exists() && runCatching { file.inputStream().use { true } }.getOrDefault(false)

    private fun resolveModelPath(
        fd: Int,
        params: EngineConfig,
    ): String? {
        // Direct file path if URI is file:// or /
        params.modelUri?.let { rawUri ->
            if (rawUri.startsWith("file://") || rawUri.startsWith("/")) {
                val clean = UriUtils.decodeUri(rawUri.removePrefix("file://"))
                if (isReadableFile(File(clean))) return clean
            }
            // Decoded document URI (e.g. primary:Documents/... or content://.../primary%3A...)
            val decoded = UriUtils.decodeUri(rawUri)
            val relPath = when {
                decoded.startsWith("primary:") -> decoded.removePrefix("primary:").trimStart('/')
                decoded.contains("/primary:") -> decoded.substringAfter("/primary:").trimStart('/')
                decoded.contains("/document/primary%3A") -> decoded.substringAfter("/document/primary%3A").trimStart('/')
                else -> null
            }
            if (relPath != null) {
                val sdcardFile = File("/sdcard", relPath)
                if (isReadableFile(sdcardFile)) return sdcardFile.absolutePath
            }
        }

        // Canonical real path from open file descriptor (canonicalPath follows /proc/self/fd symlink)
        if (fd >= 0) {
            val procPath = "/proc/self/fd/$fd"
            val procFile = File(procPath)
            if (procFile.exists()) {
                val canonical = runCatching { procFile.canonicalPath }.getOrNull()
                if (canonical != null &&
                    isReadableFile(File(canonical)) &&
                    (canonical.endsWith(".litertlm") || canonical.endsWith(".tflite"))
                ) {
                    return canonical
                }
            }
        }

        // Search well-known directories if path cannot be resolved from FD
        params.modelUri?.let { rawUri ->
            val decoded = UriUtils.decodeUri(rawUri)
            val fileName = decoded.substringAfterLast('/')
            val candidates =
                listOf(
                    File("/sdcard/Documents/LLM Models", fileName),
                    File("/sdcard/Documents/LLM Models/gemma-4-E2B-litertlm", fileName),
                    File("/sdcard/Documents/LLM Models/gemma-4-E4B-litertlm", fileName),
                    File(context.getExternalFilesDir(null), "models/$fileName"),
                    File("/sdcard/Android/data/org.bindx.runtime/files/models", fileName),
                )
            for (c in candidates) {
                if (isReadableFile(c)) return c.absolutePath
            }
        }

        // Zero-copy SAF FD fallback: patched liblitertlm_jni.so accepts "fd:<n>:<name>" via ScopedFile.
        if (fd >= 0) {
            val rawName = params.modelUri?.let { UriUtils.decodeUri(it).substringAfterLast('/') }.orEmpty()
            val safeName = rawName.substringAfterLast(':').replace(Regex("[^A-Za-z0-9._-]"), "_")
                .takeIf { it.endsWith(".litertlm") || it.endsWith(".tflite") }
                ?: "model_$fd.litertlm"
            return "fd:$fd:$safeName"
        }

        return null
    }

    private fun readHeaderString(
        modelPath: String,
        maxBytes: Int = 65536,
    ): String? {
        return try {
            val buffer = ByteArray(maxBytes)
            val read = if (modelPath.startsWith("fd:")) {
                val rawFd = modelPath.removePrefix("fd:").substringBefore(':').toIntOrNull() ?: return null
                if (rawFd < 0) return null
                android.os.ParcelFileDescriptor.fromFd(rawFd).use { pfd ->
                    runCatching { android.system.Os.lseek(pfd.fileDescriptor, 0L, android.system.OsConstants.SEEK_SET) }
                    java.io.FileInputStream(pfd.fileDescriptor).read(buffer)
                }
            } else {
                val file = File(modelPath)
                if (!file.exists()) return null
                file.inputStream().use { it.read(buffer) }
            }
            if (read <= 0) null else String(buffer, 0, read, Charsets.ISO_8859_1).lowercase()
        } catch (_: Throwable) {
            null
        }
    }

    /** True when the `.litertlm` header lists an audio encoder section (`tf_lite_audio_encoder_hw`). */
    private fun hasAudioEncoder(modelPath: String): Boolean =
        readHeaderString(modelPath)?.contains("tf_lite_audio_encoder") == true

    /** True when the `.litertlm` header lists a vision encoder section (`tf_lite_vision_encoder`). */
    private fun hasVisionEncoder(modelPath: String): Boolean =
        readHeaderString(modelPath)?.contains("tf_lite_vision_encoder") == true

    private fun hasTfLiteAux(modelPath: String): Boolean =
        readHeaderString(modelPath)?.contains("tf_lite_aux") == true
}
