package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.bindx.client.ModelContextTuning
import org.bindx.runtime.common.ContextBudget
import org.bindx.runtime.common.ContextBudgetAssessment
import org.bindx.runtime.common.TEXT_CONTEXT_TYPED_MAX
import org.bindx.runtime.common.TEXT_CONTEXT_TYPED_MIN
import org.bindx.runtime.common.ui.CommonKnobExactField
import org.bindx.runtime.common.ui.CommonKnobHeaderRow
import org.bindx.runtime.common.ui.CommonLinearContextSlider
import org.bindx.runtime.common.ui.CommonModelRamFootprintCard
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.parseExactInt
import org.bindx.runtime.common.ui.peakRamEstimate
import org.bindx.runtime.common.ui.rememberCommonExactEntry
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
import org.bindx.runtime.common.usesLinearContextSlider
import org.bindx.runtime.engine.LoadAccelerator
import org.bindx.runtime.engine.MemoryBudget

/** Pure presentation state derived for [SpokeContextCapacityDialog] (`ENG-16.3.5`). */
data class ContextCapacityDisplayState(
    val usedTokens: Int,
    val displayWindow: Int,
    val ceilingTokens: Int,
    val loadedTokens: Int,
    val showGrowToggle: Boolean,
    val showRamImpact: Boolean,
    val showAdjustControls: Boolean,
    val isCloud: Boolean,
    val percentUsed: Int,
)

/**
 * Resolves the context window backing Spoke's speedometer gauge.
 * Prefers the active loaded window reported by the daemon when on-device, falling back to
 * the saved ceiling/catalog context window (and 2048 when unset).
 */
fun resolveSpokeGaugeMaxContext(
    model: ModelOption?,
    activeLoadedWindow: Int,
    tuning: ModelContextTuning?,
): Int {
    val tuningMatches = tuning != null && (model == null || tuning.modelId == model.id)
    val matchedTuning = if (tuningMatches) tuning else null
    if (model?.isCloud == true || matchedTuning?.isCloud == true) {
        return (
            matchedTuning?.savedContextTokens?.takeIf { it > 0 }
                ?: model?.contextWindow?.takeIf { it > 0 }
                ?: 2048
            )
    }
    return (
        activeLoadedWindow.takeIf { it > 0 }
            ?: matchedTuning?.loadedContextTokens?.takeIf { it > 0 }
            ?: model?.loadedContextWindow?.takeIf { it > 0 }
            ?: matchedTuning?.savedContextTokens?.takeIf { it > 0 }
            ?: model?.contextWindow?.takeIf { it > 0 }
            ?: 2048
        )
}

/** Formats the one-time notice displayed when Grow-To-Ceiling reloads the conversation at a larger window. */
fun formatContextGrewNotice(loadedContextTokens: Int): String = "Context grew to $loadedContextTokens tokens and the conversation was reloaded."

/** Builds immutable summary & visibility flags for the Context Capacity modal. */
fun buildContextCapacityDisplayState(
    usedTokens: Int,
    effectiveWindow: Int,
    model: ModelOption?,
    tuning: ModelContextTuning?,
): ContextCapacityDisplayState {
    val isCloud = tuning?.isCloud ?: (model?.isCloud == true)
    val modality = tuning?.modality?.ifBlank { null } ?: model?.modality.orEmpty()
    val supportsContextControl = !isCloud && (tuning?.supportsContextControl ?: (model != null && usesLinearContextSlider(modality)))
    val displayWindow = effectiveWindow.coerceAtLeast(1)
    val ceiling = (tuning?.savedContextTokens?.takeIf { it > 0 } ?: model?.contextWindow?.takeIf { it > 0 } ?: displayWindow)
    val loaded = if (isCloud) 0 else (tuning?.loadedContextTokens?.takeIf { it > 0 } ?: model?.loadedContextWindow ?: 0)
    val pct = ((usedTokens.toFloat() / displayWindow.toFloat()).coerceIn(0f, 1f) * 100f).toInt()
    return ContextCapacityDisplayState(
        usedTokens = usedTokens,
        displayWindow = displayWindow,
        ceilingTokens = ceiling,
        loadedTokens = loaded,
        showGrowToggle = !isCloud && (tuning?.supportsGrow ?: supportsContextControl),
        showRamImpact = !isCloud && supportsContextControl,
        showAdjustControls = supportsContextControl,
        isCloud = isCloud,
        percentUsed = pct,
    )
}

