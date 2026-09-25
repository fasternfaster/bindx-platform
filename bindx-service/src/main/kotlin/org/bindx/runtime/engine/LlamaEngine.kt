package org.bindx.runtime.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import org.bindx.runtime.storage.SafModelLoader
import java.io.File
import java.nio.ByteBuffer

class LlamaEngine(private val context: Context? = null) : InferenceEngine {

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

    init {
        context?.applicationInfo?.nativeLibraryDir?.let {
            initEnvironment(it)
        }
    }

    override fun loadModel(fd: Int, fileSize: Long, params: EngineConfig): Boolean {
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

    fun isMmprojResident(): Boolean {
        return try {
            isMmprojResidentNative()
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    override fun streamInference(prompt: String, callback: TokenListener) {
        generate(
            prompt = prompt,
            maxTokens = 2048,
            temperature = activeConfig.temperature,
            topK = 40,
            topP = activeConfig.topP,
            listener = callback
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
        val fd = try {
            SafModelLoader(loaderContext).openNativeFd(uri)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open mmproj URI $uriString: ${e.message}")
            unload()
            return false
        }
        return finishProjectorLoad(loadMmproj(null, fd))
    }

    private fun loadMmproj(path: String?, fd: Int): Boolean {
        return try {
            loadMmprojNative(path, fd)
        } catch (_: UnsatisfiedLinkError) {
            if (fd >= 0) {
                try {
                    android.os.ParcelFileDescriptor.adoptFd(fd).close()
                } catch (_: Exception) {
                }
            }
            false
        }
    }

    private fun finishProjectorLoad(ok: Boolean): Boolean {
        if (!ok) unload()
        return ok
    }

    override fun isReady(): Boolean {
        return isResident()
    }

    fun loadModel(
        path: String?,
        fd: Int,
        fileSize: Long,
        nCtx: Int = 4096,
        nThreads: Int = 4
    ): Boolean {
        return try {
            loadModelNative(path, fd, fileSize, nCtx, nThreads)
        } catch (_: UnsatisfiedLinkError) {
            mockLoaded = true
            mockSize = fileSize
            true
        }
    }

    fun loadModel(fd: Int, fileSize: Long, nCtx: Int = 4096, nThreads: Int = 4): Boolean {
        return loadModel(null, fd, fileSize, nCtx, nThreads)
    }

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
        listener: TokenListener
    ): Boolean {
        return try {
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
                listener
            )
        } catch (_: UnsatisfiedLinkError) {
            val tokens = "On-device AI response for: $prompt".split(" ")
            for (t in tokens) {
                if (!listener.onToken("$t ")) break
            }
            true
        }
    }

    fun isResident(): Boolean {
        return try {
            isModelResident()
        } catch (_: UnsatisfiedLinkError) {
            mockLoaded
        }
    }

    fun getLoadedSize(): Long {
        return try {
            getResidentSize()
        } catch (_: UnsatisfiedLinkError) {
            mockSize
        }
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
        nThreads: Int
    ): Boolean
    fun getChatTemplate(): String? {
        return try {
            getChatTemplateNative()
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }

    private external fun getChatTemplateNative(): String?
    private external fun loadMmprojNative(path: String?, fileDescriptor: Int): Boolean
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
        listener: TokenListener
    ): Boolean
    private external fun unloadModel()
    private external fun isModelResident(): Boolean
    private external fun getResidentSize(): Long
}
