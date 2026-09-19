package org.bindx.runtime.engine

import android.content.Context
import android.system.Os
import android.util.Log
import java.io.File

class QnnEngine(private val context: Context? = null) : InferenceEngine {

    companion object {
        private const val TAG = "QnnEngine"
        private var isNativeLoaded = false

        /**
         * Resolves search paths for FastRPC (ADSP_LIBRARY_PATH) so Qualcomm's libcdsprpc.so
         * can locate Hexagon skel files (e.g. libQnnHtpV79Skel.so) on the DSP.
         *
         * Priority order:
         * 1. App's nativeLibraryDir
         * 2. System & vendor DSP driver paths (/vendor/lib64/rfs/dsp/snap, /vendor/lib64/snap, etc.)
         */
        fun resolveFastRpcSearchPaths(context: Context?): String {
            val paths = linkedSetOf<String>()

            // 1. App native library directory
            context?.applicationInfo?.nativeLibraryDir?.let {
                val dir = File(it)
                if (dir.exists() && dir.isDirectory) {
                    paths.add(dir.absolutePath)
                }
            }

            // 2. System DSP and FastRPC paths
            // Directly targets existing Hexagon V79 driver on device (/vendor/lib64/rfs/dsp/snap/)
            val systemDspPaths = listOf(
                "/vendor/lib64/rfs/dsp/snap",
                "/vendor/lib64/snap",
                "/vendor/lib64/hw/audio",
                "/vendor/dsp/cdsp",
                "/vendor/lib/rfsa/adsp",
                "/system/lib/rfsa/adsp",
                "/system/vendor/lib64/snap",
                "/vendor/lib64",
                "/system/lib64"
            )
            for (p in systemDspPaths) {
                val f = File(p)
                if (f.exists() && f.isDirectory) {
                    paths.add(p)
                }
            }

            // FastRPC ADSP_LIBRARY_PATH uses ';' delimiter
            val resolved = paths.joinToString(";")
            Log.i(TAG, "resolveFastRpcSearchPaths: $resolved")
            return resolved
        }

        /**
         * Ensures that ADSP_LIBRARY_PATH is set in the environment BEFORE
         * libbindx_qnn.so or any Qualcomm QNN / FastRPC libraries are loaded,
         * preventing libcdsprpc.so from caching an empty or default search path.
         */
        @Synchronized
        fun ensureNativeLoaded(context: Context?) {
            if (isNativeLoaded) return
            try {
                val fastRpcPaths = resolveFastRpcSearchPaths(context)
                if (fastRpcPaths.isNotEmpty()) {
                    try {
                        Os.setenv("ADSP_LIBRARY_PATH", fastRpcPaths, true)
                        Log.i(TAG, "Configured ADSP_LIBRARY_PATH environment variable: $fastRpcPaths")
                    } catch (t: Throwable) {
                        Log.w(TAG, "Failed to setenv ADSP_LIBRARY_PATH via Os.setenv", t)
                    }
                }
                System.loadLibrary("bindx_qnn")
                isNativeLoaded = true
                Log.i(TAG, "libbindx_qnn.so shared library loaded successfully.")
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "libbindx_qnn.so not found or dependencies missing (host or non-Qualcomm device).", e)
                isNativeLoaded = false
            } catch (t: Throwable) {
                Log.w(TAG, "Unexpected error loading libbindx_qnn", t)
                isNativeLoaded = false
            }
        }
    }

    private var mockLoaded = false

    init {
        ensureNativeLoaded(context)
        context?.applicationInfo?.nativeLibraryDir?.let {
            initEnvironment(it)
        }
    }

    fun isAvailable(): Boolean {
        ensureNativeLoaded(context)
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
