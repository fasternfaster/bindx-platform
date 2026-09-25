package org.bindx.runtime.engine

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig as LiteRtEngineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.runBlocking
import org.bindx.runtime.common.UriUtils
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

/**
 * LiteRT-LM hardware-accelerated inference engine for .litertlm model bundles.
 * Implements a 3-tier cascade:
 * Tier 1: Qualcomm Hexagon NPU (via QnnNpuBackend)
 * Tier 2: Qualcomm Adreno GPU (via OpenCL/MLDrift dynamic compilation)
 * Tier 3: CPU (via NEON / KleidiAI vectorization)
 */
class LiteRtLlmEngine(private val context: Context) : InferenceEngine {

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
    private var loadedModelPath: String? = null
    private var activeBackendName: String = "NPU"
    private var activeConfig: EngineConfig? = null

    fun isAvailable(): Boolean {
        return true
    }

    fun getActiveBackendName(): String = activeBackendName

    override fun loadModel(fd: Int, fileSize: Long, params: EngineConfig): Boolean {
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

        val maxTokens = if (params.contextLength > 0) params.contextLength else null
        val litertCacheDir = java.io.File(context.cacheDir, "litert_cache").apply { mkdirs() }
        val cacheDir = litertCacheDir.absolutePath

        fun tryGpu(): Boolean {
            try {
                Log.i(TAG, "Attempting LiteRT-LM with Backend.GPU() (Adreno OpenCL/MLDrift)...")
                val gpu = Backend.GPU()
                val gpuConfig = LiteRtEngineConfig(
                    modelPath = modelPath,
                    backend = gpu,
                    visionBackend = gpu,
                    maxNumTokens = maxTokens,
                    cacheDir = cacheDir
                )
                val engine = Engine(gpuConfig)
                engine.initialize()
                activeEngine = engine
                activeConversation = createConversationWithConfig(engine, params)
                loadedModelPath = modelPath
                activeBackendName = "Qualcomm Adreno GPU"
                Log.i(TAG, "Successfully loaded model '$modelPath' onto Qualcomm Adreno GPU!")
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "Backend.GPU() failed (${t.message}). Falling back...", t)
                return false
            }
        }

