package org.bindx.runtime.engine

import android.util.Log

class NativeLlamaEngine {

    companion object {
        private const val TAG = "NativeLlamaEngine"

        init {
            try {
                System.loadLibrary("bindx_native")
                Log.i(TAG, "bindx_native shared library loaded successfully.")
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "bindx_native library not found; running in host/mock mode.")
            }
        }
    }

    fun interface TokenListener {
        fun onToken(token: String): Boolean
    }

    private var mockLoaded = false
    private var mockSize = 0L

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
     * @param temperature 0–2 (typical 0.8)
     * @param topK 1–100 (typical 40)
     * @param topP 0–1 (typical 0.95)
     */
    fun generate(
        prompt: String,
        maxTokens: Int,
        temperature: Float = 0.8f,
        topK: Int = 40,
        topP: Float = 0.95f,
        listener: TokenListener
    ): Boolean {
        return try {
            generateTokens(prompt, maxTokens, temperature, topK, topP, listener)
        } catch (_: UnsatisfiedLinkError) {
            val tokens = "On-device AI response for: $prompt".split(" ")
            for (t in tokens) {
                if (!listener.onToken("$t ")) break
            }
            true
        }
    }

    fun unload(): Unit {
        try {
            unloadModel()
        } catch (_: UnsatisfiedLinkError) {
            mockLoaded = false
            mockSize = 0L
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
    private external fun loadModelFromFd(fileDescriptor: Int, fileSize: Long): Boolean
    private external fun generateTokens(
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topK: Int,
        topP: Float,
        listener: TokenListener
    ): Boolean
    private external fun unloadModel()
    private external fun isModelResident(): Boolean
    private external fun getResidentSize(): Long
}
