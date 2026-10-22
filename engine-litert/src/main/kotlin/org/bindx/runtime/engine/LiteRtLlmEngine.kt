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
import com.google.ai.edge.litertlm.EngineConfig as LiteRtEngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.runBlocking
import org.bindx.runtime.common.ThoughtChannelEncoder
import org.bindx.runtime.common.UriUtils

/**
 * LiteRT-LM hardware-accelerated inference engine for .litertlm model bundles.
 * Cascade order is NPU, GPU, then CPU. A thrown NPU or GPU delegate stops the
 * cascade so this turn does not load CPU. A skipped tier still continues.
 */
class LiteRtLlmEngine(
    private val context: Context,
) : InferenceEngine {
    companion object {
        private const val TAG = "LiteRtLlmEngine"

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
    private var activeBackendName: String = "NPU"
    private var activeConfig: EngineConfig? = null

    /** Live session occupancy. The worker relays this on Lane 1. */
    var contextBeat: ((Int) -> Unit)? = null

    /** Prompt tokens and prefill time, once prompt eval finishes. Null outside a turn. */
    var prefillBeat: ((Int, Long) -> Unit)? = null

    @Volatile
    private var turnCounts: EngineTurnCounts? = null

    /** Counts from the turn that just finished, or null when benchmark info was unavailable. */
    fun takeTurnCounts(): EngineTurnCounts? = turnCounts

    fun isAvailable(): Boolean = true

    fun getActiveBackendName(): String = activeBackendName

    fun updateConfig(config: EngineConfig) {
        activeConfig = config
    }

    override fun loadModel(
        fd: Int,
        fileSize: Long,
        params: EngineConfig,
    ): Boolean {
        unload()
        activeConfig = params

        val modelPath = resolveModelPath(fd, params)
        if (modelPath.isNullOrBlank() || !File(modelPath).exists()) {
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
        if (!canAccel) {
            Log.w(TAG, "Skipping GPU/NPU for this load: MemoryInfo.lowMemory=true.")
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
                        visionBackend = gpu,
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
                        visionBackend = npu,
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
                        visionBackend = cpu,
                        maxNumTokens = maxTokens,
                        cacheDir = cacheDir,
                    ),
                )
            }
            return if (ok) AcceleratorStep.SUCCESS else AcceleratorStep.FAULT
        }

        val hasAuxNpu = pref == AccelerationPreference.AUTO && hasTfLiteAux(modelPath)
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

    /**
     * Lane 3 RGBA is encoded as JPEG and sent beside the text. The vision encoder
     * is the one already inside the `.litertlm`; there is no separate projector file.
     */
    fun streamWithImage(
        prompt: String,
        rgba: ByteBuffer,
        width: Int,
        height: Int,
        callback: TokenListener,
        system: String? = null,
    ): Boolean {
        val isJpeg = isJpegBuffer(rgba)
        val jpeg = if (isJpeg) {
            val bytes = ByteArray(rgba.remaining())
            val dup = rgba.duplicate()
            dup.get(bytes)
            bytes
        } else {
            encodeJpeg(rgba, width, height)
        }
        Log.i(TAG, "TEST_LITERT_IMAGE_BYTES ${width}x$height jpeg=${jpeg.size} directJpeg=$isJpeg")
        return stream(prompt, jpeg, callback, system)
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
    ): Boolean = stream(prompt, null, callback, system, sessionKey, warmUserText, silent, allowPark)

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
        stream(prompt, null, callback, null)
    }

    private fun stream(
        prompt: String,
        imageJpeg: ByteArray?,
        callback: TokenListener,
        system: String?,
        sessionKey: String? = null,
        warmUserText: String? = null,
        silent: Boolean = false,
        allowPark: Boolean = false,
    ): Boolean {
        val engine = activeEngine ?: throw InferenceException("LiteRtLlmEngine is not ready: activeEngine is null.")
        val config = activeConfig ?: EngineConfig()
        if (imageJpeg == null && silent) {
            val throwaway = createConversationWithConfig(engine, config, system)
            return try {
                collectFromConversation(throwaway, prompt, imageJpeg, callback)
            } finally {
                closeConversation(throwaway)
            }
        }
        if (imageJpeg == null && warmUserText != null && sessionKey != null) {
            val warm = conversationFor(sessionKey, allowPark)
            if (warm != null) {
                Log.i(TAG, "TEST_RT_04_6_WARM")
                return collectFromConversation(warm, warmUserText, null, callback)
            }
        }
        if (imageJpeg != null) {
            dropSessions()
        } else {
            parkCurrent(allowPark)
        }
        val conversation = openStatelessConversation(engine, config, system)
        if (imageJpeg == null) {
            activeSessionKey = sessionKey
            Log.i(TAG, "TEST_RT_04_6_PREFILL")
        }
        return runTurn(engine, config, system, conversation, prompt, imageJpeg, callback)
    }

    private fun runTurn(
        engine: Engine,
        config: EngineConfig,
        system: String?,
        conversation: Conversation,
        prompt: String,
        imageJpeg: ByteArray?,
        callback: TokenListener,
    ): Boolean = try {
        collectFromConversation(conversation, prompt, imageJpeg, callback)
    } catch (e: Exception) {
        val isSamplerOrOpenClError =
            e.message?.contains("OpenCL", ignoreCase = true) == true ||
                e.message?.contains("sampler", ignoreCase = true) == true
        if (isSamplerOrOpenClError) {
            Log.w(TAG, "GPU sampler encountered OpenCL error (${e.message}). Falling back to greedy decoding (topK=1)...")
            try {
                val greedyConv = createConversationWithConfig(engine, config, system, topKOverride = 1)
                try {
                    activeConversation?.close()
                } catch (closeEx: Exception) {
                    Log.w(TAG, "Error closing previous conversation before fallback: ${closeEx.message}")
                }
                activeConversation = greedyConv
                activeSessionKey = null
                collectFromConversation(greedyConv, prompt, imageJpeg, callback)
            } catch (fallbackEx: Exception) {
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
        imageJpeg: ByteArray?,
        callback: TokenListener,
    ): Boolean {
        var shouldContinue = true
        var receivedTokens = 0
        turnCounts = null
        val text = prompt.ifBlank { "Describe this image." }
        val messages =
            if (imageJpeg == null) {
                conv.sendMessageAsync(text)
            } else {
                conv.sendMessageAsync(
                    Contents.of(
                        Content.ImageBytes(imageJpeg),
                        Content.Text(text),
                    ),
                )
            }
        val thoughts = ThoughtChannelEncoder()
        val rendered = StringBuilder()
        val started = System.currentTimeMillis()
        var firstPieceMs = -1L
        // The flow starts native prefill when it is collected. Read benchmark
        // info and the token count on side threads: those calls on this
        // collector stall the callback Flow, and trySend then drops chunks.
        val prefillWatch = watchPrefill(conv)
        val contextWatch = watchContext(conv)
        try {
            runBlocking(Dispatchers.IO) {
                messages.collect { message ->
                    if (shouldContinue) {
                        val answer =
                            message.contents.contents
                                .filterIsInstance<Content.Text>()
                                .joinToString("") { it.text }
                        val piece = thoughts.onChunk(message.channels["thought"], answer)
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
                            }
                        }
                    }
                }
            }
            if (shouldContinue) {
                val tail = thoughts.finish()
                if (tail.isNotEmpty()) {
                    if (firstPieceMs < 0L) {
                        firstPieceMs = System.currentTimeMillis() - started
                        prefillWatch.noteOutputStarted()
                    }
                    rendered.append(tail)
                    receivedTokens++
                    callback.onToken(tail)
                }
            }
        } finally {
            prefillWatch.close()
            contextWatch.close()
        }
        val elapsed = System.currentTimeMillis() - started
        Log.i(
            TAG,
            "LiteRT stream pieces=$receivedTokens chars=${rendered.length} " +
                "firstPieceMs=$firstPieceMs elapsedMs=$elapsed " +
                "preview=${rendered.toString().replace("\n", " ").take(180)}",
        )
        recordTurn(conv)
        turnCounts?.contextTokens?.takeIf { it > 0 }?.let { contextBeat?.invoke(it) }
        return receivedTokens > 0
    }

    @OptIn(ExperimentalApi::class)
    private fun recordTurn(conv: Conversation) {
        val info = try {
            conv.getBenchmarkInfo()
        } catch (_: Throwable) {
            null
        } ?: return
        val context = try {
            conv.getTokenCount()
        } catch (_: Throwable) {
            0
        }
        val prefillCount = info.lastPrefillTokenCount
        val prefillMs = prefillDurationMs(prefillCount, info.lastPrefillTokensPerSecond)
        turnCounts = EngineTurnCounts(
            promptTokens = prefillCount,
            completionTokens = info.lastDecodeTokenCount,
            contextTokens = context,
            prefillMs = prefillMs,
        )
        Log.i(
            TAG,
            "LiteRT counts prompt=$prefillCount prefillMs=$prefillMs " +
                "completion=${info.lastDecodeTokenCount} " +
                "decodeTps=${info.lastDecodeTokensPerSecond} context=$context",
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
    @OptIn(ExperimentalApi::class)
    private fun watchPrefill(conv: Conversation): PrefillWatch {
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

    private class ContextWatch(
        private val thread: Thread,
        private val stop: AtomicBoolean,
    ) {
        fun close() {
            stop.set(true)
            thread.interrupt()
            thread.join(1_000)
        }
    }

    /**
     * Session occupancy while the turn is running. getTokenCount stays off the
     * collector. The first count publishes immediately. Later changes publish
     * at least every 150 ms.
     */
    @OptIn(ExperimentalApi::class)
    private fun watchContext(conv: Conversation): ContextWatch {
        val stop = AtomicBoolean(false)
        val beat = ContextTokenBeat()
        val thread = Thread {
            while (!stop.get()) {
                val count = try {
                    conv.getTokenCount()
                } catch (_: Throwable) {
                    0
                }
                if (stop.get()) return@Thread
                if (count > 0) {
                    val publish = beat.observe(count)
                    if (publish != null) {
                        Log.i(TAG, "LiteRT context contextTokens=$publish")
                        contextBeat?.invoke(publish)
                    }
                }
                try {
                    Thread.sleep(40)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }
        thread.name = "litert-context"
        thread.isDaemon = true
        thread.start()
        return ContextWatch(thread, stop)
    }

    private fun prefillDurationMs(count: Int, tokensPerSecond: Double): Long {
        if (tokensPerSecond <= 0.0) return 0L
        return ((count.toDouble() / tokensPerSecond) * 1000.0).toLong()
    }

    private fun acceleratorFaultOrInference(message: String, cause: Exception): RuntimeException {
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
    ): Conversation {
        val fresh = createConversationWithConfig(engine, config, system)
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
        val thinkingBudget = if (params.maxThoughtTokens > 0) params.maxThoughtTokens else -1
        return try {
            engine.createConversation(
                com.google.ai.edge.litertlm.ConversationConfig(
                    systemInstruction = instruction,
                    samplerConfig = sampler,
                    thinkingConfig = com.google.ai.edge.litertlm.ThinkingConfig(
                        enableThinking = enableThinking,
                        thinkingTokenBudget = thinkingBudget,
                    ),
                ),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "createConversation with thinking failed (${t.message}). Retrying without it.", t)
            try {
                engine.createConversation(
                    com.google.ai.edge.litertlm.ConversationConfig(
                        systemInstruction = instruction,
                        samplerConfig = sampler,
                    ),
                )
            } catch (fallback: Throwable) {
                Log.w(TAG, "createConversation with SamplerConfig failed (${fallback.message}). Using default conversation.", fallback)
                engine.createConversation()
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
            activeConfig = null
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

    private fun resolveModelPath(
        fd: Int,
        params: EngineConfig,
    ): String? {
        // Direct file path if URI is file://
        params.modelUri?.let { rawUri ->
            if (rawUri.startsWith("file://") || rawUri.startsWith("/")) {
                val clean = UriUtils.decodeUri(rawUri.removePrefix("file://"))
                if (File(clean).exists()) return clean
            }
        }

        // Canonical zero-copy Linux path for open file descriptor
        if (fd >= 0) {
            val procPath = "/proc/self/fd/$fd"
            val procFile = File(procPath)
            if (procFile.exists()) {
                return procPath
            }
        }

        // Search well-known directories if path cannot be resolved from FD
        params.modelUri?.let { rawUri ->
            val fileName = rawUri.substringAfterLast('/')
            val candidates =
                listOf(
                    File("/sdcard/Documents/LLM Models", fileName),
                    File(context.getExternalFilesDir(null), "models/$fileName"),
                    File("/sdcard/Android/data/org.bindx.runtime/files/models", fileName),
                )
            for (c in candidates) {
                if (c.exists()) return c.absolutePath
            }
        }

        return null
    }

    private fun hasTfLiteAux(modelPath: String): Boolean {
        return try {
            val file = File(modelPath)
            if (!file.exists()) return false
            val buffer = ByteArray(minOf(file.length(), 65536L).toInt())
            file.inputStream().use { it.read(buffer) }
            val headerStr = String(buffer, Charsets.ISO_8859_1).lowercase()
            headerStr.contains("tf_lite_aux")
        } catch (_: Throwable) {
            false
        }
    }
}
