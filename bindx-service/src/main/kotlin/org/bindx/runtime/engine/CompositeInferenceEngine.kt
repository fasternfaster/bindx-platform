package org.bindx.runtime.engine

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import java.io.File

class CompositeInferenceEngine(
    private val context: Context,
    val llamaEngine: LlamaEngine = LlamaEngine(context),
    val qnnEngine: QnnEngine = QnnEngine(context),
    val liteRtLlmEngine: LiteRtLlmEngine = LiteRtLlmEngine(context),
    val tensorFoldEngine: TensorFoldEngine = TensorFoldEngine(context),
) : InferenceEngine {
    companion object {
        private const val TAG = "CompositeInference"
    }

    @Volatile
    var activeEngine: InferenceEngine = llamaEngine
        private set

    val activeEngineName: String
        get() =
            when (activeEngine) {
                tensorFoldEngine -> tensorFoldEngine.getActiveBackendName()
                liteRtLlmEngine -> "LiteRT-LM (${liteRtLlmEngine.getActiveBackendName()})"
                qnnEngine -> "QNN HTP NPU"
                else -> "CPU"
            }

    override fun loadModel(
        fd: Int,
        fileSize: Long,
        params: EngineConfig,
    ): Boolean {
        // Drop the previous text graph before the new weights are mapped. QNN diffusion
        // stays when LoadPlanner says this peak fits beside it (TTS-03.2).
        tensorFoldEngine.unload()
        liteRtLlmEngine.unload()
        llamaEngine.unload()
        releaseQnnBesideTextLoad(fileSize, params)

        val isSnapdragonFlagship = HardwareAssetMatrix.isSnapdragonFlagship()

        if (params.modelFormat == ModelFormat.TENSORFOLD) {
            Log.i(TAG, "Routing model to TensorFoldEngine (Vulkan)")
            val loaded = tensorFoldEngine.loadModel(fd, fileSize, params)
            if (loaded) {
                activeEngine = tensorFoldEngine
                return true
            }
            Log.e(TAG, "TensorFoldEngine loadModel failed.")
            return false
        }

        val isLiteRtBundle =
            params.modelFormat == ModelFormat.LITERT_BUNDLE ||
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

        if (isSerializedBin(params)) {
            // releaseQnnBesideTextLoad already dropped diffusion: the HTP backend is exclusive.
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

    override fun streamInference(
        prompt: String,
        callback: TokenListener,
    ) {
        activeEngine.streamInference(prompt, callback)
    }

    override fun unload() {
        tensorFoldEngine.unload()
        liteRtLlmEngine.unload()
        qnnEngine.unloadLlm()
        llamaEngine.unload()
    }

    /**
     * QNN text and QNN diffusion cannot share the HTP backend, so a serialized-bin
     * text load always drops diffusion. Any other text load keeps diffusion when the
     * predicted peak fits beside it, and evicts it otherwise.
     */
    private fun releaseQnnBesideTextLoad(fileSize: Long, params: EngineConfig) {
        if (isSerializedBin(params)) {
            Log.i(TAG, "diffusion decision=EVICT QNN text graph cannot share the HTP backend")
            qnnEngine.unload()
            return
        }
        val diffusionUp = try {
            qnnEngine.isDiffusionResident()
        } catch (t: Throwable) {
            Log.w(TAG, "diffusion residency unknown (${t.message}); evicting")
            qnnEngine.unload()
            return
        }
        if (!diffusionUp) {
            qnnEngine.unloadLlm()
            return
        }
        val input = PeakResourceInput(
            weightBytes = fileSize,
            accelerator = textLoadAccelerator(params.modelFormat, params.accelerationPreference),
            nCtx = params.contextLength,
            hasProjector = !params.projectorUri.isNullOrBlank(),
        )
        val plan = LoadPlanner.planDiffusionCoResidency(
            input,
            readMemoryBudget(),
            ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES,
        )
        if (plan is LoadPlan.Load) {
            Log.i(TAG, "diffusion decision=KEEP ${plan.reason}")
            qnnEngine.unloadLlm()
        } else {
            Log.i(TAG, "diffusion decision=EVICT ${plan.reason}")
            qnnEngine.unload()
        }
    }

    private fun isSerializedBin(params: EngineConfig): Boolean = params.modelFormat == ModelFormat.QNN_SERIALIZED_BIN ||
        params.modelUri?.endsWith(".bin", ignoreCase = true) == true ||
        params.modelUri?.endsWith(".serialized.bin", ignoreCase = true) == true

    private fun readMemoryBudget(): MemoryBudget {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val (swapFree, swapTotal) = runCatching {
            parseSwapBytes(File("/proc/meminfo").readText())
        }.getOrDefault(-1L to -1L)
        return MemoryBudget(memInfo.availMem, memInfo.totalMem, memInfo.lowMemory, swapFree, swapTotal)
    }

    override fun isReady(): Boolean = activeEngine.isReady()
}
