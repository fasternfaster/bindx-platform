package org.bindx.runtime.engine

/**
 * Smart peak-resource prediction and load planning (`ENG-07.5`).
 *
 * [PeakResourcePredictor] estimates the peak RAM of one model + accelerator + context combo,
 * including cached binaries that the combo loads. [LoadPlanner] compares that peak against the
 * dynamic headroom budget (`ENG-07.2`) and either loads, stages (evicts residents first), or
 * refuses the load so the service never loads into an LMK kill.
 */
enum class LoadAccelerator { CPU, GPU, NPU }

data class PeakResourceInput(
    val weightBytes: Long,
    val accelerator: LoadAccelerator,
    /** Context tokens the engine allocates KV for. 0 for models without a KV cache. */
    val nCtx: Int = 0,
    val hasKvCache: Boolean = true,
    /** Paired vision projector (mmproj) loaded beside the weights. */
    val hasProjector: Boolean = false,
    /** Cached binaries this combo maps at load (LiteRT OpenCL/NPU program caches, QNN context bins). */
    val cachedBinaryBytes: Long = 0L,
    /** Bounded GPU MoE expert cache in bytes (> 0 enables partial MoE streaming estimate). */
    val moeCacheBytes: Long = 0L,
    /** Non-expert resident weights (attention, router, shared layers, embeddings) when MoE streaming is on. */
    val residentNonExpertWeightBytes: Long = 0L,
)

data class PeakEstimate(
    val weightBytes: Long,
    val kvBytes: Long,
    val workspaceBytes: Long,
    val projectorBytes: Long,
    val cachedBinaryBytes: Long,
) {
    val totalBytes: Long get() = weightBytes + kvBytes + workspaceBytes + projectorBytes + cachedBinaryBytes

    /**
     * Every figure but weights and caches is a heuristic, never a measurement: kv is nCtx x ~56 KB per GB of
     * weight file per token (a dense full-attention model), so an SWA / shared-KV model such as Gemma 4 really
     * uses far less. The real KV size is in the worker log (llama_kv_cache ... size). The label says so.
     */
    fun describe(): String = "estimated peak=${mb(totalBytes)}MB (weights=${mb(weightBytes)} est.kv=${mb(kvBytes)} " +
        "est.workspace=${mb(workspaceBytes)} est.projector=${mb(projectorBytes)} caches=${mb(cachedBinaryBytes)})"
}

object PeakResourcePredictor {
    private const val MIB = 1024L * 1024L

    /** Unknown-size fallback for a text model. */
    const val DEFAULT_TEXT_WEIGHT_BYTES: Long = 1200L * MIB

    /**
     * fp16 KV per context token grows with model width and depth; across the GGUF/LiteRT roster
     * (Llama 3.2 1B ~32 KB/token at 0.7 GB, 3B ~112 KB/token at 2 GB) it is about 56 KB per GB of weights.
     */
    const val KV_BYTES_PER_TOKEN_PER_GB: Long = 56L * 1024L
    const val MIN_KV_BYTES_PER_TOKEN: Long = 16L * 1024L

    /** Typical mmproj size (CLIP/SigLIP projector, f16). */
    const val PROJECTOR_BYTES: Long = 600L * MIB

    /** Fixed runtime overhead plus a fraction of weights for activations/compute buffers per accelerator. */
    const val BASE_WORKSPACE_BYTES: Long = 64L * MIB

    /** Context length of the native coupled speech-out context (`k_speech_n_ctx`). */
    const val SPEECH_OUT_N_CTX: Int = 512

    /** Context length of the native live speech-in context (`k_live_asr_n_ctx`). */
    const val LIVE_ASR_N_CTX: Int = 1024

    /** Per-context compute buffer allowance when estimating an unopened auxiliary llama context. */
    const val AUXILIARY_COMPUTE_BUFFER_BYTES: Long = 32L * MIB

    /** Remaining RAM margin below which high text context leaves no comfortable room for concurrent modalities. */
    const val CONCURRENT_AUXILIARY_RESERVE_BYTES: Long = 300L * MIB

    fun workspaceRatio(accel: LoadAccelerator): Double = when (accel) {
        LoadAccelerator.CPU -> 0.10
        LoadAccelerator.GPU -> 0.25
        LoadAccelerator.NPU -> 0.15
    }

