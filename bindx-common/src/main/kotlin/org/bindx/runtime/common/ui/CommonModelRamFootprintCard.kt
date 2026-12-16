package org.bindx.runtime.common.ui

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import org.bindx.runtime.engine.MemoryBudget
import org.bindx.runtime.engine.PeakEstimate

data class CommonModelRamEstimate(
    val weightMb: Int,
    val kvCacheMb: Int,
    val contextTokens: Int,
    val scratchMb: Int,
    val cacheOverheadMb: Int = 0,
    val totalEstimatedMb: Int,
    val totalRamMb: Int,
    val availRamMb: Int,
    val ofTotal: Float,
    val isHighPressure: Boolean,
    val isMildPressure: Boolean,
    val moeCacheMb: Int = 0,
)

/** Default bounded MoE expert cache (MiB), matching `ModelTuningPrefs.DEFAULT_MOE_CACHE_MIB`. */
const val DEFAULT_MOE_CACHE_MB: Int = 2048

/** Default resident non-expert weight ceiling (MiB) for expert-streamed MoE models, matching `PeakResourcePredictor`. */
const val DEFAULT_MOE_NON_EXPERT_WEIGHT_MB: Int = 2000

/** Builds a UI card estimate from an ENG-07.5 [PeakEstimate] and [MemoryBudget]. Pressure banners stay off. */
fun peakRamEstimate(
    peak: PeakEstimate,
    budget: MemoryBudget,
    contextTokens: Int,
): CommonModelRamEstimate {
    fun mb(bytes: Long) = (bytes / (1024 * 1024)).toInt()
    val totalRamMb = mb(budget.totalMemBytes).coerceAtLeast(1)
    val totalMb = mb(peak.totalBytes)
    return CommonModelRamEstimate(
        weightMb = mb(peak.weightBytes),
        kvCacheMb = mb(peak.kvBytes),
        contextTokens = contextTokens,
        scratchMb = mb(peak.workspaceBytes + peak.projectorBytes + peak.cachedBinaryBytes),
        cacheOverheadMb = 0,
        totalEstimatedMb = totalMb,
        totalRamMb = totalRamMb,
        availRamMb = mb(budget.availMemBytes),
        ofTotal = totalMb.toFloat() / totalRamMb,
        isHighPressure = false,
        isMildPressure = false,
    )
}

/** Reads an [ActivityManager.MemoryInfo] snapshot into a [MemoryBudget]. Zeros mean unmeasured. */
fun readTuningMemoryBudget(context: Context): MemoryBudget {
    val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memInfo = ActivityManager.MemoryInfo()
    activityManager?.getMemoryInfo(memInfo)
    return MemoryBudget(memInfo.availMem, memInfo.totalMem, memInfo.lowMemory)
}

/** Pure RAM footprint calculation across weights, optional MoE expert cache, KV cache, scratch, and cache overhead. */
fun calculateCommonModelRam(
    weightBytes: Long,
    contextSize: Int,
    totalRamBytes: Long,
    availRamBytes: Long,
    cacheOverheadMb: Int = 0,
    moeCacheMb: Int = 0,
    residentNonExpertMb: Int = 0,
): CommonModelRamEstimate {
    val totalRamMb = (totalRamBytes / (1024 * 1024)).toInt().coerceAtLeast(1)
    val availRamMb = (availRamBytes / (1024 * 1024)).toInt().coerceAtLeast(0)
    val rawWeightMb = (weightBytes / (1024 * 1024)).toInt().coerceAtLeast(0)
    val nonExpertCapMb = if (residentNonExpertMb > 0) residentNonExpertMb else DEFAULT_MOE_NON_EXPERT_WEIGHT_MB
    val useMoeStreaming = moeCacheMb > 0 && rawWeightMb > nonExpertCapMb + moeCacheMb
    val weightMb = if (useMoeStreaming) nonExpertCapMb else rawWeightMb
    val effectiveMoeCacheMb = if (useMoeStreaming) moeCacheMb else 0
    val kvCacheMb = ((contextSize * 0.5f) / 1024f).toInt().coerceAtLeast(1)
    val scratchMb = if (useMoeStreaming) {
        64 + ((weightMb + effectiveMoeCacheMb) * 0.25f).roundToInt()
    } else {
        64
    }
    val totalEstimatedMb = weightMb + effectiveMoeCacheMb + kvCacheMb + scratchMb + cacheOverheadMb
    val ofTotal = totalEstimatedMb.toFloat() / totalRamMb
    val reclaimableHeadroomMb = (totalRamMb * 0.20f).roundToInt()
    val isHighPressure = ofTotal >= 0.75f ||
        (totalEstimatedMb > availRamMb + reclaimableHeadroomMb && ofTotal >= 0.50f)
    val isMildPressure = !isHighPressure && totalEstimatedMb > availRamMb
    return CommonModelRamEstimate(
        weightMb = weightMb,
        kvCacheMb = kvCacheMb,
        contextTokens = contextSize,
        scratchMb = scratchMb,
        cacheOverheadMb = cacheOverheadMb,
        totalEstimatedMb = totalEstimatedMb,
        totalRamMb = totalRamMb,
        availRamMb = availRamMb,
        ofTotal = ofTotal,
        isHighPressure = isHighPressure,
        isMildPressure = isMildPressure,
        moeCacheMb = effectiveMoeCacheMb,
    )
}

