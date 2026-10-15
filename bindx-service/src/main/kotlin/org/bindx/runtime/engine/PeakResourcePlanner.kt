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
)

data class PeakEstimate(
    val weightBytes: Long,
    val kvBytes: Long,
    val workspaceBytes: Long,
    val projectorBytes: Long,
    val cachedBinaryBytes: Long,
) {
    val totalBytes: Long get() = weightBytes + kvBytes + workspaceBytes + projectorBytes + cachedBinaryBytes

    fun describe(): String =
        "peak=${mb(totalBytes)}MB (weights=${mb(weightBytes)} kv=${mb(kvBytes)} workspace=${mb(workspaceBytes)} " +
            "projector=${mb(projectorBytes)} caches=${mb(cachedBinaryBytes)})"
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
    fun workspaceRatio(accel: LoadAccelerator): Double = when (accel) {
        LoadAccelerator.CPU -> 0.10
        LoadAccelerator.GPU -> 0.25
        LoadAccelerator.NPU -> 0.15
    }

    fun kvBytesPerToken(weightBytes: Long): Long {
        val perToken = (weightBytes.toDouble() / (1024.0 * MIB) * KV_BYTES_PER_TOKEN_PER_GB).toLong()
        return maxOf(perToken, MIN_KV_BYTES_PER_TOKEN)
    }

    fun estimate(input: PeakResourceInput): PeakEstimate {
        val weights = input.weightBytes.takeIf { it > 0 } ?: DEFAULT_TEXT_WEIGHT_BYTES
        val kv = if (input.hasKvCache && input.nCtx > 0) input.nCtx.toLong() * kvBytesPerToken(weights) else 0L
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
) {
    /** False when ActivityManager gave no reading (totalMem 0); the planner cannot judge fit. */
    val measured: Boolean get() = totalMemBytes > 0L
}

sealed class LoadPlan {
    abstract val reason: String

    data class Load(override val reason: String) : LoadPlan()

    /** Evict [evict] in order, then load. */
    data class Stage(val evict: List<ResidentModel>, override val reason: String) : LoadPlan()

    /** The load cannot fit even with every resident evicted. */
    data class Refuse(val evict: List<ResidentModel>, override val reason: String) : LoadPlan()
}

object LoadPlanner {
    /**
     * Residents are evicted in the given order (callers pass cheapest-to-reload first). Freed bytes
     * from evicted residents count toward the budget, since `availMem` excludes them while resident.
     */
    fun plan(peak: PeakEstimate, budget: MemoryBudget, residents: List<ResidentModel>): LoadPlan {
        if (!budget.measured) {
            return LoadPlan.Load("no memory reading; ${peak.describe()}")
        }
        val headroom = ModalityResidencyPolicy.targetHeadroom(budget.totalMemBytes)
        var permissible = budget.availMemBytes - headroom
        val need = peak.totalBytes
        val base = "${peak.describe()} avail=${mb(budget.availMemBytes)}MB headroom=${mb(headroom)}MB"
        val live = residents.filter { it.bytes > 0L }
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
}

/** Plan result plus the context window the load will actually use (ENG-07.5.2). */
data class ContextFitPlan(val plan: LoadPlan, val nCtx: Int)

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
            return ContextFitPlan(first, input.nCtx)
        }
        val peak = PeakResourcePredictor.estimate(input)
        val headroom = ModalityResidencyPolicy.targetHeadroom(budget.totalMemBytes)
        val permissibleAllStaged = budget.availMemBytes - headroom + residents.filter { it.bytes > 0 }.sumOf { it.bytes }
        val perToken = PeakResourcePredictor.kvBytesPerToken(peak.weightBytes)
        val fixed = peak.totalBytes - peak.kvBytes
        val fitTokens = ((permissibleAllStaged - fixed) / perToken).coerceAtMost(input.nCtx.toLong()).toInt()
        if (fitTokens < MIN_CONTEXT_TOKENS) {
            return ContextFitPlan(
                LoadPlan.Refuse(first.evict, "${first.reason}; even $MIN_CONTEXT_TOKENS context tokens do not fit"),
                input.nCtx,
            )
        }
        val shrunk = input.copy(nCtx = fitTokens)
        return ContextFitPlan(LoadPlanner.plan(PeakResourcePredictor.estimate(shrunk), budget, residents), fitTokens)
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

private fun mb(bytes: Long): Long = bytes / (1024L * 1024L)