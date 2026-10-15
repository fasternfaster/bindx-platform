package org.bindx.runtime.ui.models

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import org.bindx.runtime.engine.MemoryBudget
import org.bindx.runtime.engine.PeakEstimate

internal data class ModelRamEstimate(
    val weightMb: Int,
    val kvCacheMb: Int,
    val contextTokens: Int,
    val scratchMb: Int,
    val totalEstimatedMb: Int,
    val totalRamMb: Int,
    val availRamMb: Int,
    val ofTotal: Float,
    val isHighPressure: Boolean,
    val isMildPressure: Boolean,
)

/** ENG-07.5 peak, shown in the existing footprint card. Pressure banners stay off. */
internal fun peakRamEstimate(
    peak: PeakEstimate,
    budget: MemoryBudget,
    contextTokens: Int,
): ModelRamEstimate {
    fun mb(bytes: Long) = (bytes / (1024 * 1024)).toInt()
    val totalRamMb = mb(budget.totalMemBytes).coerceAtLeast(1)
    val totalMb = mb(peak.totalBytes)
    return ModelRamEstimate(
        weightMb = mb(peak.weightBytes),
        kvCacheMb = mb(peak.kvBytes),
        contextTokens = contextTokens,
        scratchMb = mb(peak.workspaceBytes + peak.projectorBytes + peak.cachedBinaryBytes),
        totalEstimatedMb = totalMb,
        totalRamMb = totalRamMb,
        availRamMb = mb(budget.availMemBytes),
        ofTotal = totalMb.toFloat() / totalRamMb,
        isHighPressure = false,
        isMildPressure = false,
    )
}

/** ActivityManager snapshot for the context-budget warning. Zeros mean no warning. */
internal fun readTuningMemoryBudget(context: Context): MemoryBudget {
    val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memInfo = ActivityManager.MemoryInfo()
    activityManager?.getMemoryInfo(memInfo)
    return MemoryBudget(memInfo.availMem, memInfo.totalMem, memInfo.lowMemory)
}

/** Weights + KV cache + scratch, compared with device RAM. */
internal fun estimateModelRam(context: Context, weightBytes: Long, contextSize: Int): ModelRamEstimate {
    val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val memInfo = ActivityManager.MemoryInfo().also { actManager.getMemoryInfo(it) }
    val totalRamMb = (memInfo.totalMem / (1024 * 1024)).toInt().coerceAtLeast(1)
    val availRamMb = (memInfo.availMem / (1024 * 1024)).toInt()
    val weightMb = (weightBytes / (1024 * 1024)).toInt()
    val kvCacheMb = ((contextSize * 0.5f) / 1024f).toInt().coerceAtLeast(1)
    val scratchMb = 64
    val totalEstimatedMb = weightMb + kvCacheMb + scratchMb
    val ofTotal = totalEstimatedMb.toFloat() / totalRamMb
    val reclaimableHeadroomMb = (totalRamMb * 0.20f).roundToInt()
    val isHighPressure = ofTotal >= 0.75f ||
        (totalEstimatedMb > availRamMb + reclaimableHeadroomMb && ofTotal >= 0.50f)
    val isMildPressure = !isHighPressure && totalEstimatedMb > availRamMb
    return ModelRamEstimate(
        weightMb = weightMb,
        kvCacheMb = kvCacheMb,
        contextTokens = contextSize,
        scratchMb = scratchMb,
        totalEstimatedMb = totalEstimatedMb,
        totalRamMb = totalRamMb,
        availRamMb = availRamMb,
        ofTotal = ofTotal,
        isHighPressure = isHighPressure,
        isMildPressure = isMildPressure,
    )
}

@Composable
internal fun ModelRamFootprintCard(estimate: ModelRamEstimate) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF252525)),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            when {
                estimate.isHighPressure -> Color(0xFFFF5252)
                estimate.isMildPressure -> Color(0xFFFFA000).copy(alpha = 0.6f)
                else -> Color(0xFF333333)
            },
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Estimated RAM Footprint", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
                Text(
                    "${estimate.totalEstimatedMb} MB",
                    fontWeight = FontWeight.Bold,
                    color = when {
                        estimate.isHighPressure -> Color(0xFFFF5252)
                        estimate.isMildPressure -> Color(0xFFFFB74D)
                        else -> Color(0xFF00E676)
                    },
                    fontSize = 13.sp,
                )
            }
            Text("• Weights: ${estimate.weightMb} MB", fontSize = 11.sp, color = Color(0xFFAAAAAA))
            Text(
                "• KV Cache: ${estimate.kvCacheMb} MB (calculated for ${estimate.contextTokens} tokens)",
                fontSize = 11.sp,
                color = Color(0xFFAAAAAA),
            )
            Text("• Scratch Buffer: ${estimate.scratchMb} MB", fontSize = 11.sp, color = Color(0xFFAAAAAA))
            Text(
                "• Device Free RAM: ${estimate.availRamMb} MB / ${estimate.totalRamMb} MB Total (${(estimate.ofTotal * 100).roundToInt()}% of total)",
                fontSize = 11.sp,
                color = Color(0xFF80D8FF),
            )

            if (estimate.isHighPressure) {
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0x33FF5252),
                ) {
                    Text(
                        "⚠️ High memory pressure: estimated footprint is a large share of total device RAM " +
                            "(≥75% of total, or exceeds free + reclaimable headroom on a constrained device). " +
                            "Lower context size to reduce LMK risk.",
                        color = Color(0xFFFF8A80),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            } else if (estimate.isMildPressure) {
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0x33FFA000),
                ) {
                    Text(
                        "ℹ️ Footprint exceeds currently free RAM, but total device memory is ample " +
                            "(Android can reclaim). Usually fine — lower context only if you see kills or jank.",
                        color = Color(0xFFFFE0B2),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
}
