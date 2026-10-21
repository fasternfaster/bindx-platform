package org.bindx.runtime.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import org.bindx.runtime.storage.SafModelLoader

class LlamaEngine(
    private val context: Context? = null,
) : InferenceEngine {
    companion object {
        private const val TAG = "LlamaEngine"

        init {
            try {
                System.loadLibrary("bindx_llama")
                Log.i(TAG, "bindx_llama shared library loaded successfully.")
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "bindx_llama library not found; running in host/mock mode.")
            }
        }
    }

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
        contextBeats.reset()
    }

    @Suppress("unused")
    private fun nativeTurnBeat(contextTokens: Int) {
        val publish = contextBeats.observe(contextTokens) ?: return
        contextBeat?.invoke(publish)
    }

    @Suppress("unused")
    private fun nativeTurnPrefill(promptTokens: Int, prefillMs: Long) {
        prefillBeat?.invoke(promptTokens, prefillMs)
    }

    @Suppress("unused")
    private fun nativeTurnCounts(
        promptTokens: Int,
        completionTokens: Int,
        contextTokens: Int,
        prefillMs: Long,
    ) {
        turnCounts = EngineTurnCounts(
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            contextTokens = contextTokens,
            prefillMs = prefillMs,
        )
    }

    init {
        context?.applicationInfo?.nativeLibraryDir?.let {
            initEnvironment(it)
        }
    }

    override fun loadModel(
        fd: Int,
        fileSize: Long,
        params: EngineConfig,
    ): Boolean {
        activeConfig = params
        residentProjectorUri = null
        val textOk = loadModel(null, fd, fileSize, params.contextLength, params.threadCount)
        if (!textOk) return false
        val projector = params.projectorUri
        if (projector.isNullOrBlank()) return true
        val projectorOk = loadProjector(projector)
        if (projectorOk) residentProjectorUri = projector
        return projectorOk
    }

    fun loadedProjectorUri(): String? = residentProjectorUri

    fun isMmprojResident(): Boolean = try {
        isMmprojResidentNative()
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
        residentProjectorUri = null
        try {
            unloadModel()
        } catch (_: UnsatisfiedLinkError) {
            mockLoaded = false
            mockSize = 0L
        }
    }

    /**
     * Opens the paired mmproj GGUF and initializes libmtmd. A failure unloads the text model.
     * A readable file path is passed through. A content URI is a detached fd, mapped in native
     * code as `/proc/self/fd/N` because mtmd only accepts a path.
     */
    private fun loadProjector(uriString: String): Boolean {
        val uri = Uri.parse(uriString)
        val filePath = if (uri.scheme == "file" || uri.scheme == null) uri.path else null
        if (filePath != null && File(filePath).canRead()) {
            return finishProjectorLoad(loadMmproj(filePath, -1))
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
        return finishProjectorLoad(loadMmproj(null, fd))
    }

    private fun loadMmproj(
        path: String?,
        fd: Int,
    ): Boolean = try {
        loadMmprojNative(path, fd)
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

    private fun finishProjectorLoad(ok: Boolean): Boolean {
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
    ): Boolean = try {
        loadModelNative(path, fd, fileSize, nCtx, nThreads)
    } catch (_: UnsatisfiedLinkError) {
        mockLoaded = true
        mockSize = fileSize
        true
    }

    fun loadModel(
        fd: Int,
        fileSize: Long,
        nCtx: Int = 4096,
        nThreads: Int = 4,
    ): Boolean = loadModel(null, fd, fileSize, nCtx, nThreads)

    /**
     * Generate tokens with Edge Gallery–class sampling params.
     */
    fun generate(
        prompt: String,
        maxTokens: Int,
        temperature: Float = 0.8f,
        topK: Int = 40,
        topP: Float = 0.95f,
        frame: ByteBuffer? = null,
        frameWidth: Int = 0,
        frameHeight: Int = 0,
        applyChatTemplate: Boolean = true,
        maxThoughtTokens: Int = -1,
        warmSuffix: Boolean = false,
        listener: TokenListener,
    ): Boolean = try {
        resetTurnCounts()
        generateTokens(
            prompt,
            maxTokens,
            temperature,
            topK,
            topP,
            frame,
            frameWidth,
            frameHeight,
            applyChatTemplate,
            maxThoughtTokens,
            warmSuffix,
            listener,
        )
    } catch (_: UnsatisfiedLinkError) {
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

    private external fun loadModelNative(
        path: String?,
        fileDescriptor: Int,
        fileSize: Long,
        nCtx: Int,
        nThreads: Int,
    ): Boolean

    fun getChatTemplate(): String? = try {
        getChatTemplateNative()
    } catch (_: UnsatisfiedLinkError) {
        null
    }

    private external fun getChatTemplateNative(): String?

    private external fun loadMmprojNative(
        path: String?,
        fileDescriptor: Int,
    ): Boolean

    private external fun isMmprojResidentNative(): Boolean

    private external fun generateTokens(
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topK: Int,
        topP: Float,
        frame: ByteBuffer?,
        frameWidth: Int,
        frameHeight: Int,
        applyChatTemplate: Boolean,
        maxThoughtTokens: Int,
        warmSuffix: Boolean,
        listener: TokenListener,
    ): Boolean

    private external fun clearKvNative()

    private external fun thoughtSpanKnownNative(): Boolean

    private external fun stateSizeNative(): Long

    private external fun captureStateNative(): ByteArray?

    private external fun restoreStateNative(bytes: ByteArray): Boolean

    private external fun unloadModel()

    private external fun nativeCountTokens(text: String): Int

    private external fun isModelResident(): Boolean

    private external fun getResidentSize(): Long
}
