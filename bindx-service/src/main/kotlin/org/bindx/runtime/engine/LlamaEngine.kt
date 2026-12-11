package org.bindx.runtime.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import org.bindx.runtime.storage.Lfm3DepthManifest
import org.bindx.runtime.storage.LiveSpeechIn
import org.bindx.runtime.storage.SafModelLoader
import org.bindx.runtime.storage.SplitShardUris

class LlamaEngine(
    private val context: Context? = null,
) : InferenceEngine {
    companion object {
        /** True when [images] are the frames of one video clip. A mix of video frames and images is refused. */
        fun isVideoTurn(images: List<VisionImage>): Boolean {
            if (images.isEmpty() || images.none { it.videoFrame }) return false
            require(images.all { it.videoFrame }) { "A turn cannot mix video frames and images." }
            return true
        }

        private const val TAG = "LlamaEngine"

        init {
            try {
                System.loadLibrary("bindx_llama")
                Log.i(TAG, "bindx_llama shared library loaded successfully.")
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "bindx_llama library not found; running in host/mock mode.")
            }
        }

        /**
         * "Name (description)" of the GPU device the native llama.cpp build registered
         * (Adreno OpenCL on a phone), or null when there is none. No kernel compile.
         */
        @JvmStatic
        external fun gpuDeviceNameNative(): String?

        @JvmStatic
        external fun npuDeviceNameNative(): String?

        /**
         * 1 when [defaultTemplate] or [toolUseTemplate] can call tools, 0 when it cannot,
         * -1 when the template cannot be parsed or the native library is absent.
         * Empty strings are the chatml default and return 1 without a native call.
         * Does not load weights.
         */
        @JvmStatic
        fun templateCapsSupportsTools(defaultTemplate: String, toolUseTemplate: String): Int {
            if (defaultTemplate.isEmpty() && toolUseTemplate.isEmpty()) return 1
            return try {
                templateCapsSupportsToolsNative(defaultTemplate, toolUseTemplate)
            } catch (_: UnsatisfiedLinkError) {
                -1
            }
        }

        @JvmStatic
        private external fun templateCapsSupportsToolsNative(defaultTemplate: String, toolUseTemplate: String): Int

        /**
         * 1 when [defaultTemplate] supports thinking without immediately closing it,
         * 0 when it does not, -1 when empty, unparseable, or native library is absent.
         * Does not load weights.
         */
        @JvmStatic
        fun templateCapsSupportsThinking(defaultTemplate: String): Int {
            if (defaultTemplate.isEmpty()) return -1
            return try {
                templateCapsSupportsThinkingNative(defaultTemplate)
            } catch (_: UnsatisfiedLinkError) {
                -1
            }
        }

        @JvmStatic
        private external fun templateCapsSupportsThinkingNative(defaultTemplate: String): Int
    }

    /** Why the last [loadModel] returned false, when Kotlin knows. Null otherwise. */
    @Volatile
    var lastLoadError: String? = null
        private set

    /** Set by [prepareSpeechDepth] before each speech-out. Defaults to the mmproj speech graph. */
    private var speechDepth: Lfm3DepthManifest.Choice = Lfm3DepthManifest.gguf()

    private var mockLoaded = false
    private var mockSize = 0L
    private var activeConfig = EngineConfig()
    private var residentProjectorUri: String? = null
    private val contextBeats = ContextTokenBeat()

    /** Live session occupancy. The worker relays this on Lane 1. Null outside a turn. */
    var contextBeat: ((Int) -> Unit)? = null

    /** Prompt tokens and prefill time, once prompt eval finishes. Null outside a turn. */
    var prefillBeat: ((Int, Long) -> Unit)? = null

    @Volatile
    private var turnCounts: EngineTurnCounts? = null

    /** Counts from the turn that just finished, or null when this engine did not publish any. */
    fun takeTurnCounts(): EngineTurnCounts? = turnCounts

    /**
     * Vocabulary size of text that has not been prefilled.
     * -1 when no GGUF is resident or a turn already holds the model lock.
     */
    fun countTokens(text: String): Int {
        if (text.isEmpty()) return 0
        return try {
            nativeCountTokens(text)
        } catch (_: UnsatisfiedLinkError) {
            -1
        }
    }

    private fun resetTurnCounts() {
        turnCounts = null
        pendingToolCalls = ""
        contextBeats.reset()
    }

    /**
     * 1 when the resident GGUF template can call tools, 0 when it cannot,
     * -1 when no template is resident, a turn holds the model, or the native library is absent.
     */
    fun templateSupportsTools(): Int = try {
        templateSupportsToolsNative()
    } catch (_: UnsatisfiedLinkError) {
        -1
    }

    @Volatile
    private var pendingToolCalls: String = ""

    /** Native delivers parsed tool calls before [nativeTurnCounts], on the generate thread. */
    @Suppress("unused")
    private fun nativeToolCalls(json: String?) {
        pendingToolCalls = json.orEmpty()
    }

    @Suppress("unused")
    private fun nativeTurnBeat(contextTokens: Int) {
        val publish = contextBeats.observe(contextTokens) ?: return
        contextBeat?.invoke(publish)
    }

    @Suppress("unused")
    private fun nativeTurnPrefill(promptTokens: Int, prefillMs: Long) {
        // The prompt is read. The next count is where generation starts, so it must not be coalesced away.
        contextBeats.forceNext()
        prefillBeat?.invoke(promptTokens, prefillMs)
    }

    @Suppress("unused")
    private fun nativeAudioChunk(pcm: ByteArray, sampleRate: Int) {
        audioChunkBeat?.invoke(pcm, sampleRate)
    }

    @Suppress("unused")
    private fun nativeTurnCounts(
        promptTokens: Int,
        completionTokens: Int,
        contextTokens: Int,
        prefillMs: Long,
        finishCode: Int,
        imageCount: Int,
        imageTokens: Int,
        imagePreprocessMs: Long,
        imageEncodeMs: Long,
        audioTokens: Int,
        audioEncodeMs: Long,
    ) {
        val calls = pendingToolCalls
        pendingToolCalls = ""
        turnCounts = EngineTurnCounts(
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            contextTokens = contextTokens,
            prefillMs = prefillMs,
            finishReason = if (calls.isNotBlank()) {
                EngineTurnCounts.FINISH_TOOL_CALL
            } else {
                EngineTurnCounts.finishReasonOf(finishCode)
            },
            media = MediaReadCounts(imageCount, imageTokens, imagePreprocessMs, imageEncodeMs, audioTokens, audioEncodeMs),
            toolCallsJson = calls,
        )
        // Beats inside the coalescing interval are dropped, so the last tokens of a reply would
        // never reach the gauge. The turn total always goes out.
        contextBeats.finish(contextTokens)?.let { contextBeat?.invoke(it) }
    }

    init {
        context?.applicationInfo?.nativeLibraryDir?.let {
            initEnvironment(it)
        }
        context?.let { configureKernelCache(it) }
    }

    /**
     * Points the OpenCL program-binary cache at a durable directory before the first GPU load,
     * so the second launch loads kernel binaries instead of compiling them. See [LlamaGpuSupport.kernelCacheDir].
     */
    private fun configureKernelCache(appContext: Context) {
        val dir = LlamaGpuSupport.kernelCacheDir(appContext.filesDir)
        if (!dir.isDirectory && !dir.mkdirs()) {
            Log.e(TAG, "KERNEL_CACHE cannot create ${dir.absolutePath}. OpenCL kernels compile from source on every GPU load.")
            return
        }
        try {
            setKernelCacheDirNative(dir.absolutePath)
        } catch (_: UnsatisfiedLinkError) {
            // Host/mock mode: no native library, no OpenCL.
        }
    }

    override fun loadModel(
        fd: Int,
        fileSize: Long,
        params: EngineConfig,
    ): Boolean {
        activeConfig = params
        residentProjectorUri = null
        lastLoadError = null
        val useGpu = params.accelerationPreference == AccelerationPreference.PREFER_GPU
        val useNpu = params.accelerationPreference == AccelerationPreference.PREFER_NPU
        if (useGpu && LlamaGpuSupport.deviceName() == null) {
            lastLoadError = "GPU (Adreno OpenCL) is not available for GGUF on this device. " +
                "Choose Auto or CPU Only in Model Tuning."
            Log.e(TAG, "GPU_OFFLOAD $lastLoadError")
            closeFd(fd)
            return false
        }
        val shardFds = try {
            siblingShardFds(params.modelUri)
        } catch (e: Exception) {
            val message = "Could not open split shards: ${e.message}"
            lastLoadError = message
            Log.e(TAG, message)
            closeFd(fd)
            return false
        }
        val textOk = loadModel(null, fd, fileSize, params.contextLength, params.threadCount, useGpu, useNpu, shardFds)
        if (!textOk) {
            if (useNpu) lastLoadError = "Hexagon NPU (HTP) load failed. Choose Auto or CPU Only in Model Tuning."
            else if (useGpu) lastLoadError = "GPU load failed. See logcat tag BindXLlama (GPU_OFFLOAD, ggml_opencl)."
            return false
        }
        // loadModel(null) cannot name the pack, so a later dictation of the same file looks like a switch
        // and reloads it. Remember the file the URI names.
        residentWeightsPath = weightsPathOf(params.modelUri)
        val draft = params.draftUri
        if (!draft.isNullOrBlank()) {
            if (!registerDraft(draft)) {
                lastLoadError = "MTP draft failed to load. See logcat tag BindXLlama."
                return false
            }
        }
        val projector = params.projectorUri
        if (projector.isNullOrBlank()) return true
        val visionUseGpu = params.visionAccelerationPreference == AccelerationPreference.PREFER_GPU &&
            LlamaGpuSupport.isAvailable()
        val projectorOk = registerProjector(projector, visionUseGpu)
        if (projectorOk) residentProjectorUri = projector
        return projectorOk
    }

    /**
     * What the one owner of the weights answered when a lane asked for a pack (SPEC STT-05.1).
     *
     * One weight set at a time, always. A lane asking for a pack that is not the resident one gets it - the
     * same switch a text turn performs, since loading finishes what was there before - and the cost is charged
     * where it belongs: the pipeline shows the integrated or Serial Engine Exclusivity badge before the user
     * ever taps, because a switch costs the conversation and a reload. It is never a second resident pack, and
     * never a silent refusal the user has to discover by tapping.
     */
    enum class ResidentOutcome { RESIDENT, LOADED_NOW, FAILED }

    /** The weights currently in the single native slot. Null when something loaded without a path: then the
     *  owner of those weights is unknown, and unknown is treated as someone else's pack. */
    private var residentWeightsPath: String? = null

    /**
     * Bumps on every successful weight load. A text turn that did not perform the load treats a newer value
     * as an empty cache: the dictation lane replaced the weights, so the warm suffix must not run.
     */
    @Volatile
    internal var weightsEpoch: Long = 0
        private set

    /**
     * Make [weights] (with its paired [projector]) the resident pack, or report why it will not be.
     *
     * This is the only door a non-text lane uses to reach the weights, and it is deliberately blunt: either the
     * asked-for pack is in the slot when we finish, or the caller is told which of the three other things is
     * true. Loading runs on the CPU with the defaults a first turn would use; the text path keeps its own
     * tuning, including GPU offload, for the turn that follows.
     */
    fun ensureResident(weights: File, projector: File): ResidentOutcome {
        val path = weights.absolutePath
        if (isResident() && sameWeights(residentWeightsPath, path)) return ResidentOutcome.RESIDENT
        // Anything else is the ordinary switch: another pack, or none, or a pack whose owner we cannot name.
        // loadModelNative finishes what was resident first, so one weight set is the invariant, not a hope.
        if (isResident()) {
            Log.i(TAG, "LIVE_ASR_ADOPT replacing ${residentWeightsPath ?: "an unnamed pack"} with $path")
        }
        val app = context ?: run {
            lastLoadError = "no context to open the dictation pack"
            return ResidentOutcome.FAILED
        }
        if (!weights.canRead() || !projector.canRead()) {
            lastLoadError = "pack files are not readable: $path"
            return ResidentOutcome.FAILED
        }
        val fd =
            try {
                SafModelLoader(app).openNativeFd(Uri.fromFile(weights))
            } catch (e: Exception) {
                lastLoadError = "could not open ${weights.name}: ${e.message}"
                return ResidentOutcome.FAILED
            }
        if (!loadModel(path, fd, weights.length(), 4096, 4, false)) {
            lastLoadError = lastLoadError ?: "the dictation pack did not load"
            return ResidentOutcome.FAILED
        }
        val projectorUri = Uri.fromFile(projector).toString()
        if (!registerProjector(projectorUri)) {
            lastLoadError = lastLoadError ?: "the paired mmproj did not register"
            return ResidentOutcome.FAILED
        }
        residentProjectorUri = projectorUri
        Log.i(TAG, "LIVE_ASR_RESIDENT path=$path")
        return ResidentOutcome.LOADED_NOW
    }

    /**
     * Scoped-storage equivalent of [ensureResident] for SAF `content://` packs.
     */
    fun ensureResidentFromSaf(
        context: Context,
        weightsUri: Uri,
        weightsName: String,
        projectorUri: Uri,
    ): ResidentOutcome {
        val path = LiveSpeechIn.decodeUriToPath(weightsUri.toString()) ?: weightsUri.toString()
        if (isResident() && sameWeights(residentWeightsPath, path)) return ResidentOutcome.RESIDENT
        if (isResident()) {
            Log.i(TAG, "LIVE_ASR_ADOPT replacing ${residentWeightsPath ?: "an unnamed pack"} with $path")
        }
        val pfd = try {
            context.contentResolver.openFileDescriptor(weightsUri, "r")
        } catch (e: Exception) {
            lastLoadError = "could not open $weightsName: ${e.message}"
            return ResidentOutcome.FAILED
        }
        if (pfd == null) {
            lastLoadError = "could not open $weightsName"
            return ResidentOutcome.FAILED
        }
        val sizeBytes = pfd.statSize.coerceAtLeast(0L)
        val fd = pfd.detachFd()
        if (!loadModel(path, fd, sizeBytes, 4096, 4, false)) {
            lastLoadError = lastLoadError ?: "the dictation pack did not load"
            return ResidentOutcome.FAILED
        }
        val projUriStr = projectorUri.toString()
        if (!registerProjector(projUriStr)) {
            lastLoadError = lastLoadError ?: "the paired mmproj did not register"
            return ResidentOutcome.FAILED
        }
        residentProjectorUri = projUriStr
        Log.i(TAG, "LIVE_ASR_RESIDENT saf=$path")
        return ResidentOutcome.LOADED_NOW
    }

    fun loadedProjectorUri(): String? = residentProjectorUri

    /** True when a paired mmproj is registered. Its vision encoder is built on the first image turn. */
    fun hasVisionProjector(): Boolean = try {
        hasVisionProjectorNative()
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    override fun streamInference(
        prompt: String,
        callback: TokenListener,
    ) {
        generate(
            prompt = prompt,
            maxTokens = 2048,
            temperature = activeConfig.temperature,
            topK = 40,
            topP = activeConfig.topP,
            listener = callback,
        )
    }

    override fun unload() {
        speechDepth = Lfm3DepthManifest.gguf()
        residentProjectorUri = null
        residentWeightsPath = null // the slot is empty; the next lane may fill it
        weightsEpoch++
        try {
            unloadModel()
        } catch (_: UnsatisfiedLinkError) {
            mockLoaded = false
            mockSize = 0L
        }
    }

    /** File path of the weights [modelUri] names, or null when the URI does not decode to one. */
    internal fun weightsPathOf(modelUri: String?): String? {
        val decoded = modelUri?.let { LiveSpeechIn.decodeUriToPath(it) } ?: return null
        val file = File(decoded)
        if (file.isDirectory) return LiveSpeechIn.weightsFile(file)?.absolutePath
        return file.absolutePath
    }

    private fun sameWeights(resident: String?, asked: String): Boolean {
        if (resident == null) return false
        return File(resident).absolutePath == File(asked).absolutePath
    }

    /**
     * Registers the paired mmproj GGUF with the native engine. Nothing is parsed or uploaded here: the
     * libmtmd vision encoder is built lazily on the first image turn, and a failure there fails that turn.
     * A failure to open or register the file unloads the text model.
     * A readable file path is passed through. A content URI is a detached fd, mapped in native
     * code as `/proc/self/fd/N` because mtmd only accepts a path.
     */
    private fun registerProjector(
        uriString: String,
        visionUseGpu: Boolean = false,
    ): Boolean {
        val visionMaxTokens = context?.let { ctx ->
            org.bindx.runtime.storage.GgufVisionCaps.inspectUri(ctx, uriString)
                ?.takeIf { it.isDynamicTokenBudget }
                ?.maxTokens
        } ?: 0
        val uri = Uri.parse(uriString)
        val filePath = if (uri.scheme == "file" || uri.scheme == null) uri.path else null
        if (filePath != null && File(filePath).canRead()) {
            return finishProjectorLoad(registerMmproj(filePath, -1, visionMaxTokens, visionUseGpu))
        }
        val loaderContext = context
        if (loaderContext == null) {
            Log.e(TAG, "Cannot open mmproj without a context: $uriString")
            unload()
            return false
        }
        val fd =
            try {
                SafModelLoader(loaderContext).openNativeFd(uri)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to open mmproj URI $uriString: ${e.message}")
                unload()
                return false
            }
        return finishProjectorLoad(registerMmproj(null, fd, visionMaxTokens, visionUseGpu))
    }

    private fun registerMmproj(
        path: String?,
        fd: Int,
        visionMaxTokens: Int = 0,
        visionUseGpu: Boolean = false,
    ): Boolean = try {
        registerMmprojNative(path, fd, visionMaxTokens, visionUseGpu)
    } catch (_: UnsatisfiedLinkError) {
        if (fd >= 0) {
            try {
                android.os.ParcelFileDescriptor
                    .adoptFd(fd)
                    .close()
            } catch (_: Exception) {
            }
        }
        false
    }

    /** The native loader closes the model fd itself. Paths that return before it runs must close it. */
    private fun closeFd(fd: Int) {
        if (fd < 0) return
        try {
            android.os.ParcelFileDescriptor.adoptFd(fd).close()
        } catch (_: Exception) {
        }
    }

    private fun finishProjectorLoad(ok: Boolean): Boolean {
        if (!ok) unload()
        return ok
    }

    /**
     * Loads the paired MTP draft after the text model. A failure unloads the text model.
     * A readable file path is passed through. A content URI is a detached fd.
     */
    private fun registerDraft(uriString: String): Boolean {
        val uri = Uri.parse(uriString)
        val filePath = if (uri.scheme == "file" || uri.scheme == null) uri.path else null
        if (filePath != null && File(filePath).canRead()) {
            return finishDraftLoad(registerDraftFile(filePath, -1))
        }
        val loaderContext = context
        if (loaderContext == null) {
            Log.e(TAG, "Cannot open MTP draft without a context: $uriString")
            unload()
            return false
        }
        val fd =
            try {
                SafModelLoader(loaderContext).openNativeFd(uri)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to open MTP draft URI $uriString: ${e.message}")
                unload()
                return false
            }
        return finishDraftLoad(registerDraftFile(null, fd))
    }

    private fun registerDraftFile(
        path: String?,
        fd: Int,
    ): Boolean = try {
        registerDraftNative(path, fd)
    } catch (_: UnsatisfiedLinkError) {
        if (fd >= 0) closeFd(fd)
        false
    }

    private fun finishDraftLoad(ok: Boolean): Boolean {
        if (!ok) unload()
        return ok
    }

    override fun isReady(): Boolean = isResident()

    fun loadModel(
        path: String?,
        fd: Int,
        fileSize: Long,
        nCtx: Int = 4096,
        nThreads: Int = 4,
        useGpu: Boolean = false,
        useNpu: Boolean = false,
        shardFds: IntArray = IntArray(0),
    ): Boolean = try {
        val ok = loadModelNative(path, fd, fileSize, nCtx, nThreads, useGpu, useNpu, shardFds)
        if (ok) {
            residentWeightsPath = path
            weightsEpoch++
        }
        ok
    } catch (_: UnsatisfiedLinkError) {
        shardFds.forEach { closeFd(it) }
        mockLoaded = true
        mockSize = fileSize
        residentWeightsPath = path
        weightsEpoch++
        true
    }

    /** Detached FDs for split parts after the primary. Empty when the URI is a single GGUF. */
    private fun siblingShardFds(modelUri: String?): IntArray {
        if (modelUri.isNullOrBlank()) return IntArray(0)
        val uris = SplitShardUris.siblingUris(modelUri)
        if (uris.isEmpty()) return IntArray(0)
        val app = context ?: throw IllegalStateException(
            "Split model needs a context to open ${uris.size} sibling shard(s)",
        )
        Log.i(TAG, "Opening ${uris.size} split shard(s) for $modelUri")
        return SafModelLoader(app).openSiblingShardFds(uris)
    }

    fun loadModel(
        fd: Int,
        fileSize: Long,
        nCtx: Int = 4096,
        nThreads: Int = 4,
        useGpu: Boolean = false,
        useNpu: Boolean = false,
    ): Boolean = loadModel(null, fd, fileSize, nCtx, nThreads, useGpu, useNpu)

    /**
     * Generate tokens with Edge Gallery–class sampling params.
     * [images] are all evaluated in one prompt, one media marker each, in the order given.
     * [audio] clips (16 kHz mono float32, speech-in) follow the images, one media marker each, in
     * recorded order. The first audio turn loads the mmproj's audio encoder; an mmproj without one fails
     * the turn. A turn with audio is never a warm suffix.
     * When every image is a [VisionImage.videoFrame], the images are one video clip: native code feeds them
     * to an LFM3 video projector as one clip with "<X.X seconds>" stamps and one media marker. A projector
     * without a video path fails the turn; the frames are never read as separate images.
     */
    fun generate(
        prompt: String,
        maxTokens: Int,
        temperature: Float = 0.8f,
        topK: Int = 40,
        topP: Float = 0.95f,
        images: List<VisionImage> = emptyList(),
        applyChatTemplate: Boolean = true,
        maxThoughtTokens: Int = -1,
        thoughtContextReserve: Int = 0,
        warmSuffix: Boolean = false,
        listener: TokenListener,
        audio: List<AudioClip> = emptyList(),
        mixedAudio: Boolean = false,
        mixedVoice: String? = null,
        chatMessagesJson: String? = null,
        toolsJson: String? = null,
    ): Boolean = try {
        resetTurnCounts()
        require(audio.isEmpty() || !warmSuffix) { "A speech-in turn reads the whole prompt; it cannot be a warm suffix." }
        generateTokens(
            prompt,
            maxTokens,
            temperature,
            topK,
            topP,
            Array(images.size) { images[it].pixels },
            IntArray(images.size) { images[it].width },
            IntArray(images.size) { images[it].height },
            Array(audio.size) { audio[it].samples },
            IntArray(audio.size) { audio[it].sampleCount },
            applyChatTemplate,
            maxThoughtTokens,
            thoughtContextReserve,
            warmSuffix,
            isVideoTurn(images),
            listener,
            mixedAudio,
            mixedVoice,
            chatMessagesJson,
            toolsJson,
        )
    } catch (e: UnsatisfiedLinkError) {
        if (audio.isNotEmpty()) throw e
        val tokens = "On-device AI response for: $prompt".split(" ")
        for (t in tokens) {
            if (!listener.onToken("$t ")) break
        }
        true
    }

    fun clearKv() {
        try {
            clearKvNative()
        } catch (_: UnsatisfiedLinkError) {
        }
    }

    /** False after a turn whose thought-token span was not recorded. The next warm hit must miss. */
    fun thoughtSpanKnown(): Boolean = try {
        thoughtSpanKnownNative()
    } catch (_: UnsatisfiedLinkError) {
        true
    }

    fun stateSizeBytes(): Long = try {
        stateSizeNative()
    } catch (_: UnsatisfiedLinkError) {
        0L
    }

    fun captureState(): ByteArray? = try {
        captureStateNative()
    } catch (_: UnsatisfiedLinkError) {
        null
    }

    fun restoreState(bytes: ByteArray): Boolean = try {
        restoreStateNative(bytes)
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun isResident(): Boolean = try {
        isModelResident()
    } catch (_: UnsatisfiedLinkError) {
        mockLoaded
    }

    fun getLoadedSize(): Long = try {
        getResidentSize()
    } catch (_: UnsatisfiedLinkError) {
        mockSize
    }

    fun initEnvironment(nativeLibraryDir: String) {
        try {
            setNativeLibraryDirNative(nativeLibraryDir)
        } catch (_: UnsatisfiedLinkError) {
            // Ignored in mock/host test mode
        }
    }

    private external fun setNativeLibraryDirNative(nativeLibraryDir: String)

    private external fun setKernelCacheDirNative(dir: String)

    private external fun loadModelNative(
        path: String?,
        fileDescriptor: Int,
        fileSize: Long,
        nCtx: Int,
        nThreads: Int,
        useGpu: Boolean,
        useNpu: Boolean,
        shardFds: IntArray,
    ): Boolean

    fun getChatTemplate(): String? = try {
        getChatTemplateNative()
    } catch (_: UnsatisfiedLinkError) {
        null
    }

    private external fun getChatTemplateNative(): String?

    /**
     * The loaded template's own ASR preset as (system, user), or null when the template has none
     * (LFM2/LFM3 have one: "Perform ASR in English." with an empty user turn).
     */
    fun asrPreset(language: String): Pair<String, String>? = try {
        asrPresetNative(language)?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
    } catch (_: UnsatisfiedLinkError) {
        null
    }

    private external fun asrPresetNative(language: String): Array<String>?

    /** Mixed audio chunk callback from native generation. */
    var audioChunkBeat: ((ByteArray, Int) -> Unit)? = null

    /**
     * Speech-out progress. [onFrame] is the frame count. [onPcm] is the next WAV bytes
     * (one header, then PCM16) from llama.cpp gen_audio. False cancels.
     */
    fun interface SpeechOutProgress {
        fun onFrame(frames: Int): Boolean
        fun onPcm(pcm: ByteArray, sampleRate: Int): Boolean = true
    }

    /**
     * LFM3-Audio / LFM3-Omni speech-out: a 16-bit mono WAV (24 kHz) of [text] in [language] with [voice]
     * ("female" or "male"). [progress] receives each decoded chunk while synthesis runs. The returned
     * array is that same byte stream with concrete RIFF sizes, for the cache file. Clears the KV; the
     * caller saves and restores the chat KV around it.
     * Throws IllegalStateException with the native reason (fail fast: no fallback voice).
     */
    fun speechOut(text: String, language: String, voice: String, maxFrames: Int, seed: Int, progress: SpeechOutProgress): ByteArray = speechOutNative(text, language, voice, maxFrames, seed, progress)
        ?: throw IllegalStateException("LFM3 speech-out failed: ${speechOutErrorNative() ?: "unknown error"}")

    /**
     * Publish that LFM speech wants the GPU before [speechOut] takes the native lock.
     * A text reply yields on its next piece. [false] is a no-op once speech-out has cleared the flag.
     */
    internal fun setSpeechPending(pending: Boolean) {
        try {
            setSpeechPendingNative(pending)
        } catch (_: UnsatisfiedLinkError) {
        }
    }

    private external fun setSpeechPendingNative(pending: Boolean)

    /**
     * Latest unplayed audio and speech text not yet sent. A negative value clears the report.
     * Does not take the generation lock.
     */
    internal fun setSpeechPace(queuedAudioMs: Int, unsentChars: Int) {
        try {
            setSpeechPaceNative(queuedAudioMs, unsentChars)
        } catch (_: UnsatisfiedLinkError) {
        }
    }

    private external fun setSpeechPaceNative(queuedAudioMs: Int, unsentChars: Int)

    /**
     * Which TTS graph the next [speechOut] uses. [choice] comes from the loaded model's folder
     * manifest and the tuning switch. Call this on the speech-out thread before [speechOut].
     */
    internal fun prepareSpeechDepth(choice: Lfm3DepthManifest.Choice) {
        speechDepth = choice
    }

    /**
     * Which speech graph the next load should use, without opening a session.
     * [NPU] means the chipset file holds the transformer, so the mmproj must not allocate it.
     * [GGUF] means load that transformer from the mmproj. Any other string fails the turn.
     */
    private fun speechDepthPlan(): String {
        val choice = speechDepth
        if (choice.backend != Lfm3DepthManifest.NPU || choice.error != null) {
            return choice.error ?: Lfm3DepthManifest.GGUF
        }
        if (choice.wrapper == null || choice.contextBin == null) return "bundled TTS graph is missing"
        return Lfm3DepthManifest.NPU
    }

    /**
     * Hexagon context for the three MaskGIT passes. The codec, the feedback embedding, and the 2B
     * step stay on their current backends. Null means the session opened. [Lfm3DepthManifest.GGUF]
     * means use the mmproj speech graph. Any other string is the reason the bundled graph did not open.
     */
    private fun htpDepthOpen(): String? {
        val choice = speechDepth
        if (choice.backend != Lfm3DepthManifest.NPU || choice.error != null) {
            htpDepthClose()
            return choice.error ?: Lfm3DepthManifest.GGUF
        }
        val wrapper = choice.wrapper
        val contextBin = choice.contextBin
        if (wrapper == null || contextBin == null) return "bundled TTS graph is missing"
        return try {
            htpDepthClose()
            val t0 = System.nanoTime()
            val model = EpContextModel.openWrapper(wrapper, contextBin)
            if (model.inputs.keys != setOf("hidden_states", "codes", "masked")) {
                model.close()
                return "TTS graph inputs ${model.inputs.keys}"
            }
            htpDepthModel = model
            val ms = (System.nanoTime() - t0) / 1_000_000
            Log.i(TAG, "LFM3_DEPTH_HTP open ms=$ms wrapper=${wrapper.absolutePath}")
            null
        } catch (e: Exception) {
            Log.e(TAG, "LFM3_DEPTH_HTP open failed: ${e.message}", e)
            e.message ?: "TTS graph failed to open"
        }
    }

    private fun htpDepthClose() {
        htpDepthModel?.close()
        htpDepthModel = null
    }

    /** One MaskGIT pass. [codes] use -1 for a masked codebook. Logits are codebook-major. */
    private fun htpDepth(hidden: FloatArray, codes: LongArray, masked: ByteArray): FloatArray {
        val model = htpDepthModel ?: throw IllegalStateException("TTS graph is not open")
        if (hidden.size != 2048 || codes.size != 12 || masked.size != 12) {
            throw IllegalArgumentException("TTS graph feeds hidden=${hidden.size} codes=${codes.size} masked=${masked.size}")
        }
        return model.run(
            linkedMapOf(
                "hidden_states" to hidden,
                "codes" to codes,
                "masked" to masked,
            ),
        ).getValue("logits")
    }

    private var htpDepthModel: EpContextModel? = null

    private external fun speechOutNative(
        text: String,
        language: String,
        voice: String,
        maxFrames: Int,
        seed: Int,
        progress: SpeechOutProgress,
    ): ByteArray?

    private external fun speechOutErrorNative(): String?

    /**
     * The last successful [speechOut]'s phases in ms: the text prompt read, then the frame loop with the
     * audio decoder. Setup (mmproj, NPU graph, speech context) is in neither. Call right after [speechOut]
     * on the same thread.
     */
    fun speechOutTimings(): SpeechOutTimings {
        val v = speechOutTimingsNative()
        check(v != null && v.size == 2) { "LFM3 speech-out timings unavailable" }
        return SpeechOutTimings(promptMs = v[0], generationMs = v[1])
    }

    data class SpeechOutTimings(val promptMs: Long, val generationMs: Long)

    private external fun speechOutTimingsNative(): LongArray?

    private external fun registerMmprojNative(
        path: String?,
        fileDescriptor: Int,
        visionMaxTokens: Int,
        visionUseGpu: Boolean,
    ): Boolean

    private external fun registerDraftNative(
        path: String?,
        fileDescriptor: Int,
    ): Boolean

    private external fun hasVisionProjectorNative(): Boolean

    /** True after Vulkan threw during this process. The next GPU load skips that device. */
    fun vulkanGaveUp(): Boolean = try {
        vulkanGaveUpNative()
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    private external fun vulkanGaveUpNative(): Boolean

    private external fun generateTokens(
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topK: Int,
        topP: Float,
        frames: Array<ByteBuffer>,
        frameWidths: IntArray,
        frameHeights: IntArray,
        audioClips: Array<ByteBuffer>,
        audioSampleCounts: IntArray,
        applyChatTemplate: Boolean,
        maxThoughtTokens: Int,
        thoughtContextReserve: Int,
        warmSuffix: Boolean,
        framesAreVideo: Boolean,
        listener: TokenListener,
        mixedAudio: Boolean = false,
        mixedVoice: String? = null,
        chatMessagesJson: String? = null,
        toolsJson: String? = null,
    ): Boolean

    private external fun templateSupportsToolsNative(): Int

    private external fun clearKvNative()

    private external fun thoughtSpanKnownNative(): Boolean

    private external fun stateSizeNative(): Long

    private external fun captureStateNative(): ByteArray?

    private external fun restoreStateNative(bytes: ByteArray): Boolean

    private external fun unloadModel()

    private external fun nativeCountTokens(text: String): Int

    /**
     * Live speech-in on the Lane 4 slot (SPEC STT-05.1). One session at a time; the recognizer runs on its own
     * context on these weights, so nothing here touches the chat conversation. [startLiveAsr] refuses while a
     * session runs or when the projector has no streaming audio encoder. [finishLiveAsr] flushes, waits for the
     * tail and returns the whole utterance; [liveAsrError] carries the reason it stopped, kept apart from the
     * text so a lost tail never erases words the user already saw.
     */
    fun startLiveAsr(systemLine: String): Boolean = try {
        nativeLfm3LiveAsrStart(systemLine)
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun pushLiveAsr(pcm: FloatArray) {
        try {
            nativeLfm3LiveAsrPush(pcm)
        } catch (_: UnsatisfiedLinkError) {
            // Host/mock mode: no stream to feed.
        }
    }

    fun pollLiveAsr(): String = try {
        nativeLfm3LiveAsrPoll()
    } catch (_: UnsatisfiedLinkError) {
        ""
    }

    fun liveAsrError(): String = try {
        nativeLfm3LiveAsrError()
    } catch (_: UnsatisfiedLinkError) {
        ""
    }

    fun finishLiveAsr(): String = try {
        nativeLfm3LiveAsrFinish()
    } catch (_: UnsatisfiedLinkError) {
        ""
    }

    fun cancelLiveAsr() {
        try {
            nativeLfm3LiveAsrCancel()
        } catch (_: UnsatisfiedLinkError) {
            // Host/mock mode: no stream to drop.
        }
    }

    private external fun nativeLfm3LiveAsrStart(systemLine: String): Boolean

    private external fun nativeLfm3LiveAsrPush(pcm: FloatArray)

    private external fun nativeLfm3LiveAsrPoll(): String

    private external fun nativeLfm3LiveAsrError(): String

    private external fun nativeLfm3LiveAsrFinish(): String

    private external fun nativeLfm3LiveAsrCancel()

    private external fun isModelResident(): Boolean

    private external fun getResidentSize(): Long

    /** JSON summary of all resident native llama contexts (KV bytes, compute bytes, threads) and process RSS. */
    fun residentContextsJson(): String = try {
        residentContextsJsonNative().orEmpty().ifBlank { "{}" }
    } catch (_: UnsatisfiedLinkError) {
        "{}"
    }

    /** Frees idle auxiliary llama contexts (speech_out, live_asr) while keeping weights and chat KV intact. */
    fun releaseAuxiliaryContexts(): Long = try {
        releaseAuxiliaryContextsNative()
    } catch (_: UnsatisfiedLinkError) {
        0L
    }

    /** JSON telemetry for g_active_mutex hold/wait stats and dual-stream solo vs overlap timings. */
    fun lockTelemetryJson(reset: Boolean = false): String = try {
        lockTelemetryJsonNative(reset).orEmpty().ifBlank { "{}" }
    } catch (_: UnsatisfiedLinkError) {
        "{}"
    }

    private external fun residentContextsJsonNative(): String?

    private external fun releaseAuxiliaryContextsNative(): Long

    private external fun lockTelemetryJsonNative(reset: Boolean): String?
}
