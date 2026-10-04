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
            totalMemBytes = memInfo.totalMem,
            lowMemory = memInfo.lowMemory,
            bytesToLoad = bytesToLoad,
            otherResidentBytes = otherResidentBytes,
        )
    }

    private fun diffusionResidentBytes(): Long {
        return if (app.workerResidency.image.get()) {
            ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES
        } else {
            0L
        }
    }

    /**
     * ENG-07.2: unload QNN diffusion / sd.cpp only when free RAM cannot fit the next load.
     * Preserves co-residency when [ModalityResidencyPolicy] returns KEEP.
     */
    fun releaseDiffusionMemoryIfNeeded(reason: String, bytesToLoad: Long = 0L): org.bindx.runtime.engine.ModalityEvictAction {
        val other = diffusionResidentBytes()
        if (other <= 0L) {
            Log.i(TAG, "Sequential staging: no diffusion resident ($reason)")
            return org.bindx.runtime.engine.ModalityEvictAction.KEEP
        }
        val decision = ModalityResidencyPolicy.decide(
            memorySnapshot(bytesToLoad = bytesToLoad, otherResidentBytes = other),
        )
        Log.i(
            TAG,
            "Sequential staging: diffusion decision=${decision.action} ($reason) ${decision.reason}",
        )
        if (decision.action == org.bindx.runtime.engine.ModalityEvictAction.EVICT) {
            try {
                Log.i(TAG, "Sequential staging: unloading diffusion ($reason)")
                app.workerProcessManager.getWorker()?.unloadResident("IMAGE")
            } catch (e: Exception) {
                Log.w(TAG, "diffusion unload skipped ($reason): ${e.message}")
            }
            app.workerResidency.clearKind("IMAGE")
        }
        return decision.action
    }

    /** ENG-07.2: unload resident LLM only when needed before TEXT_TO_IMAGE. */
    fun releaseLlmMemoryIfNeeded(reason: String, bytesToLoad: Long = 0L): org.bindx.runtime.engine.ModalityEvictAction {
        val llmResident = try {
            app.lifecycleManager.isModelLoaded.get()
        } catch (_: Exception) {
            false
        }
        if (!llmResident) {
            Log.i(TAG, "Sequential staging: no LLM resident ($reason)")
            return org.bindx.runtime.engine.ModalityEvictAction.KEEP
        }
        val llmBytes = app.lifecycleManager.loadedModelSizeBytes.takeIf { it > 0 } ?: (1500L * 1024 * 1024)
        val decision = ModalityResidencyPolicy.decide(
            memorySnapshot(bytesToLoad = bytesToLoad, otherResidentBytes = llmBytes),
        )
        Log.i(
            TAG,
            "Sequential staging: LLM decision=${decision.action} ($reason) ${decision.reason}",
        )
        if (decision.action == org.bindx.runtime.engine.ModalityEvictAction.EVICT) {
            try {
                Log.i(TAG, "Sequential staging: unloading LLM ($reason)")
                app.workerProcessManager.getWorker()?.unloadResident("TEXT")
                app.lifecycleManager.evictModel()
            } catch (e: Exception) {
                Log.w(TAG, "Error evicting LLM ($reason): ${e.message}")
            }
        }
        return decision.action
    }
}