/** Evaluates [ContextBudget] for the edited context inside [SpokeContextCapacityDialog], or null for Web API / audio / image. */
fun assessSpokeContextBudget(
    contextTokens: Int,
    tuning: ModelContextTuning,
): ContextBudgetAssessment? {
    if (tuning.isCloud || !tuning.supportsContextControl) return null
    val accelerator = runCatching { LoadAccelerator.valueOf(tuning.accelerator) }.getOrDefault(LoadAccelerator.CPU)
    val budget = MemoryBudget(
        availMemBytes = tuning.availRamBytes,
        totalMemBytes = tuning.totalRamBytes,
        lowMemory = tuning.lowMemory,
    )
    return ContextBudget.assess(
        nCtx = contextTokens,
        weightBytes = tuning.weightBytes,
        accelerator = accelerator,
        budget = budget,
        hasProjector = tuning.hasProjector,
        cachedBinaryBytes = tuning.cachedBinaryBytes,
        moeCacheBytes = tuning.moeCacheBytes,
    )
}

/**
 * Wide, tall Context Capacity modal for Spoke Chat (`ENG-16.3.5`).
 * Shows live usage, compression action, and a BindX tuning deep link at the top; collapsible
 * "Adjust context" starts collapsed and exposes RAM impact, exact + 512-step ceiling/cap controls,
 * and Grow-To-Ceiling for on-device text/vision models.
 */