    fun kvBytesPerToken(weightBytes: Long): Long {
        val perToken = (weightBytes.toDouble() / (1024.0 * MIB) * KV_BYTES_PER_TOKEN_PER_GB).toLong()
        return maxOf(perToken, MIN_KV_BYTES_PER_TOKEN)
    }

    /** Estimates KV (plus optional compute buffer) for one context of [nCtx] tokens. */
    fun estimateContextBytes(
        weightBytes: Long,
        nCtx: Int,
        includeComputeBuffer: Boolean = true,
    ): Long {
        if (nCtx <= 0) return 0L
        val weights = weightBytes.takeIf { it > 0L } ?: DEFAULT_TEXT_WEIGHT_BYTES
        val kv = nCtx.toLong() * kvBytesPerToken(weights)
        val compute = if (includeComputeBuffer) AUXILIARY_COMPUTE_BUFFER_BYTES else 0L
        return kv + compute
    }

    fun estimate(input: PeakResourceInput): PeakEstimate {
        val rawWeights = input.weightBytes.takeIf { it > 0 } ?: DEFAULT_TEXT_WEIGHT_BYTES
        val moeStreaming = input.moeCacheBytes > 0L
        val weights = if (moeStreaming) {
            val nonExpert = if (input.residentNonExpertWeightBytes > 0L) {
                input.residentNonExpertWeightBytes
            } else {
                minOf(rawWeights, 2000L * MIB)
            }
            nonExpert + input.moeCacheBytes
        } else {
            rawWeights
        }
        val rawKv = if (input.hasKvCache && input.nCtx > 0) input.nCtx.toLong() * kvBytesPerToken(weights) else 0L
        val kv = if (moeStreaming) rawKv / 2L else rawKv
        val workspace = BASE_WORKSPACE_BYTES + (weights * workspaceRatio(input.accelerator)).toLong()
        return PeakEstimate(
            weightBytes = weights,
            kvBytes = kv,
            workspaceBytes = workspace,
            projectorBytes = if (input.hasProjector) PROJECTOR_BYTES else 0L,
            cachedBinaryBytes = input.cachedBinaryBytes.coerceAtLeast(0L),
        )
    }
}

/** A model currently resident that the planner may evict to make room. */
data class ResidentModel(val kind: String, val bytes: Long)

data class MemoryBudget(
    val availMemBytes: Long,
    val totalMemBytes: Long,
    val lowMemory: Boolean,
    /** Free swap in bytes. Negative means not measured, and the swap line is not applied. */
    val swapFreeBytes: Long = -1L,
    val swapTotalBytes: Long = -1L,
) {
    /** False when ActivityManager gave no reading (totalMem 0); the planner cannot judge fit. */
    val measured: Boolean get() = totalMemBytes > 0L

    /** True when both swap lines were read. */
    val swapMeasured: Boolean get() = swapTotalBytes > 0L && swapFreeBytes >= 0L

    /**
     * Bytes a new load may commit while `lowMemory` is false, before subtracting residents
     * that stay. This is total RAM minus headroom. A short `availMem` reading, and free swap
     * already under the lmkd line, do not lower it. The allocation is what makes Android
     * reclaim cached apps. Swap figures stay in the plan log.
     */
    fun commitCeiling(headroom: Long): Long = totalMemBytes - headroom

    fun swapNote(): String {
        if (!swapMeasured) return ""
        val lowLine = swapTotalBytes * LMK_SWAP_FREE_LOW_PERCENT / 100L
        return " swapFree=${mb(swapFreeBytes)}MB lowSwap=${mb(lowLine)}MB"
    }
}

sealed class LoadPlan {
    abstract val reason: String

    data class Load(override val reason: String) : LoadPlan()

    /** Evict [evict] in order, then load. */
    data class Stage(val evict: List<ResidentModel>, override val reason: String) : LoadPlan()

    /** The load cannot fit even with every resident evicted. */
    data class Refuse(val evict: List<ResidentModel>, override val reason: String) : LoadPlan()
}

