package org.bindx.runtime.engine

import android.content.Context
import android.util.Log

class QnnEngine(private val context: Context? = null) : InferenceEngine {

    companion object {
        private const val TAG = "QnnEngine"
        private var isNativeLoaded = false

        init {
            try {
                System.loadLibrary("bindx_qnn")
                isNativeLoaded = true
                Log.i(TAG, "libbindx_qnn.so shared library loaded successfully.")
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "libbindx_qnn.so not found or dependencies missing (host or non-Qualcomm device).", e)
                isNativeLoaded = false
            }
        }
    }

    private var mockLoaded = false

    init {
        context?.applicationInfo?.nativeLibraryDir?.let {
            initEnvironment(it)
        }
    }

    fun isAvailable(): Boolean {
        if (!isNativeLoaded) return false
        return try {
            isBackendAvailableNative()
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    override fun loadModel(fd: Int, fileSize: Long, params: EngineConfig): Boolean {
        if (!isAvailable()) {
            mockLoaded = true
            return true
        }
        return try {
            loadModelNative(fd, fileSize, params.contextLength, params.threadCount)
        } catch (t: Throwable) {
            Log.e(TAG, "Exception loading model on QNN NPU", t)
            false
        }
    }

    override fun streamInference(prompt: String, callback: TokenListener) {
        if (!isAvailable()) {
            val tokens = "QNN HTP NPU mock response for: $prompt".split(" ")
            for (t in tokens) {
                if (!callback.onToken("$t ")) break
            }
            return
        }
        try {
            streamInferenceNative(prompt, callback)
        } catch (t: Throwable) {
            Log.e(TAG, "Exception streaming inference on QNN NPU", t)
        }
    }

    override fun unload() {
        try {
            unloadNative()
        } catch (_: UnsatisfiedLinkError) {
            mockLoaded = false
        }
    }

    override fun isReady(): Boolean {
        return try {
            isResidentNative()
        } catch (_: UnsatisfiedLinkError) {
            mockLoaded
        }
    }

    fun initEnvironment(nativeLibraryDir: String) {
        try {
            initEnvironmentNative(nativeLibraryDir)
        } catch (_: UnsatisfiedLinkError) {
            // Ignored in mock/host test mode
        }
    }

    private external fun initEnvironmentNative(nativeLibraryDir: String)
    private external fun isBackendAvailableNative(): Boolean
    private external fun loadModelNative(fd: Int, fileSize: Long, nCtx: Int, nThreads: Int): Boolean
    private external fun streamInferenceNative(prompt: String, listener: TokenListener): Boolean
    private external fun unloadNative()
    private external fun isResidentNative(): Boolean
}
