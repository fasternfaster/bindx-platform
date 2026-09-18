package org.bindx.runtime.engine

import android.content.Context
import android.util.Log

object EngineProvider {
    private const val TAG = "EngineProvider"

    fun getEngine(context: Context): InferenceEngine {
        val soc = HardwareAssetMatrix.getSocModel()
        val isSnapdragonFlagship = HardwareAssetMatrix.isSnapdragonFlagship(soc)

        if (isSnapdragonFlagship) {
            Log.i(TAG, "Hardware detected: Flagship Snapdragon ($soc). Returning CompositeInferenceEngine.")
            return CompositeInferenceEngine(context)
        }

        Log.i(TAG, "Hardware detected: Standard/universal SoC ($soc). Returning CompositeInferenceEngine with LlamaEngine fallback.")
        return CompositeInferenceEngine(context)
    }
}