/**
 * Free swap lmkd keeps before it will kill a perceptible process (oom_score_adj 200,
 * including a foreground-service inference worker) once the min watermark is also breached.
 * On the Galaxy S25 this line is 55% of swap: 3,460,296 kB of 6,291,452 kB, computed in pages.
 * `ro.slmk.swap_free_low_percentage` is 10 on that phone and does not match the kill.
 */
const val LMK_SWAP_FREE_LOW_PERCENT: Int = 55

/** SwapFree and SwapTotal from `/proc/meminfo`, in bytes. `-1` to `-1` when either line is missing. */
fun parseSwapBytes(meminfo: String): Pair<Long, Long> {
    var freeKb = -1L
    var totalKb = -1L
    for (line in meminfo.lineSequence()) {
        val kb = line.substringAfter(':', "").trim().substringBefore(' ').toLongOrNull() ?: continue
        when {
            line.startsWith("SwapFree:") -> freeKb = kb
            line.startsWith("SwapTotal:") -> totalKb = kb
        }
    }
    if (freeKb < 0L || totalKb < 0L) return -1L to -1L
    return freeKb * 1024L to totalKb * 1024L
}

object LoadPlanner {
    /**
     * Residents are evicted in the given order (callers pass cheapest-to-reload first).
     * While `lowMemory` is false, permissible RAM is total RAM minus headroom. Free RAM and
     * free swap are logged and do not refuse the load; the worker is started so the OS can
     * reclaim cached apps. Under `lowMemory`, only `availMem` is counted.
     */
    fun plan(peak: PeakEstimate, budget: MemoryBudget, residents: List<ResidentModel>): LoadPlan {
        if (!budget.measured) {
            return LoadPlan.Load("no memory reading; ${peak.describe()}")
        }
        val headroom = ModalityResidencyPolicy.targetHeadroom(budget.totalMemBytes)
        val live = residents.filter { it.bytes > 0L }
        var permissible = if (budget.lowMemory) {
            budget.availMemBytes - headroom
        } else {
            budget.commitCeiling(headroom) - live.sumOf { it.bytes }
        }
        val need = peak.totalBytes
        val base = "${peak.describe()} avail=${mb(budget.availMemBytes)}MB total=${mb(budget.totalMemBytes)}MB headroom=${mb(headroom)}MB${budget.swapNote()}"
        if (budget.lowMemory) {
            // System already under pressure: free every resident before loading anything.
            permissible += live.sumOf { it.bytes }
            if (permissible < need) {
                return LoadPlan.Refuse(live, "$base lowMemory; permissible=${mb(permissible)}MB after evicting all residents; need ${mb(need)}MB")
            }
            return if (live.isEmpty()) {
                LoadPlan.Load("$base lowMemory, no residents; fits permissible=${mb(permissible)}MB")
            } else {
                LoadPlan.Stage(live, "$base lowMemory; evict ${live.joinToString { it.kind }} -> permissible=${mb(permissible)}MB")
            }
        }
        if (permissible >= need) {
            return LoadPlan.Load("$base fits permissible=${mb(permissible)}MB")
        }
        val evict = mutableListOf<ResidentModel>()
        for (r in live) {
            evict += r
            permissible += r.bytes
            if (permissible >= need) {
                return LoadPlan.Stage(evict.toList(), "$base evict ${evict.joinToString { it.kind }} -> permissible=${mb(permissible)}MB")
            }
        }
        return LoadPlan.Refuse(
            evict.toList(),
            "$base permissible=${mb(permissible)}MB after evicting all residents; need ${mb(need)}MB",
        )
    }

    /**
     * QNN diffusion beside a text or vision load (TTS-03.2).
     * [diffusionBytes] <= 0 means diffusion is not resident and the plan is [LoadPlan.Load].
     * [LoadPlan.Load] keeps it. [LoadPlan.Stage] or [LoadPlan.Refuse] means the text peak
     * does not fit beside it, so the caller evicts it.
     */
    fun planDiffusionCoResidency(
        text: PeakResourceInput,
        budget: MemoryBudget,
        diffusionBytes: Long,
    ): LoadPlan {
        if (diffusionBytes <= 0L) {
            return LoadPlan.Load("no diffusion resident; ${PeakResourcePredictor.estimate(text).describe()}")
        }
        return plan(PeakResourcePredictor.estimate(text), budget, listOf(ResidentModel("IMAGE", diffusionBytes)))
    }
}