/** Estimates loaded RAM footprint across weights, KV cache (by context), scratch, and cache overhead. */
fun estimateCommonModelRam(
    context: Context,
    weightBytes: Long,
    contextSize: Int,
    cacheOverheadMb: Int = 0,
    moeCacheMb: Int = 0,
): CommonModelRamEstimate {
    val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memInfo = ActivityManager.MemoryInfo().also { actManager?.getMemoryInfo(it) }
    return calculateCommonModelRam(
        weightBytes = weightBytes,
        contextSize = contextSize,
        totalRamBytes = memInfo.totalMem,
        availRamBytes = memInfo.availMem,
        cacheOverheadMb = cacheOverheadMb,
        moeCacheMb = moeCacheMb,
    )
}

/** Unified RAM footprint card used in Model Tuning and Model Details. */
@Composable
fun CommonModelRamFootprintCard(
    estimate: CommonModelRamEstimate,
    modifier: Modifier = Modifier,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val cardBg = if (isLight) Color.White else Color(0xFF252525)
    val defaultBorder = if (isLight) Color(0xFFD0D7DE) else Color(0xFF333333)
    val highBorder = if (isLight) Color(0xFFC62828) else Color(0xFFFF5252)
    val mildBorder = if (isLight) Color(0xFFEF6C00).copy(alpha = 0.6f) else Color(0xFFFFA000).copy(alpha = 0.6f)
    val titleColor = if (isLight) Color(0xFF141820) else Color.White
    val detailColor = if (isLight) Color(0xFF424E5C) else Color(0xFFAAAAAA)
    val freeRamColor = if (isLight) Color(0xFF0277BD) else Color(0xFF80D8FF)
    val totalColor = when {
        estimate.isHighPressure -> if (isLight) Color(0xFFC62828) else Color(0xFFFF5252)
        estimate.isMildPressure -> if (isLight) Color(0xFF9A5B00) else Color(0xFFFFB74D)
        else -> if (isLight) Color(0xFF2E7D32) else Color(0xFF00E676)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            when {
                estimate.isHighPressure -> highBorder
                estimate.isMildPressure -> mildBorder
                else -> defaultBorder
            },
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Estimated RAM Footprint", fontWeight = FontWeight.Bold, color = titleColor, fontSize = 13.sp)
                Text(
                    "${estimate.totalEstimatedMb} MB",
                    fontWeight = FontWeight.Bold,
                    color = totalColor,
                    fontSize = 13.sp,
                )
            }
            if (estimate.moeCacheMb > 0) {
                Text("• Resident Weights: ${estimate.weightMb} MB (MoE expert-streamed)", fontSize = 11.sp, color = detailColor)
                Text("• MoE Expert Cache: ${estimate.moeCacheMb} MB", fontSize = 11.sp, color = detailColor)
            } else {
                Text("• Weights: ${estimate.weightMb} MB", fontSize = 11.sp, color = detailColor)
            }
            if (estimate.contextTokens > 0) {
                Text(
                    "• KV Cache: ${estimate.kvCacheMb} MB (at ${estimate.contextTokens} tokens)",
                    fontSize = 11.sp,
                    color = detailColor,
                )
            }
            if (estimate.cacheOverheadMb > 0) {
                Text("• Cache Overhead: ${estimate.cacheOverheadMb} MB (Compilation/LUT buffer)", fontSize = 11.sp, color = detailColor)
            }
            Text(
                if (estimate.moeCacheMb > 0) {
                    "• Workspace / Scratch: ${estimate.scratchMb} MB"
                } else {
                    "• Scratch Buffer: ${estimate.scratchMb} MB"
                },
                fontSize = 11.sp,
                color = detailColor,
            )
            Text(
                "• Device Free RAM: ${estimate.availRamMb} MB / ${estimate.totalRamMb} MB Total (${(estimate.ofTotal * 100).roundToInt()}% of total)",
                fontSize = 11.sp,
                color = freeRamColor,
            )

            if (estimate.isHighPressure) {
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isLight) Color(0xFFFCE2E2) else Color(0x33FF5252),
                ) {
                    Text(
                        "⚠️ High memory pressure: estimated footprint is a large share of total device RAM " +
                            "(≥75% of total, or exceeds free + reclaimable headroom on a constrained device). " +
                            "Lower context size to reduce LMK risk.",
                        color = if (isLight) Color(0xFFB71C1C) else Color(0xFFFF8A80),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            } else if (estimate.isMildPressure) {
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isLight) Color(0xFFFFF0D4) else Color(0x33FFA000),
                ) {
                    Text(
                        "ℹ️ Footprint exceeds currently free RAM, but total device memory is ample " +
                            "(Android can reclaim). Usually fine — lower context only if you see kills or jank.",
                        color = if (isLight) Color(0xFF8A4B00) else Color(0xFFFFE0B2),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
}

/** Interactive dialog with standard width, context slider, direct entry, and +/- controls. */
@Composable
fun RamEstimatorDialog(
    context: Context,
    modelName: String,
    weightBytes: Long,
    initialContext: Int,
    cacheOverheadMb: Int = 0,
    moeCacheMb: Int = 0,
    onDismiss: () -> Unit,
) {
    val minCtx = 512
    val maxCtx = 32768
    val step = 512

    var currentCtx by remember { mutableIntStateOf(initialContext.coerceIn(minCtx, maxCtx)) }
    val exactEntry = rememberCommonExactEntry()

    val estimate = remember(weightBytes, currentCtx, cacheOverheadMb, moeCacheMb) {
        estimateCommonModelRam(context, weightBytes, currentCtx, cacheOverheadMb, moeCacheMb)
    }

    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val dialogSurface = if (isLight) Color(0xFFFDFEFE) else Color(0xFF1E1E1E)
    val dialogBorder = if (isLight) Color(0xFFD0D7DE) else Color(0xFF333333)
    val titleColor = if (isLight) Color(0xFF141820) else Color.White
    val accentGreen = if (isLight) Color(0xFF2E7D32) else Color(0xFF00E676)
    val accentBlue = if (isLight) Color(0xFF1565C0) else Color(0xFF80D8FF)
    val modelColor = if (isLight) Color(0xFF1565C0) else Color(0xFF90CAF9)
    val mutedColor = if (isLight) Color(0xFF5A6675) else Color(0xFFAAAAAA)
    val chipBg = if (isLight) Color(0xFFEFF2F6) else Color(0xFF2C323D)
    val chipBorder = if (isLight) Color(0xFFD0D7DE) else Color(0xFF3F4756)
    val iconTint = if (isLight) Color(0xFF424E5C) else Color.LightGray
    val inactiveTrack = if (isLight) Color(0xFFD0D7DE) else Color(0xFF424242)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = dialogSurface,
            border = BorderStroke(1.dp, dialogBorder),
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .padding(vertical = 16.dp),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "RAM Footprint Estimator",
                        color = titleColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    )
                    TextButton(onClick = onDismiss) {
                        Text("Close", color = accentGreen, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Text(
                    modelName,
                    color = modelColor,
                    fontSize = 12.sp,
                    maxLines = 1,
                )

                HorizontalDivider(color = dialogBorder)

                // Context display + Direct Entry Tap
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Context Size:",
                        color = mutedColor,
                        fontSize = 12.sp,
                    )
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = chipBg,
                        border = BorderStroke(1.dp, chipBorder),
                        modifier = Modifier.clickable {
                            val saved = exactEntry.takeBadgeTap(currentCtx.toString())
                            if (saved != null) {
                                saved.toIntOrNull()?.let { currentCtx = it.coerceIn(minCtx, maxCtx) }
                            }
                        },
                    ) {
                        Text(
                            text = "$currentCtx tokens",
                            color = accentBlue,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                // Direct number field
                CommonKnobExactField(
                    entry = exactEntry,
                    current = currentCtx.toString(),
                    label = "Context Tokens (512 - 32768)",
                    accent = accentGreen,
                    onCommit = { raw ->
                        raw.toIntOrNull()?.let { currentCtx = it.coerceIn(minCtx, maxCtx) }
                    },
                )

                // Slider with +/- buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { currentCtx = (currentCtx - step).coerceAtLeast(minCtx) },
                        enabled = currentCtx > minCtx,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(Icons.Default.Remove, contentDescription = "Decrease", tint = iconTint)
                    }

                    Slider(
                        value = currentCtx.toFloat(),
                        onValueChange = { raw ->
                            val snapped = (minCtx + ((raw - minCtx) / step).roundToInt() * step).coerceIn(minCtx, maxCtx)
                            currentCtx = snapped
                        },
                        valueRange = minCtx.toFloat()..maxCtx.toFloat(),
                        steps = (maxCtx - minCtx) / step - 1,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = accentGreen,
                            activeTrackColor = accentGreen,
                            inactiveTrackColor = inactiveTrack,
                        ),
                    )

                    IconButton(
                        onClick = { currentCtx = (currentCtx + step).coerceAtMost(maxCtx) },
                        enabled = currentCtx < maxCtx,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Increase", tint = iconTint)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    listOf(512, 4096, 8192, 16384, 32768).forEach { tick ->
                        Text(
                            text = when {
                                tick >= 1024 -> "${tick / 1024}K"
                                else -> "$tick"
                            },
                            fontSize = 10.sp,
                            color = if (tick == currentCtx) accentGreen else mutedColor,
                        )
                    }
                }

                CommonModelRamFootprintCard(estimate = estimate)
            }
        }
    }
}
