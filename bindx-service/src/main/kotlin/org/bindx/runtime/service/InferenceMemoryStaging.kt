package org.bindx.runtime.service

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.engine.ContextFitPlan
import org.bindx.runtime.engine.ContextFitPlanner
import org.bindx.runtime.engine.LoadPlan
import org.bindx.runtime.engine.MemoryBudget
import org.bindx.runtime.engine.ModalityResidencyPolicy
import org.bindx.runtime.engine.ModalityResidencySnapshot
import org.bindx.runtime.engine.PeakResourceInput
import org.bindx.runtime.engine.ResidentModel
import org.bindx.runtime.engine.parseSwapBytes

/**
 * ENG-07.2 sequential staging: snapshot RAM and unload diffusion/LLM when needed.
 * Extracted from [InferencePipeline]. Behavior unchanged.
 */
internal class InferenceMemoryStaging(
    private val context: Context,
    private val app: BindXApplication,
) {
    private val TAG = "InferencePipeline"

    companion object {
        /** Warm Piper/Kokoro ORT session, as in the ENG-07.2 footprint table. */
        const val TTS_RESIDENT_BYTES: Long = 80L * 1024 * 1024
    }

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

    private fun budget(): MemoryBudget {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val (swapFree, swapTotal) = runCatching {
            parseSwapBytes(java.io.File("/proc/meminfo").readText())
        }.getOrDefault(-1L to -1L)
        return MemoryBudget(memInfo.availMem, memInfo.totalMem, memInfo.lowMemory, swapFree, swapTotal)
    }

    /**
     * ENG-07.5: plan a cold text/vision load against its predicted peak. Residents are evicted
     * TTS, then the previous LLM, then QNN diffusion, so diffusion is last: this load replaces
     * the text graph, and diffusion stays when the peak still fits beside it (TTS-03.2).
     * A [LoadPlan.Refuse] means the load would not fit even with everything evicted and must
     * not reach the worker.
     */
    fun planTextLoad(input: PeakResourceInput, ttsResidentModelId: String?): ContextFitPlan {
        val residents = buildList {
            if (ttsResidentModelId != null) add(ResidentModel("TTS", TTS_RESIDENT_BYTES))
            val llmLoaded = runCatching { app.lifecycleManager.isModelLoaded.get() }.getOrDefault(false)
            if (llmLoaded) {
                add(ResidentModel("TEXT", app.lifecycleManager.loadedModelSizeBytes.takeIf { it > 0 } ?: (1500L * 1024 * 1024)))
            }
            if (app.workerResidency.image.get()) add(ResidentModel("IMAGE", ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES))
        }
        val fit = ContextFitPlanner.plan(input, budget(), residents)
        val plan = fit.plan
        Log.i(TAG, "ENG-07.5 load plan=${plan::class.simpleName} nCtx=${input.nCtx}->${fit.nCtx} ${plan.reason}")
        if (residents.any { it.kind == "IMAGE" }) {
            val evictImage = plan is LoadPlan.Stage && plan.evict.any { it.kind == "IMAGE" }
            Log.i(TAG, "diffusion decision=${if (evictImage) "EVICT" else "KEEP"}")
        }
        if (plan is LoadPlan.Stage) plan.evict.forEach { evictResident(it.kind) }
        return fit
    }

    private fun evictResident(kind: String) {
        try {
            Log.i(TAG, "Sequential staging: unloading $kind (ENG-07.5 plan)")
            app.workerProcessManager.getWorker()?.unloadResident(kind)
            when (kind) {
                "TEXT" -> app.lifecycleManager.evictModel()
                else -> app.workerResidency.clearKind(kind)
            }
        } catch (e: Exception) {
            Log.w(TAG, "$kind unload skipped (ENG-07.5 plan): ${e.message}")
        }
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
