package org.bindx.runtime.engine

import android.content.Context
import android.util.Log

class CompositeInferenceEngine(
    private val context: Context,
    val llamaEngine: LlamaEngine = LlamaEngine(context),
    val qnnEngine: QnnEngine = QnnEngine(context),
    val genieXEngine: GenieXEngine = GenieXEngine(context)
) : InferenceEngine {

    companion object {
        private const val TAG = "CompositeInference"
    }

    @Volatile
    var activeEngine: InferenceEngine = llamaEngine
        private set

    val activeEngineName: String
        get() = when (activeEngine) {
            genieXEngine -> "GenieX NPU (HTP)"
            qnnEngine -> "QNN HTP NPU"
            else -> "CPU"
        }

    override fun loadModel(fd: Int, fileSize: Long, params: EngineConfig): Boolean {
        // Unload any currently active engine first
        activeEngine.unload()

        val isSnapdragonFlagship = HardwareAssetMatrix.isSnapdragonFlagship()
        val isGenieBundle = params.modelFormat == ModelFormat.GENIE_BUNDLE ||
                (params.modelUri?.contains("genie_config.json", ignoreCase = true) == true) ||
                (params.modelUri?.contains("geniex", ignoreCase = true) == true) ||
                (params.modelUri?.contains("qwen3_4b", ignoreCase = true) == true)

        val isSerializedBin = params.modelFormat == ModelFormat.QNN_SERIALIZED_BIN ||
                (params.modelUri?.endsWith(".bin", ignoreCase = true) == true) ||
                (params.modelUri?.endsWith(".serialized.bin", ignoreCase = true) == true)

        if (isGenieBundle) {
            if (isSnapdragonFlagship && genieXEngine.isAvailable()) {
                Log.i(TAG, "Routing GENIE_BUNDLE to GenieXEngine (Snapdragon flagship Hexagon NPU)")
                try {
                    val loaded = genieXEngine.loadModel(fd, fileSize, params)
                    if (loaded) {
                        activeEngine = genieXEngine
                        return true
                    }
                    throw InferenceException("GenieXEngine returned false for GENIE_BUNDLE. Refusing LlamaEngine fallback.")
                } catch (e: InferenceException) {
                    Log.e(TAG, "GenieXEngine loadModel failed: ${e.message}", e)
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "GenieXEngine loadModel threw unexpected error: ${e.message}", e)
                    throw InferenceException("Failed to load GENIE_BUNDLE into GenieXEngine: ${e.message}", e)
                }
            } else {
                val err = "GenieXEngine not available or device is not Snapdragon flagship for GENIE_BUNDLE. Refusing LlamaEngine CPU fallback."
                Log.e(TAG, err)
                throw InferenceException(err)
            }
        }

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
        genieXEngine.unload()
        qnnEngine.unload()
        llamaEngine.unload()
    }

    override fun isReady(): Boolean {
        return activeEngine.isReady()
    }
}
