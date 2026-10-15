package org.bindx.runtime.engine

import java.io.File

/**
 * Whether the inpaint UNet stays mapped between image turns (ENG-07).
 *
 * Hold only when the folder is under the 4 GB per-model limit and the ENG-07.5 peak of the
 * UNet plus the largest other stage still fits. Memory trim, hard thermal throttle, and low
 * battery release it. The idle timer lives on [WarmGraphHold], not here.
 *
 * Thermal eviction starts at CRITICAL. A finished NPU turn commonly sits at MODERATE or
 * SEVERE from its own heat, and that must not drop the session the next turn reuses.
 */
object UNetWarmPolicy {
    const val PER_MODEL_FOLDER_LIMIT_BYTES: Long = 4L * 1024L * 1024L * 1024L

    /** [android.os.PowerManager.THERMAL_STATUS_CRITICAL]. */
    const val THERMAL_STATUS_CRITICAL: Int = 4

    /** [android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW]. */
    const val TRIM_MEMORY_RUNNING_LOW: Int = 10

    const val LOW_BATTERY_PERCENT: Int = 15

    val COMPANION_STAGES: List<String> = listOf("text_encoder_npu", "vae_encoder_npu", "vae_decoder_npu")

    data class Input(
        val folderBytes: Long,
        val unetBytes: Long,
        val companionBytes: Long,
        val budget: MemoryBudget,
        val thermalThrottle: Boolean = false,
        val lowBattery: Boolean = false,
        val memoryTrim: Boolean = false,
    )

    data class Result(
        val hold: Boolean,
        val reason: String,
        val peakBytes: Long,
        val permissibleBytes: Long,
    )

    fun thermalThrottle(status: Int): Boolean = status >= THERMAL_STATUS_CRITICAL

    fun memoryTrim(level: Int): Boolean = level >= TRIM_MEMORY_RUNNING_LOW

    fun lowBattery(powerSave: Boolean, level: Int, scale: Int): Boolean {
        if (powerSave) return true
        if (level < 0 || scale <= 0) return false
        return level * 100L / scale <= LOW_BATTERY_PERCENT
    }

    fun directoryBytes(root: File): Long {
        if (!root.isDirectory) return 0L
        return root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun stageBinBytes(modelDir: File, stage: String): Long {
        val bin = File(modelDir, "$stage/model.bin")
        return if (bin.isFile) bin.length() else 0L
    }

    fun companionBytes(modelDir: File): Long = COMPANION_STAGES.maxOf { stageBinBytes(modelDir, it) }

    /** UNet weights plus the largest stage that is mapped at the same time, each with NPU workspace. */
    fun combinedPeak(unetBytes: Long, companionBytes: Long): PeakEstimate {
        val unet = PeakResourcePredictor.estimate(
            PeakResourceInput(unetBytes, LoadAccelerator.NPU, hasKvCache = false),
        )
        if (companionBytes <= 0L) return unet
        val companion = PeakResourcePredictor.estimate(
            PeakResourceInput(companionBytes, LoadAccelerator.NPU, hasKvCache = false),
        )
        return PeakEstimate(
            weightBytes = unet.weightBytes + companion.weightBytes,
            kvBytes = 0L,
            workspaceBytes = unet.workspaceBytes + companion.workspaceBytes,
            projectorBytes = 0L,
            cachedBinaryBytes = 0L,
        )
    }

    fun decide(input: Input): Result {
        val peak = combinedPeak(input.unetBytes, input.companionBytes)
        val permissible = if (input.budget.measured) {
            val headroom = ModalityResidencyPolicy.targetHeadroom(input.budget.totalMemBytes)
            if (input.budget.lowMemory) input.budget.availMemBytes - headroom else input.budget.commitCeiling(headroom)
        } else {
            0L
        }
        fun release(why: String) = Result(false, why, peak.totalBytes, permissible)
        if (input.memoryTrim) return release("memory trim")
        if (input.thermalThrottle) return release("thermal throttle")
        if (input.lowBattery) return release("low battery")
        if (input.folderBytes <= 0L || input.folderBytes >= PER_MODEL_FOLDER_LIMIT_BYTES) {
            return release("folder ${input.folderBytes / (1024L * 1024L)}MB is not under the 4GB per-model limit")
        }
        if (input.unetBytes <= 0L) return release("unet size unknown")
        if (!input.budget.measured) return release("no memory reading; ${peak.describe()}")
        val plan = LoadPlanner.plan(peak, input.budget, emptyList())
        return Result(plan is LoadPlan.Load, plan.reason, peak.totalBytes, permissible)
    }

    /** VmRSS / VmHWM kilobytes from `/proc/self/status`. -1 when the line is missing. */
    fun procStatusKb(status: String, key: String): Long {
        val line = status.lineSequence().firstOrNull { it.startsWith("$key:") } ?: return -1L
        return line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: -1L
    }
}
