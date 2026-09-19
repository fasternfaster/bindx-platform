package org.bindx.runtime.engine

import android.content.Context
import android.util.Log

class CompositeInferenceEngine(
    private val context: Context,
    val llamaEngine: LlamaEngine = LlamaEngine(context),
    val qnnEngine: QnnEngine = QnnEngine(context),
    val liteRtLlmEngine: LiteRtLlmEngine = LiteRtLlmEngine(context)
) : InferenceEngine {

    companion object {
        private const val TAG = "CompositeInference"
    }

    @Volatile
    var activeEngine: InferenceEngine = llamaEngine
        private set

    val activeEngineName: String
        get() = when (activeEngine) {
            liteRtLlmEngine -> "LiteRT-LM (${liteRtLlmEngine.getActiveBackendName()})"
            qnnEngine -> "QNN HTP NPU"
            else -> "CPU"
        }

    override fun loadModel(fd: Int, fileSize: Long, params: EngineConfig): Boolean {
        // Unload any currently active engine first
        activeEngine.unload()

        val isSnapdragonFlagship = HardwareAssetMatrix.isSnapdragonFlagship()

        val isLiteRtBundle = params.modelFormat == ModelFormat.LITERT_BUNDLE ||
                (params.modelUri?.endsWith(".litertlm", ignoreCase = true) == true) ||
                (params.modelUri?.endsWith(".tflite", ignoreCase = true) == true)

        if (isLiteRtBundle) {
            Log.i(TAG, "Routing model to LiteRtLlmEngine (.litertlm bundle)")
            val loaded = liteRtLlmEngine.loadModel(fd, fileSize, params)
            if (loaded) {
                activeEngine = liteRtLlmEngine
                return true
            }
            Log.e(TAG, "LiteRtLlmEngine loadModel failed for .litertlm bundle.")
            return false
        }

        val isSerializedBin = params.modelFormat == ModelFormat.QNN_SERIALIZED_BIN ||
                (params.modelUri?.endsWith(".bin", ignoreCase = true) == true) ||
                (params.modelUri?.endsWith(".serialized.bin", ignoreCase = true) == true)

        if (isSerializedBin) {
            if (isSnapdragonFlagship && qnnEngine.isAvailable()) {
                Log.i(TAG, "Routing model to QnnEngine (Snapdragon flagship + serialized bin)")
                val loaded = qnnEngine.loadModel(fd, fileSize, params)
                if (loaded) {
                    activeEngine = qnnEngine
                    return true
                }
                Log.e(TAG, "QnnEngine loadModel failed for serialized binary. Refusing LlamaEngine CPU fallback.")
                return false
            } else {
                Log.e(TAG, "QnnEngine not available or not Snapdragon flagship for serialized binary. Refusing LlamaEngine CPU fallback.")
                return false
            }
        }

        Log.i(TAG, "Routing model to universal LlamaEngine (GGUF or CPU fallback)")
        val loaded = llamaEngine.loadModel(fd, fileSize, params)
        activeEngine = llamaEngine
        return loaded
    }

    override fun streamInference(prompt: String, callback: TokenListener) {
        activeEngine.streamInference(prompt, callback)
    }

    override fun unload() {
        liteRtLlmEngine.unload()
        qnnEngine.unload()
        llamaEngine.unload()
    }

    override fun isReady(): Boolean {
        return activeEngine.isReady()
    }
}
