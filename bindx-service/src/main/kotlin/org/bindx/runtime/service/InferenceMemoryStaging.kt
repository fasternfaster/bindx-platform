package org.bindx.runtime.service

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.engine.ModalityResidencyPolicy
import org.bindx.runtime.engine.ModalityResidencySnapshot

/**
 * ENG-07.2 sequential staging: snapshot RAM and unload diffusion/LLM when needed.
 * Extracted from [InferencePipeline]. Behavior unchanged.
 */
internal class InferenceMemoryStaging(
    private val context: Context,
    private val app: BindXApplication,
) {
    private val TAG = "InferencePipeline"

    /** Snapshot ActivityManager memory for ENG-07.2 residency decisions. */
    private fun memorySnapshot(
        bytesToLoad: Long = 0L,
        otherResidentBytes: Long = 0L,
    ): ModalityResidencySnapshot {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        return ModalityResidencySnapshot(
            availMemBytes = memInfo.availMem,
            lowMemory = memInfo.lowMemory,
            bytesToLoad = bytesToLoad,
            otherResidentBytes = otherResidentBytes,
        )
    }

    private fun diffusionResidentBytes(): Long {
        var bytes = 0L
        if (app.qnnDiffusionPrepared) {
            try {
                if (app.qnnEngine.isDiffusionResident()) {
                    bytes += ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES
                }
            } catch (_: Exception) {}
        }
        try {
            if (app.sdEngine.isResident()) {
                bytes += ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES
            }
        } catch (_: Exception) {}
        return bytes
    }

    /**
     * ENG-07.2: unload QNN diffusion / sd.cpp only when free RAM cannot fit the next load.
     * Prefer co-residency when [ModalityResidencyPolicy] says KEEP.
     */
    fun releaseDiffusionMemoryIfNeeded(reason: String, bytesToLoad: Long = 0L) {
        val other = diffusionResidentBytes()
        if (other <= 0L) {
            Log.i(TAG, "Sequential staging: no diffusion resident ($reason)")
            return
        }
        val decision = ModalityResidencyPolicy.decide(
            memorySnapshot(bytesToLoad = bytesToLoad, otherResidentBytes = other),
        )
        // Safe fallback: always unload-before-load. availMem-based KEEP co-residency
        // under-counted peak LiteRT/GGUF load and LMKD-killed Hub+Spoke (adj 0).
        Log.i(
            TAG,
            "Sequential staging: diffusion decision=${decision.action} ($reason) ${decision.reason}; " +
                "forcing EVICT (safe unload-before-load)",
        )
        if (app.qnnDiffusionPrepared) {
            try {
                if (app.qnnEngine.isDiffusionResident()) {
                    Log.i(TAG, "Sequential staging: unloading QNN diffusion ($reason)")
                    app.qnnEngine.unloadDiffusionModel()
                }
            } catch (e: Exception) {
                Log.w(TAG, "QNN diffusion unload skipped ($reason): ${e.message}")
            }
        }
        try {
            if (app.sdEngine.isResident()) {
                Log.i(TAG, "Sequential staging: unloading sd.cpp ($reason)")
                app.sdEngine.unload()
            }
        } catch (e: Exception) {
            Log.w(TAG, "sd.cpp unload skipped ($reason): ${e.message}")
        }
    }

    /** ENG-07.2: unload resident LLM only when needed before TEXT_TO_IMAGE. */
    fun releaseLlmMemoryIfNeeded(reason: String, bytesToLoad: Long = 0L) {
        val llmResident = try {
            app.lifecycleManager.isModelLoaded.get()
        } catch (_: Exception) {
            false
        }
        if (!llmResident) {
            Log.i(TAG, "Sequential staging: no LLM resident ($reason)")
            return
        }
        val llmBytes = 1500L * 1024 * 1024
        val decision = ModalityResidencyPolicy.decide(
            memorySnapshot(bytesToLoad = bytesToLoad, otherResidentBytes = llmBytes),
        )
        // Safe fallback: always unload LLM before TEXT_TO_IMAGE (same LMKD rationale).
        Log.i(
            TAG,
            "Sequential staging: LLM decision=${decision.action} ($reason) ${decision.reason}; " +
                "forcing EVICT (safe unload-before-load)",
        )
        try {
            Log.i(TAG, "Sequential staging: unloading LLM ($reason)")
            app.workerProcessManager.getWorker()?.unloadActiveModel()
            app.lifecycleManager.evictModel()
        } catch (e: Exception) {
            Log.w(TAG, "Error evicting LLM ($reason): ${e.message}")
        }
    }
}