@Composable
fun SpokeContextCapacityDialog(
    usedTokens: Int,
    effectiveWindow: Int,
    modelName: String,
    model: ModelOption?,
    tuning: ModelContextTuning?,
    isLoadingTuning: Boolean,
    isSavingTuning: Boolean,
    onCompressContext: (() -> Unit)?,
    onSaveTuning: (contextTokens: Int, growToCeiling: Boolean) -> Unit,
    onDismiss: () -> Unit,
    onTuneInBindX: (() -> Unit)? = null,
    breakdown: ContextTokenBreakdown? = null,
) {
    val state = buildContextCapacityDisplayState(
        usedTokens = usedTokens,
        effectiveWindow = effectiveWindow,
        model = model,
        tuning = tuning,
    )
    val fraction = (usedTokens.toFloat() / state.displayWindow.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    val statusColor = when {
        fraction < 0.50f -> Color(0xFF00E676)
        fraction < 0.75f -> Color(0xFFFFEA00)
        fraction < 0.90f -> Color(0xFFFF9100)
        else -> Color(0xFFFF1744)
    }

    var adjustExpanded by remember(model?.id) { mutableStateOf(false) }
    var showBreakdownLegend by remember { mutableStateOf(false) }
    val effectiveBreakdown = breakdown ?: computeContextBreakdown(
        activeBranch = emptyList(),
        systemPrompt = "",
        offeredToolsChars = 0,
        usedTokens = usedTokens,
        windowTokens = state.displayWindow,
    )
    val initialSaved = tuning?.savedContextTokens?.takeIf { it > 0 } ?: state.ceilingTokens
    val initialGrow = tuning?.growToCeiling ?: false
    var editedContext by remember(tuning?.modelId, tuning?.savedContextTokens) {
        mutableIntStateOf(initialSaved.coerceIn(TEXT_CONTEXT_TYPED_MIN, TEXT_CONTEXT_TYPED_MAX))
    }
    var editedGrow by remember(tuning?.modelId, tuning?.growToCeiling) {
        mutableStateOf(initialGrow)
    }
    val exactEntry = rememberCommonExactEntry()
    val configuration = LocalConfiguration.current
    val dialogMaxHeight = (configuration.screenHeightDp * 0.88f).dp
    val scrollState = rememberScrollState()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF1E1E1E),
            border = BorderStroke(1.dp, Color(0xFF333333)),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = dialogMaxHeight),
        ) {
            val activeTuning = if (state.showAdjustControls && adjustExpanded) tuning else null
            val minTyped = (tuning?.typedMin ?: TEXT_CONTEXT_TYPED_MIN).coerceAtLeast(TEXT_CONTEXT_TYPED_MIN)
            val maxTyped = (tuning?.typedMax ?: TEXT_CONTEXT_TYPED_MAX).coerceAtLeast(minTyped)

            Column(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Speed, contentDescription = null, tint = statusColor, modifier = Modifier.size(24.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Context Capacity", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 18.sp)
                        }
                        TextButton(onClick = onDismiss) {
                            Text("Close", color = Color(0xFF80D8FF), fontWeight = FontWeight.SemiBold)
                        }
                    }

                    HorizontalDivider(color = Color(0xFF333333))
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScrollWithIndicator(scrollState)
                        .padding(
                            start = 20.dp,
                            end = 20.dp,
                            top = 12.dp,
                            bottom = if (activeTuning != null) 12.dp else 20.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {

                Text(
                    text = "Used: $usedTokens / ${state.displayWindow} tokens (${state.percentUsed}%)",
                    color = statusColor,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
                ContextBreakdownBar(
                    breakdown = effectiveBreakdown,
                    onShowLegend = { showBreakdownLegend = true },
                )
                Text(
                    text = "Active Model: $modelName",
                    color = Color(0xFFCCCCCC),
                    fontSize = 13.sp,
                )
                if (!state.isCloud && state.showAdjustControls) {
                    val ceilingLine = buildString {
                        if (state.loadedTokens > 0) {
                            append("Loaded window: ${state.loadedTokens} tokens • ")
                        }
                        append("Ceiling: ${state.ceilingTokens} tokens")
                    }
                    Text(
                        text = ceilingLine,
                        color = Color(0xFF90CAF9),
                        fontSize = 12.sp,
                    )
                }

                val statusDesc = when {
                    fraction < 0.50f -> "Plenty of context remaining. Conversations flow naturally."
                    fraction < 0.75f -> "Context window is filling up. Memory retains all previous turns."
                    fraction < 0.90f -> "Context approaching capacity. Compression is recommended."
                    else -> "Context is nearly full! Compress context to avoid token truncation or slowdown."
                }
                Text(text = statusDesc, color = Color(0xFFAAAAAA), fontSize = 12.sp, lineHeight = 16.sp)

                if (onCompressContext != null) {
                    Button(
                        onClick = {
                            onDismiss()
                            onCompressContext()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E88E5)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.Compress, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Compress Context Now", fontWeight = FontWeight.SemiBold)
                    }
                }

                if (onTuneInBindX != null) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onTuneInBindX()
                        },
                        border = BorderStroke(1.dp, Color(0xFF4FC3F7).copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = null,
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "Tune in BindX",
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                if (state.isCloud && !state.showAdjustControls) {
                    HorizontalDivider(color = Color(0xFF333333))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF1E1E1E),
                        border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            Text(
                                "Adjust context",
                                color = Color(0xFF757575),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                            )
                            Text(
                                "Server-controlled",
                                color = Color(0xFF757575),
                                fontSize = 11.sp,
                            )
                        }
                    }
                } else if (state.showAdjustControls) {
                    HorizontalDivider(color = Color(0xFF333333))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF252525),
                        border = BorderStroke(1.dp, Color(0xFF363636)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { adjustExpanded = !adjustExpanded },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Adjust context",
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                )
                                Text(
                                    if (state.isCloud) {
                                        "Set Web API request truncation cap"
                                    } else {
                                        "Ceiling, RAM impact, and dynamic grow-to-ceiling"
                                    },
                                    color = Color(0xFF9E9E9E),
                                    fontSize = 11.sp,
                                )
                            }
                            Icon(
                                imageVector = if (adjustExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (adjustExpanded) "Collapse" else "Expand",
                                tint = Color(0xFF80D8FF),
                            )
                        }
                    }

                    if (adjustExpanded) {
                        when {
                            isLoadingTuning && tuning == null -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = Color(0xFF00E676),
                                    )
                                    Text("Loading context settings...", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                                }
                            }

                            tuning == null -> {
                                Text(
                                    "Connect to the BindX daemon to adjust model context settings.",
                                    color = Color(0xFFFFB74D),
                                    fontSize = 12.sp,
                                )
                            }

                            else -> {
                                fun applyTyped(raw: String?) {
                                    if (raw == null) return
                                    parseExactInt(raw, minTyped, maxTyped)?.let { editedContext = it }
                                }
                                val assessment = remember(editedContext, tuning) {
                                    assessSpokeContextBudget(editedContext, tuning)
                                }
                                if (assessment != null) {
                                    val budget = MemoryBudget(
                                        availMemBytes = tuning.availRamBytes,
                                        totalMemBytes = tuning.totalRamBytes,
                                        lowMemory = tuning.lowMemory,
                                    )
                                    CommonModelRamFootprintCard(
                                        estimate = peakRamEstimate(assessment.peak, budget, editedContext),
                                    )
                                    if (assessment.warning != null) {
                                        Text(
                                            text = assessment.warning!!,
                                            fontSize = 11.sp,
                                            color = Color(0xFFFFB74D),
                                            lineHeight = 15.sp,
                                        )
                                    }
                                    if (assessment.coResidencyNote != null) {
                                        Text(
                                            text = assessment.coResidencyNote!!,
                                            fontSize = 11.sp,
                                            color = Color(0xFFFFE082),
                                            lineHeight = 15.sp,
                                        )
                                    }
                                    if (tuning.lmkdRejected > 0) {
                                        Text(
                                            text = ContextBudget.lmkdMessage(tuning.lmkdRejected, tuning.lmkdLoaded),
                                            fontSize = 11.sp,
                                            color = Color(0xFFFF8A80),
                                            lineHeight = 15.sp,
                                        )
                                    }
                                }

                                CommonKnobHeaderRow(
                                    title = when {
                                        tuning.isCloud -> "Truncation cap"
                                        editedGrow -> "Ceiling (max context)"
                                        else -> "How much conversation to remember"
                                    },
                                    valueText = "$editedContext tokens",
                                    help = if (tuning.isCloud) {
                                        "Max history tokens included per request"
                                    } else {
                                        "Larger = more history, more RAM"
                                    },
                                    onValueClick = {
                                        applyTyped(exactEntry.takeBadgeTap(editedContext.toString()))
                                    },
                                )
                                CommonKnobExactField(
                                    entry = exactEntry,
                                    current = editedContext.toString(),
                                    label = "Tokens ($minTyped - $maxTyped)",
                                    accent = Color(0xFF00E676),
                                    decimal = false,
                                    textColor = Color.White,
                                    onCommit = { applyTyped(it) },
                                )
                                if (tuning.recommendedContext > 0) {
                                    Text(
                                        "Recommended: ${tuning.recommendedContext} (${tuning.recommendedSource})",
                                        fontSize = 11.sp,
                                        color = Color(0xFF81C784),
                                    )
                                }
                                CommonLinearContextSlider(
                                    contextSize = editedContext,
                                    onContextSizeChange = { editedContext = it },
                                    sliderMax = tuning.sliderMax,
                                )

                                if (tuning.supportsGrow && !tuning.isCloud) {
                                    val replyBudget = tuning.maxAnswerTokens.coerceAtLeast(1)
                                    val riseStep = replyBudget + 512
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                            Text(
                                                "Grow to ceiling",
                                                color = Color.White,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 13.sp,
                                            )
                                            Text(
                                                "Start compact (512 steps) to fit prompt + $replyBudget reply tokens, " +
                                                    "rising by $riseStep up to $editedContext tokens. Reloads drop warm KV.",
                                                color = Color(0xFF9E9E9E),
                                                fontSize = 11.sp,
                                                lineHeight = 14.sp,
                                            )
                                        }
                                        CompactSwitch(
                                            checked = editedGrow,
                                            onCheckedChange = { editedGrow = it },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                }

                if (activeTuning != null) {
                    HorizontalDivider(color = Color(0xFF333333))
                    Button(
                        onClick = {
                            val pendingTyped = exactEntry.finish()
                            if (pendingTyped != null) {
                                parseExactInt(pendingTyped, minTyped, maxTyped)?.let {
                                    editedContext = it
                                }
                            }
                            onSaveTuning(editedContext, if (activeTuning.supportsGrow && !activeTuning.isCloud) editedGrow else false)
                        },
                        enabled = !isSavingTuning,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF00E676),
                            contentColor = Color.Black,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                    ) {
                        Text(
                            if (isSavingTuning) "Saving..." else "Save",
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }

    if (showBreakdownLegend) {
        ContextBreakdownLegendDialog(
            breakdown = effectiveBreakdown,
            onDismiss = { showBreakdownLegend = false },
        )
    }
}

private val CONTEXT_COLOR_TOOLS_SYSTEM = Color(0xFF42A5F5)
private val CONTEXT_COLOR_TOOL_CALLS = Color(0xFFFFA726)
private val CONTEXT_COLOR_THINKING = Color(0xFFAB47BC)
private val CONTEXT_COLOR_CONVERSATION = Color(0xFF66BB6A)

@Composable
private fun ContextBreakdownBar(
    breakdown: ContextTokenBreakdown,
    onShowLegend: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(Color(0xFF2D3138)),
        ) {
            val window = breakdown.windowTokens.coerceAtLeast(1).toFloat()
            val totalUsedFrac = (breakdown.totalUsedTokens.toFloat() / window).coerceIn(0f, 1f)
            val totalUsedPx = size.width * totalUsedFrac
            if (totalUsedPx <= 0f) return@Canvas

            val segments = listOf(
                breakdown.toolsAndSystemTokens to CONTEXT_COLOR_TOOLS_SYSTEM,
                breakdown.toolCallsTokens to CONTEXT_COLOR_TOOL_CALLS,
                breakdown.thinkingTokens to CONTEXT_COLOR_THINKING,
                breakdown.conversationTokens to CONTEXT_COLOR_CONVERSATION,
            ).filter { it.first > 0 }
            val sumTokens = segments.sumOf { it.first }.coerceAtLeast(1).toFloat()
            var cursor = 0f
            for ((tokens, color) in segments) {
                val segWidth = totalUsedPx * (tokens.toFloat() / sumTokens)
                if (segWidth > 0f) {
                    drawRect(
                        color = color,
                        topLeft = Offset(cursor, 0f),
                        size = Size(segWidth, size.height),
                    )
                    cursor += segWidth
                }
            }
        }
        IconButton(
            onClick = onShowLegend,
            modifier = Modifier.size(30.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = "Context breakdown legend",
                tint = Color(0xFF64B5F6),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ContextBreakdownLegendDialog(
    breakdown: ContextTokenBreakdown,
    onDismiss: () -> Unit,
) {
    val rows = listOf(
        Triple(CONTEXT_COLOR_TOOLS_SYSTEM, "Tool definitions & system prompt", breakdown.toolsAndSystemTokens),
        Triple(CONTEXT_COLOR_TOOL_CALLS, "Tool calls & responses", breakdown.toolCallsTokens),
        Triple(CONTEXT_COLOR_THINKING, "Thinking", breakdown.thinkingTokens),
        Triple(CONTEXT_COLOR_CONVERSATION, "User prompts & assistant answers", breakdown.conversationTokens),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF2A2A2A),
        title = {
            Text("Context Breakdown", color = Color.White, fontWeight = FontWeight.Medium)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { (color, label, tokens) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(color),
                        )
                        Text(
                            text = label,
                            color = Color(0xFFDDDDDD),
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "$tokens tok",
                            color = Color(0xFFB0BEC5),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                Text(
                    text = "Total used (${breakdown.totalUsedTokens} / ${breakdown.windowTokens} tokens) is anchored to the runtime context token count.",
                    color = Color(0xFF9E9E9E),
                    fontSize = 12.sp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = Color(0xFF64B5F6))
            }
        },
    )
}
