package org.bindx.runtime.ui.models

import android.content.Context
import androidx.compose.runtime.Composable
import org.bindx.runtime.common.ui.CommonModelRamEstimate
import org.bindx.runtime.common.ui.CommonModelRamFootprintCard
import org.bindx.runtime.common.ui.estimateCommonModelRam
import org.bindx.runtime.common.ui.peakRamEstimate as commonPeakRamEstimate
import org.bindx.runtime.common.ui.readTuningMemoryBudget as commonReadTuningMemoryBudget
import org.bindx.runtime.engine.MemoryBudget
import org.bindx.runtime.engine.PeakEstimate

internal typealias ModelRamEstimate = CommonModelRamEstimate

/** ENG-07.5 peak, shown in the existing footprint card. Pressure banners stay off. */
internal fun peakRamEstimate(
    peak: PeakEstimate,
    budget: MemoryBudget,
    contextTokens: Int,
): ModelRamEstimate = commonPeakRamEstimate(peak, budget, contextTokens)

/** ActivityManager snapshot for the context-budget warning. Zeros mean no warning. */
internal fun readTuningMemoryBudget(context: Context): MemoryBudget = commonReadTuningMemoryBudget(context)

/** Weights + KV cache + scratch, compared with device RAM. */
internal fun estimateModelRam(context: Context, weightBytes: Long, contextSize: Int): ModelRamEstimate = estimateCommonModelRam(context, weightBytes, contextSize)

@Composable
internal fun ModelRamFootprintCard(estimate: ModelRamEstimate) = CommonModelRamFootprintCard(estimate)
