package org.bindx.runtime.service

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.engine.ContextFitPlan
import org.bindx.runtime.engine.ContextFitPlanner
import org.bindx.runtime.engine.LoadPlan
import org.bindx.runtime.engine.MemoryBudget
import org.bindx.runtime.engine.ModalityEvictAction
import org.bindx.runtime.engine.ModalityResidencyPolicy
import org.bindx.runtime.engine.ModalityResidencySnapshot
import org.bindx.runtime.engine.PeakResourceInput
import org.bindx.runtime.engine.ResidencyEviction
import org.bindx.runtime.engine.ResidentModel
import org.bindx.runtime.engine.parseSwapBytes

/**
 * ENG-07.2 sequential staging: snapshot RAM and unload residents when a load needs room.
 * Text is kept longest ([ResidencyEviction], ENG-07.3).
 */
internal class InferenceMemoryStaging(
    private val context: Context,
    private val app: BindXApplication,
) {
    private val TAG = "InferencePipeline"

    companion object {
        /** Warm Piper/Kokoro ORT session, as in the ENG-07.2 footprint table. */
        const val TTS_RESIDENT_BYTES: Long = 80L * 1024 * 1024

        /** Warm Whisper / Sherpa STT session (heuristic, tiny/base class models). */
        const val STT_RESIDENT_BYTES: Long = 150L * 1024 * 1024

        /** Text model of unknown size. */
        const val TEXT_RESIDENT_FALLBACK_BYTES: Long = 1500L * 1024 * 1024
    }

    private fun residentBytes(kind: String): Long = when (kind) {
        ResidencyEviction.TEXT -> app.lifecycleManager.loadedModelSizeBytes.takeIf { it > 0 } ?: TEXT_RESIDENT_FALLBACK_BYTES
        ResidencyEviction.IMAGE -> ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES
        ResidencyEviction.TTS -> TTS_RESIDENT_BYTES
        ResidencyEviction.STT -> STT_RESIDENT_BYTES
        else -> throw IllegalArgumentException("Unknown resident kind $kind")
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
     * ENG-07.5: plan a cold text/vision load against its predicted peak. The previous LLM goes
     * first (this load replaces it anyway), then the idle image model, then TTS: a text turn
     * that needs memory evicts the image rather than failing (ENG-07.3, text kept longest).
     * A [LoadPlan.Refuse] means the load would not fit even with everything evicted and must
     * not reach the worker.
     */
    fun planTextLoad(input: PeakResourceInput, ttsResidentModelId: String?): ContextFitPlan {
        val residents = buildList {
            if (app.lifecycleManager.isModelLoaded.get()) {
                add(ResidentModel(ResidencyEviction.TEXT, residentBytes(ResidencyEviction.TEXT)))
            }
            if (app.workerResidency.image.get()) {
                add(ResidentModel(ResidencyEviction.IMAGE, residentBytes(ResidencyEviction.IMAGE)))
            }
            if (ttsResidentModelId != null) add(ResidentModel(ResidencyEviction.TTS, TTS_RESIDENT_BYTES))
        }
        val fit = ContextFitPlanner.plan(input, budget(), residents)
        val plan = fit.plan
        Log.i(
            TAG,
            "ENG-07.5 load plan (estimate computed in the BindX daemon for the worker load; not a measurement of either process) " +
                "plan=${plan::class.simpleName} nCtx=${input.nCtx}->${fit.nCtx} ${plan.reason}",
        )
        if (residents.any { it.kind == "IMAGE" }) {
            val evictImage = plan is LoadPlan.Stage && plan.evict.any { it.kind == "IMAGE" }
            Log.i(TAG, "diffusion decision=${if (evictImage) "EVICT" else "KEEP"}")
        }
        if (plan is LoadPlan.Stage) {
            Log.i(TAG, "TEST_KEEP_WARM_EVICT order=${plan.evict.joinToString(",") { it.kind }} reason=text load ${plan.reason}")
            plan.evict.forEach {
                Log.i(TAG, "Sequential staging: unloading ${it.kind} (ENG-07.5 plan)")
                app.lifecycleManager.evictKind(it.kind)
            }
        }
        return fit
    }

    /**
     * ENG-07.2 / ENG-07.3: make room before TEXT_TO_IMAGE. Other residents go in
     * [ResidencyEviction.ORDER] (STT, TTS, then text), each only while a fresh snapshot says the
     * diffusion load does not fit; text goes only when the others were not enough. EVICT means
     * the text model was unloaded.
     */
    fun stageForImage(reason: String, bytesToLoad: Long): ModalityEvictAction {
        val others = ResidencyEviction.ordered(app.lifecycleManager.residentKinds() - ResidencyEviction.IMAGE)
        if (others.isEmpty()) {
            Log.i(TAG, "Sequential staging: nothing else resident ($reason)")
            return ModalityEvictAction.KEEP
        }
        var textEvicted = false
        for (kind in others) {
            val snap = memorySnapshot(bytesToLoad = bytesToLoad, otherResidentBytes = residentBytes(kind))
            val decision = ModalityResidencyPolicy.decide(snap)
            Log.i(TAG, "Sequential staging: $kind decision=${decision.action} ($reason) ${decision.reason}")
            if (decision.action == ModalityEvictAction.KEEP) break
            val numbers = "availMem=${snap.availMemBytes shr 20} MB headroom=" +
                "${ModalityResidencyPolicy.targetHeadroom(snap.totalMemBytes) shr 20} MB need=${bytesToLoad shr 20} MB " +
                "resident=${residentBytes(kind) shr 20} MB low=${snap.lowMemory}"
            Log.i(TAG, "TEST_KEEP_WARM_EVICT order=$kind reason=$reason $numbers")
            if (kind == ResidencyEviction.TEXT) {
                Log.i(TAG, "TEST_KEEP_WARM_EVICT_TEXT_FOR_IMAGE $numbers")
                textEvicted = true
            }
            app.lifecycleManager.evictKind(kind)
        }
        return if (textEvicted) ModalityEvictAction.EVICT else ModalityEvictAction.KEEP
    }
}