        fun tryNpu(): Boolean {
            if (!isFlagshipSnapdragon) {
                Log.w(TAG, "Backend.NPU skipped: device is not a Qualcomm flagship SoC.")
                return false
            }
            try {
                val nativeLibDir = context.applicationInfo.nativeLibraryDir
                Log.i(TAG, "Attempting LiteRT-LM with Backend.NPU('$nativeLibDir')...")
                val npu = Backend.NPU(nativeLibDir)
                val npuConfig = LiteRtEngineConfig(
                    modelPath = modelPath,
                    backend = npu,
                    visionBackend = npu,
                    maxNumTokens = maxTokens,
                    cacheDir = cacheDir
                )
                val engine = Engine(npuConfig)
                engine.initialize()
                activeEngine = engine
                activeConversation = createConversationWithConfig(engine, params)
                loadedModelPath = modelPath
                activeBackendName = "Qualcomm Hexagon NPU"
                Log.i(TAG, "Successfully loaded model '$modelPath' onto Qualcomm Hexagon NPU!")
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "Backend.NPU() failed (${t.message}). Falling back...", t)
                return false
            }
        }

        fun tryCpu(): Boolean {
            try {
                Log.i(TAG, "Initializing LiteRT-LM with Backend.CPU()...")
                val cpu = Backend.CPU(if (params.threadCount > 0) params.threadCount else null)
                val cpuConfig = LiteRtEngineConfig(
                    modelPath = modelPath,
                    backend = cpu,
                    visionBackend = cpu,
                    maxNumTokens = maxTokens,
                    cacheDir = cacheDir
                )
                val engine = Engine(cpuConfig)
                engine.initialize()
                activeEngine = engine
                activeConversation = createConversationWithConfig(engine, params)
                loadedModelPath = modelPath
                activeBackendName = "CPU"
                Log.i(TAG, "Successfully loaded model '$modelPath' onto CPU.")
                return true
            } catch (t: Throwable) {
                Log.e(TAG, "Backend.CPU() failed (${t.message}).", t)
                return false
            }
        }

        val success = when (pref) {
            AccelerationPreference.CPU_ONLY -> {
                Log.i(TAG, "User preference CPU_ONLY: bypassing GPU and NPU delegates directly.")
                tryCpu()
            }
            AccelerationPreference.PREFER_GPU -> {
                Log.i(TAG, "User preference PREFER_GPU: trying GPU first -> CPU fallback.")
                tryGpu() || tryCpu()
            }
            AccelerationPreference.PREFER_NPU -> {
                Log.i(TAG, "User preference PREFER_NPU: trying NPU first -> GPU -> CPU fallback.")
                tryNpu() || tryGpu() || tryCpu()
            }
            AccelerationPreference.AUTO -> {
                val hasAuxNpu = hasTfLiteAux(modelPath)
                Log.i(TAG, "AUTO preference heuristic: hasTfLiteAux=$hasAuxNpu, isFlagshipSnapdragon=$isFlagshipSnapdragon")
                if (isFlagshipSnapdragon && hasAuxNpu) {
                    tryNpu() || tryGpu() || tryCpu()
                } else {
                    tryGpu() || (isFlagshipSnapdragon && tryNpu()) || tryCpu()
                }
            }
        }

        if (success) return true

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
        callback: TokenListener
    ): Boolean {
        val jpeg = encodeJpeg(rgba, width, height)
        Log.i(TAG, "TEST_LITERT_IMAGE_BYTES ${width}x${height} jpeg=${jpeg.size}")
        return stream(prompt, jpeg, callback)
    }

    override fun streamInference(prompt: String, callback: TokenListener) {
        stream(prompt, null, callback)
    }

    private fun stream(prompt: String, imageJpeg: ByteArray?, callback: TokenListener): Boolean {
        val engine = activeEngine ?: throw InferenceException("LiteRtLlmEngine is not ready: activeEngine is null.")
        val conversation = activeConversation ?: run {
            Log.e(TAG, "Cannot stream inference: activeConversation is null")
            throw InferenceException("LiteRtLlmEngine is not ready: no active conversation.")
        }
        val config = activeConfig ?: EngineConfig()

        fun collectFromConversation(conv: Conversation): Boolean {
            var shouldContinue = true
            var receivedTokens = 0
            val text = prompt.ifBlank { "Describe this image." }
            val messages = if (imageJpeg == null) {
                conv.sendMessageAsync(text)
            } else {
                conv.sendMessageAsync(
                    Contents.of(
                        Content.ImageBytes(imageJpeg),
                        Content.Text(text)
                    )
                )
            }
            runBlocking(Dispatchers.IO) {
                messages.collect { message ->
                        if (shouldContinue) {
                            val piece = message.contents.contents
                                .filterIsInstance<Content.Text>()
                                .joinToString("") { it.text }
                            if (piece.isNotEmpty()) {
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
            return receivedTokens > 0
        }

        return try {
            collectFromConversation(conversation)
        } catch (e: Exception) {
            val isSamplerOrOpenClError = e.message?.contains("OpenCL", ignoreCase = true) == true ||
                    e.message?.contains("sampler", ignoreCase = true) == true
            if (isSamplerOrOpenClError) {
                Log.w(TAG, "GPU sampler encountered OpenCL error (${e.message}). Falling back to greedy decoding (topK=1)...")
                try {
                    val greedyConv = createConversationWithConfig(engine, config, topKOverride = 1)
                    try {
                        activeConversation?.close()
                    } catch (closeEx: Exception) {
                        Log.w(TAG, "Error closing previous conversation before fallback: ${closeEx.message}")
                    }
                    activeConversation = greedyConv
                    return collectFromConversation(greedyConv)
                } catch (fallbackEx: Exception) {
                    Log.e(TAG, "Greedy topK=1 fallback stream failed: ${fallbackEx.message}", fallbackEx)
                    throw InferenceException("LiteRT-LM stream failed on both custom and greedy sampler: ${fallbackEx.message}", fallbackEx)
                }
            }
            Log.e(TAG, "Exception during LiteRT-LM inference: ${e.message}", e)
            throw InferenceException("LiteRT-LM inference failed: ${e.message}", e)
        }
    }

    private fun encodeJpeg(rgba: ByteBuffer, width: Int, height: Int): ByteArray {
        if (width <= 0 || height <= 0) {
            throw InferenceException("Image size must be positive")
        }
        val pixels = width * height
        val src = rgba.duplicate()
        if (src.remaining() < pixels * 4) {
            throw InferenceException("RGBA byte count ${src.remaining()} is short for ${width}x${height}")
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

    private fun createConversationWithConfig(engine: Engine, params: EngineConfig, topKOverride: Int? = null): Conversation {
        return try {
            val topK = topKOverride ?: if (params.topK > 0) params.topK else 40
            val sampler = com.google.ai.edge.litertlm.SamplerConfig(
                topK,
                params.topP.toDouble(),
                params.temperature.toDouble(),
                0
            )
            val convConfig = com.google.ai.edge.litertlm.ConversationConfig(
                samplerConfig = sampler
            )
            engine.createConversation(convConfig)
        } catch (t: Throwable) {
            Log.w(TAG, "createConversation with custom SamplerConfig failed (${t.message}). Using default conversation.", t)
            engine.createConversation()
        }
    }

    override fun unload() {
        try {
            activeConversation?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing active LiteRT conversation", e)
        } finally {
            activeConversation = null
        }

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

    override fun isReady(): Boolean {
        return activeEngine != null && activeConversation != null
    }

    private fun resolveModelPath(fd: Int, params: EngineConfig): String? {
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
            val candidates = listOf(
                File("/sdcard/Documents/LLM Models", fileName),
                File(context.getExternalFilesDir(null), "models/$fileName"),
                File("/sdcard/Android/data/org.bindx.runtime/files/models", fileName)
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