/** Accelerator a text or vision load will actually run, for the peak estimate. */
fun textLoadAccelerator(format: ModelFormat, preference: AccelerationPreference): LoadAccelerator = when (format) {
    ModelFormat.QNN_SERIALIZED_BIN -> LoadAccelerator.NPU
    ModelFormat.TENSORFOLD -> LoadAccelerator.GPU

    ModelFormat.LITERT_BUNDLE -> when (preference) {
        AccelerationPreference.CPU_ONLY -> LoadAccelerator.CPU
        AccelerationPreference.PREFER_NPU -> LoadAccelerator.NPU
        else -> LoadAccelerator.GPU
    }

    // GGUF: OpenCL only on GPU, Hexagon HTP only on NPU. Auto stays CPU.
    ModelFormat.GGUF -> when (preference) {
        AccelerationPreference.PREFER_GPU -> LoadAccelerator.GPU
        AccelerationPreference.PREFER_NPU -> LoadAccelerator.NPU
        else -> LoadAccelerator.CPU
    }

    else -> LoadAccelerator.CPU
}

/** Plan result plus the context window the load will actually use (ENG-07.5.2). */
data class ContextFitPlan(
    val plan: LoadPlan,
    val nCtx: Int,
    val droppedModalities: List<String> = emptyList(),
    val tightForCoResidency: Boolean = false,
)

object ContextFitPlanner {
    const val MIN_CONTEXT_TOKENS: Int = 512

    /**
     * Serial staging before context cuts: first plan at the asked context (evicting residents as needed).
     * Only when even a fully staged load cannot fit, shrink the context by just enough KV to fit, never
     * below [MIN_CONTEXT_TOKENS]. The caller must ack any shrink (ENG-07.5.1).
     */
    fun plan(input: PeakResourceInput, budget: MemoryBudget, residents: List<ResidentModel>): ContextFitPlan {
        val first = LoadPlanner.plan(PeakResourcePredictor.estimate(input), budget, residents)
        if (first !is LoadPlan.Refuse || !input.hasKvCache || input.nCtx <= MIN_CONTEXT_TOKENS) {
            return finishPlan(input, budget, residents, first, input.nCtx)
        }
        val peak = PeakResourcePredictor.estimate(input)
        val headroom = ModalityResidencyPolicy.targetHeadroom(budget.totalMemBytes)
        val kept = residents.filter { it.bytes > 0 }.sumOf { it.bytes }
        val permissibleAllStaged = if (budget.lowMemory) {
            budget.availMemBytes - headroom + kept
        } else {
            budget.commitCeiling(headroom)
        }
        val perToken = PeakResourcePredictor.kvBytesPerToken(peak.weightBytes)
        val fixed = peak.totalBytes - peak.kvBytes
        val fitTokens = ((permissibleAllStaged - fixed) / perToken).coerceAtMost(input.nCtx.toLong()).toInt()
        if (fitTokens < MIN_CONTEXT_TOKENS) {
            return finishPlan(
                input,
                budget,
                residents,
                LoadPlan.Refuse(first.evict, "${first.reason}; even $MIN_CONTEXT_TOKENS context tokens do not fit"),
                input.nCtx,
            )
        }
        val shrunk = input.copy(nCtx = fitTokens)
        val shrunkPlan = LoadPlanner.plan(PeakResourcePredictor.estimate(shrunk), budget, residents)
        return finishPlan(shrunk, budget, residents, shrunkPlan, fitTokens)
    }

    private fun finishPlan(
        input: PeakResourceInput,
        budget: MemoryBudget,
        residents: List<ResidentModel>,
        plan: LoadPlan,
        nCtx: Int,
    ): ContextFitPlan {
        val dropped = (plan as? LoadPlan.Stage)?.evict?.map { it.kind }.orEmpty()
        val tight = if (!budget.measured || plan is LoadPlan.Refuse) {
            budget.measured && plan is LoadPlan.Refuse
        } else {
            val peak = PeakResourcePredictor.estimate(input)
            val headroom = ModalityResidencyPolicy.targetHeadroom(budget.totalMemBytes)
            val evictedSet = dropped.toSet()
            val live = residents.filter { it.bytes > 0L }
            val permissibleAfterEvict = if (budget.lowMemory) {
                val freedBytes = live.filter { it.kind in evictedSet }.sumOf { it.bytes }
                budget.availMemBytes - headroom + freedBytes
            } else {
                val stayingBytes = live.filter { it.kind !in evictedSet }.sumOf { it.bytes }
                budget.commitCeiling(headroom) - stayingBytes
            }
            peak.totalBytes > permissibleAfterEvict - PeakResourcePredictor.CONCURRENT_AUXILIARY_RESERVE_BYTES
        }
        return ContextFitPlan(plan = plan, nCtx = nCtx, droppedModalities = dropped, tightForCoResidency = tight)
    }

