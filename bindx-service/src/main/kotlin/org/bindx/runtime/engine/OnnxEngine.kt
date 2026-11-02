package org.bindx.runtime.engine

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * High-performance on-device ONNX Runtime session manager.
 * Hosts local neural execution graphs (Piper TTS, Whisper STT, Moonshine, Silero VAD)
 * with zero network usage and hardware-accelerated CPU/NNAPI scheduling.
 *
 * Native pairing note: jniLibs libonnxruntime.so must export the same symbol version
 * that onnxruntime-android's libonnxruntime4j_jni.so needs (currently VERS_1.28.0).
 * Sherpa's prebuilt c-api is patched to the same VERS so STT and Piper share one ORT.
 * Both come from the onnxruntime-android-qnn AAR (CPU plus the QNN execution provider used by
 * [EpContextModel]); copy its jni/arm64-v8a/libonnxruntime.so into jniLibs when bumping the version.
 */
class OnnxEngine(
    private val context: Context,
) {
    companion object {
        private const val TAG = "OnnxEngine"

        init {
            // Load core ORT before Java JNI binds OrtGetApiBase (avoids ambiguous pickFirst races).
            try {
                System.loadLibrary("onnxruntime")
                Log.i(TAG, "Preloaded libonnxruntime")
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to preload libonnxruntime: ${t.message}", t)
            }
        }
    }

    private val env: OrtEnvironment by lazy {
        OrtEnvironment.getEnvironment()
    }

    private val activeSessions = ConcurrentHashMap<String, OrtSession>()

    private val loadNanos = java.util.concurrent.atomic.AtomicLong()

    /** Why the last session load for a model failed (cleared on success), so callers can say what is missing. */
    private val loadErrors = ConcurrentHashMap<String, String>()

    fun lastLoadError(modelId: String): String? = loadErrors[modelId]

    private fun failed(modelId: String, t: Throwable): OrtSession? {
        loadErrors[modelId] = "${t.javaClass.simpleName}: ${t.message}"
        return null
    }

    /**
     * Wall time this engine has spent creating sessions and reading model bytes, in ns. A turn reads it
     * before and after its work: the difference is the load inside that work.
     */
    fun loadNanosTotal(): Long = loadNanos.get()

    fun getEnvironment(): OrtEnvironment = env

    /**
     * Create session options optimized for mobile ARM/x86 architectures.
     */
    private fun createDefaultSessionOptions(): OrtSession.SessionOptions {
        val options = OrtSession.SessionOptions()
        try {
            val cores = Runtime.getRuntime().availableProcessors()
            val numThreads = if (cores >= 8) 6 else (cores / 2).coerceIn(2, 4)
            options.setIntraOpNumThreads(numThreads)
            options.setInterOpNumThreads(2)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        } catch (e: Exception) {
            Log.w(TAG, "Error configuring session options: ${e.message}")
        }
        return options
    }

    /**
     * Load an ONNX session from raw file path.
     */
    fun loadSessionFromPath(
        modelId: String,
        path: String,
    ): OrtSession? = try {
        activeSessions[modelId]?.close()
        val options = createDefaultSessionOptions()
        val t0 = System.nanoTime()
        val session = env.createSession(path, options)
        loadNanos.addAndGet(System.nanoTime() - t0)
        activeSessions[modelId] = session
        loadErrors.remove(modelId)
        Log.i(TAG, "Successfully loaded ONNX session '$modelId' from path: $path")
        session
    } catch (t: Throwable) {
        // UnsatisfiedLinkError is an Error, not Exception — must not kill the runtime process.
        Log.e(TAG, "Failed to load ONNX model from $path: ${t.message}", t)
        failed(modelId, t)
    }

    /**
     * Load an ONNX session from byte array.
     */
    fun loadSessionFromBytes(
        modelId: String,
        bytes: ByteArray,
    ): OrtSession? = try {
        activeSessions[modelId]?.close()
        val options = createDefaultSessionOptions()
        val t0 = System.nanoTime()
        val session = env.createSession(bytes, options)
        loadNanos.addAndGet(System.nanoTime() - t0)
        activeSessions[modelId] = session
        loadErrors.remove(modelId)
        Log.i(TAG, "Successfully loaded ONNX session '$modelId' (${bytes.size} bytes)")
        session
    } catch (t: Throwable) {
        Log.e(TAG, "Failed to load ONNX model bytes for '$modelId': ${t.message}", t)
        failed(modelId, t)
    }

    /**
     * Load an ONNX session from a content/file URI.
     */
    fun loadSessionFromUri(
        modelId: String,
        uri: Uri,
    ): OrtSession? {
        return try {
            if (uri.scheme == "file") {
                val file = File(uri.path ?: "")
                if (file.exists() && file.canRead()) {
                    return loadSessionFromPath(modelId, file.absolutePath)
                }
            }
            // Stream via ContentResolver for SAF URIs
            val t0 = System.nanoTime()
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            loadNanos.addAndGet(System.nanoTime() - t0)
            if (bytes != null) {
                loadSessionFromBytes(modelId, bytes)
            } else {
                Log.e(TAG, "Could not read input stream from URI: $uri")
                loadErrors[modelId] = "cannot read $uri"
                null
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Error loading ONNX session from URI $uri: ${t.message}", t)
            failed(modelId, t)
        }
    }

    fun getSession(modelId: String): OrtSession? = activeSessions[modelId]

    fun isResident(modelId: String): Boolean = activeSessions.containsKey(modelId)

    fun unload(modelId: String) {
        try {
            activeSessions.remove(modelId)?.let { session ->
                session.close()
                Log.i(TAG, "Unloaded ONNX session '$modelId'")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error closing ONNX session '$modelId': ${e.message}")
        }
    }

    fun unloadAll() {
        activeSessions.keys().toList().forEach { unload(it) }
    }

    /**
     * Close and drop a session that may be reclaim-damaged. Next synth must load fresh.
     * Never reuse the OrtSession after OOM / failed run / short PCM.
     */
    fun invalidate(
        modelId: String,
        reason: String,
    ) {
        Log.e(TAG, "Invalidating ONNX session '$modelId': $reason (will not reuse)")
        unload(modelId)
    }
}