    /** Tokens dropped after each pre-token worker death (ENG-07.5.3). */
    const val LMKD_CONTEXT_STEP: Int = 2048

    /**
     * Next context after a text or vision worker dies before any token.
     * Drops [LMKD_CONTEXT_STEP], and uses [MIN_CONTEXT_TOKENS] when that result would be lower.
     * Null when [diedAt] is already at the floor, so the same window is not tried again.
     */
    fun contextAfterLmkdDeath(diedAt: Int): Int? {
        if (diedAt <= MIN_CONTEXT_TOKENS) return null
        val next = diedAt - LMKD_CONTEXT_STEP
        return if (next < MIN_CONTEXT_TOKENS) MIN_CONTEXT_TOKENS else next
    }
}

/**
 * Multi-context memory admission for auxiliary streams (`STT`, `TTS`) running beside a resident
 * text LLM (`GAP-IPC-03`).
 */
object ContextAdmissionPlanner {
    fun residentTextBytes(
        weightBytes: Long,
        loadedNCtx: Int,
        snapshot: ResidentContextSnapshot,
        fallbackBytes: Long,
    ): Long {
        val baseWeights = maxOf(weightBytes, snapshot.modelBytes).takeIf { it > 0L } ?: fallbackBytes
        val contextBytes = when {
            snapshot.contexts.isNotEmpty() -> snapshot.totalContextBytes
            loadedNCtx > 0 -> PeakResourcePredictor.estimateContextBytes(baseWeights, loadedNCtx, includeComputeBuffer = false)
            else -> 0L
        }
        return baseWeights + contextBytes
    }

    fun planAuxiliaryAdmission(
        modality: String,
        candidateBytes: Long,
        candidateThreads: Int,
        budget: MemoryBudget,
        committedResidents: List<ResidentModel>,
        isPreload: Boolean,
        residentTextNCtx: Int = 0,
    ): StreamAdmission {
        if (!budget.measured) {
            return StreamAdmission.Admit("no memory reading; admitting $modality (threads=$candidateThreads)")
        }
        if (candidateBytes <= 0L) {
            return StreamAdmission.Admit("$modality context already resident (threads=$candidateThreads)")
        }
        val headroom = ModalityResidencyPolicy.targetHeadroom(budget.totalMemBytes)
        val committed = committedResidents.filter { it.bytes > 0L }.sumOf { it.bytes }
        val permissible = if (budget.lowMemory) {
            budget.availMemBytes - headroom
        } else {
            budget.commitCeiling(headroom) - committed
        }
        if (permissible >= candidateBytes) {
            return StreamAdmission.Admit(
                "$modality fits (need=${mb(candidateBytes)}MB threads=$candidateThreads committed=${mb(committed)}MB permissible=${mb(permissible)}MB)",
            )
        }
        val ctxText = if (residentTextNCtx > 0) " (${residentTextNCtx}-token text context)" else ""
        val availMb = mb(permissible.coerceAtLeast(0L))
        val needMb = mb(candidateBytes)
        return if (isPreload) {
            StreamAdmission.SkipPreload(
                "Skipped automatic $modality preload: resident text model$ctxText leaves ${availMb}MB < ${needMb}MB needed for concurrent $modality.",
            )
        } else {
            StreamAdmission.Refuse(
                "Not enough memory to open concurrent $modality context beside resident text model$ctxText (need ${needMb}MB, available ${availMb}MB). Lower the text context window or unload the text model first.",
            )
        }
    }
}

private fun mb(bytes: Long): Long = bytes / (1024L * 1024L)
