package org.bindx.manager.ui.components.playground

import org.bindx.client.ui.playground.PlaygroundAudioPlayerCard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.bindx.core.Modality
import org.bindx.manager.ui.components.BenchmarkAboutAssets
import org.bindx.manager.ui.components.MarkdownInfoLink
import org.bindx.manager.ui.components.ModelStatusParkingStrip
import org.bindx.manager.ui.components.ParkingModality
import org.bindx.manager.ui.components.PlaygroundTestBadge
import org.bindx.manager.ui.components.ResidentModalitySlot
import org.bindx.runtime.common.ui.chat.AssistantMessageBubble
import org.bindx.runtime.common.ui.chat.UserMessageBubble
import org.bindx.runtime.common.ui.chat.pinFollowGrowth
import org.bindx.runtime.common.ui.chat.rememberFollowStreamConnection
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus
import org.bindx.runtime.common.ui.InfoTooltipDialog
import org.bindx.runtime.common.ui.LocalScrollCollapseState
import org.bindx.runtime.common.ui.rtfExplainer
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

/**
 * Dedicated Full-Screen Execution & Results View.
 * Displays rich rendered prompt/response bubbles, candidate sticky header stats,
 * and a summary matrix on the final swipable page.
 */
@Composable
fun BenchmarkResultsFullScreen(
    candidates: List<BenchmarkCandidate>,
    prompts: List<String>,
    results: Map<String, BenchmarkCandidateResult>,
    isBenchmarkRunning: Boolean,
    currentRunningCandidateIndex: Int,
    cooldownStatusText: String?,
    isCoolingDown: Boolean = false,
    onSkipCooldown: () -> Unit = {},
    currentExecutionStatus: ModelChromeStatus?,
    currentActiveModality: ParkingModality?,
    currentTempCelsius: Float,
    initialPageIndex: Int = 0,
    showEvalColumn: Boolean = true,
    benchmarkName: String? = null,
    benchmarkSettings: BenchmarkSettings? = null,
    onStop: () -> Unit,
    onBackToSetup: () -> Unit,
    onOpenThermalGraph: () -> Unit,
    onOpenModelThermal: (String) -> Unit = {},
    onCopyMarkdown: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coroutineScope = rememberCoroutineScope()
    val chrome = LocalScrollCollapseState.current
    DisposableEffect(chrome) {
        chrome?.contentFirstExpand = true
        onDispose {
            chrome?.contentFirstExpand = false
        }
    }
    // Total pages = Candidates count + 1 (for Summary Matrix on final page)
    val pageCount = candidates.size + 1
    val pagerState = rememberPagerState(
        initialPage = initialPageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0)),
        pageCount = { pageCount },
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF141416))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Summary Matrix page has its own header (Copy MD + Back); the top bar only stays there while a run is live (Stop / cooldown).
        val showTopBar = isBenchmarkRunning || pagerState.currentPage < candidates.size
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .draggable(
                    orientation = Orientation.Vertical,
                    state = rememberDraggableState { delta -> chrome?.scrollBy(delta) },
                ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
        // Top Bar: Back, Model index Title, Prev/Next & Stop / Thermal buttons
        if (showTopBar) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = onBackToSetup, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Setup", tint = Color.White)
                    }
                    val pageTitle = if (pagerState.currentPage < candidates.size) {
                        "Model ${pagerState.currentPage + 1} of ${candidates.size}"
                    } else {
                        "Summary Matrix"
                    }
                    Text(text = pageTitle, color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.Bold)
                }

                // Parking Strip, Thermal & Stop / Prev-Next controls
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Modality status parking strip visible during generation on Results screen
                    if (currentExecutionStatus != null && currentExecutionStatus != ModelChromeStatus.IDLE) {
                        val parkingModality = currentActiveModality ?: ParkingModality.TEXT
                        ModelStatusParkingStrip(
                            slots = listOf(
                                ResidentModalitySlot(
                                    modality = parkingModality,
                                    status = currentExecutionStatus ?: ModelChromeStatus.IDLE,
                                ),
                            ),
                            modifier = Modifier.height(34.dp),
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF1E1E22),
                        border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
                        modifier = Modifier.clickable(onClick = onOpenThermalGraph),
                    ) {
                        val snapshot = rememberLiveThermalSnapshot()
                        Row(modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Default.Thermostat, contentDescription = null, tint = if (snapshot.peakTempCelsius >= 45f) Color(0xFFFF5252) else Color(0xFF00E676), modifier = Modifier.size(13.dp))
                            Text(text = formatThermalChip(snapshot), color = Color.LightGray, fontSize = 10.sp, lineHeight = 11.sp, maxLines = 2)
                        }
                    }

                    if (isBenchmarkRunning) {
                        Button(
                            onClick = onStop,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252)),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(28.dp),
                        ) {
                            Text("Stop", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    // Prev / Next Buttons
                    IconButton(
                        onClick = { if (pagerState.currentPage > 0) coroutineScope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) } },
                        enabled = pagerState.currentPage > 0,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Prev", tint = if (pagerState.currentPage > 0) Color.White else Color.DarkGray)
                    }
                    IconButton(
                        onClick = { if (pagerState.currentPage < pageCount - 1) coroutineScope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) } },
                        enabled = pagerState.currentPage < pageCount - 1,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next", tint = if (pagerState.currentPage < pageCount - 1) Color.White else Color.DarkGray)
                    }
                }
            }
        }

        // Subtitle Status Text on its own dedicated full-width line so it never pushes or wraps top-bar elements
        val stoppedEarly = candidates.any { c -> results[c.uniqueKey]?.let { !it.isFinished && it.turns.isNotEmpty() } == true }
        val subStatusText = when {
            isBenchmarkRunning -> cooldownStatusText ?: "Running benchmark suite..."
            stoppedEarly -> "Benchmark Stopped"
            else -> "Benchmark Completed"
        }
        if (showTopBar) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 34.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = subStatusText,
                    color = if (isCoolingDown) {
                        Color(0xFF00B0FF)
                    } else if (isBenchmarkRunning) {
                        Color(0xFF00E676)
                    } else {
                        Color.Gray
                    },
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isBenchmarkRunning && isCoolingDown) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFF1E1E22),
                        border = BorderStroke(1.dp, Color(0xFF00B0FF)),
                        modifier = Modifier.clickable(onClick = onSkipCooldown),
                    ) {
                        Text(
                            text = "Skip Cooldown",
                            color = Color(0xFF00B0FF),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }

        // Pager Indicators
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(pageCount) { idx ->
                val isSelected = pagerState.currentPage == idx
                val dotColor = if (idx < candidates.size) {
                    val res = results[candidates[idx].uniqueKey]
                    when {
                        res?.isRunning == true -> Color(0xFF00E676)
                        res?.skippedReason != null -> Color(0xFFFFA726)
                        res?.errorMessage != null -> Color(0xFFFF5252)
                        res?.isFinished == true -> Color(0xFF00B0FF)
                        else -> Color.Gray
                    }
                } else {
                    Color(0xFFE5A93C) // Summary matrix dot
                }
                Box(
                    modifier = Modifier
                        .padding(horizontal = 3.dp)
                        .size(if (isSelected) 8.dp else 6.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) dotColor else dotColor.copy(alpha = 0.4f)),
                )
            }
        }

        }

        // Main Horizontal Pager
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) { page ->
            if (page < candidates.size) {
                val candidate = candidates[page]
                val result = results[candidate.uniqueKey]
                CandidateModelExecutionCard(
                    candidate = candidate,
                    result = result,
                    prompts = prompts,
                    onOpenThermal = { onOpenModelThermal(candidate.uniqueKey) },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                BenchmarkSummaryMatrixView(
                    results = results.values.toList(),
                    prompts = prompts,
                    showEvalColumn = showEvalColumn,
                    benchmarkName = benchmarkName,
                    benchmarkSettings = benchmarkSettings,
                    onCopyMarkdown = onCopyMarkdown,
                    onBack = onBackToSetup,
                    onOpenThermalGraph = onOpenThermalGraph,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/**
 * Rich rendered model card with chat bubbles for each prompt turn and sticky stats header.
 */
@Composable
fun CandidateModelExecutionCard(
    candidate: BenchmarkCandidate,
    result: BenchmarkCandidateResult?,
    prompts: List<String>,
    onOpenThermal: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val chrome = LocalScrollCollapseState.current
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF16161A)),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Sticky Header
            Surface(
                color = Color(0xFF1F1F24),
                modifier = Modifier
                    .fillMaxWidth()
                    .draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState { delta -> chrome?.scrollBy(delta) },
                    ),
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Name takes the room left of the status chip and wraps to 2 lines; the chip stays pinned right.
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = candidate.displayLabel,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                // Format chip
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF2B2B32),
                                    border = BorderStroke(0.5.dp, Color(0xFF44444C)),
                                ) {
                                    Text(
                                        text = candidate.model.format,
                                        color = Color.LightGray,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                    )
                                }
                                // Task 10: backend used (or the requested profile before a turn reports one); red on mismatch.
                                if (result != null && (candidate.acceleration != null || BenchmarkAcceleration.actualTier(result).isNotEmpty())) {
                                    Text(
                                        text = BenchmarkAcceleration.cellText(result),
                                        color = BenchmarkAcceleration.cellColor(result),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                if (candidate.model.sizeBytes > 0L) {
                                    Text(
                                        text = "${candidate.model.sizeMb} MB",
                                        color = Color.Gray,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                // Modality Badge
                                PlaygroundTestBadge(
                                    tag = candidate.model.modality.ifBlank { "TEXT_LLM" },
                                    selected = false,
                                    onClick = null,
                                )
                            }
                        }

                        val statusBadge = when {
                            result?.isRunning == true -> "Running..."
                            result?.skippedReason != null -> result.skippedReason.orEmpty()
                            result?.errorMessage != null -> "Failed"
                            result?.isFinished == true -> "Finished"
                            result != null && result.turns.isNotEmpty() -> "Partial"
                            else -> "Pending"
                        }
                        val statusColor = when {
                            result?.isRunning == true -> Color(0xFF00E676)
                            result?.skippedReason != null -> Color(0xFFFFA726)
                            result?.errorMessage != null -> Color(0xFFFF5252)
                            result?.isFinished == true -> Color(0xFF00B0FF)
                            result != null && result.turns.isNotEmpty() -> Color(0xFFFFA726)
                            else -> Color.Gray
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = statusColor.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, statusColor.copy(alpha = 0.6f)),
                            modifier = Modifier.padding(start = 8.dp).widthIn(max = 150.dp),
                        ) {
                            Text(
                                text = statusBadge,
                                color = statusColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }

                    // Telemetry Stats Row (live updating during generation)
                    if (result != null) {
                        val liveNow by rememberTickingNowMs(result.isRunning)
                        val liveElapsedMs = if (result.isRunning && result.activeTurnStartTime > 0L) {
                            (liveNow - result.activeTurnStartTime).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        val liveTtftMs = if (result.isRunning && result.activeTurnFirstTokenTime > 0L) {
                            (result.activeTurnFirstTokenTime - result.activeTurnStartTime).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        val liveTurnTokens = if (result.isRunning) result.activeTurnTokenCount else 0
                        val currentTotalTokens = result.totalTokens + liveTurnTokens

                        val displayTtft = when {
                            liveTtftMs > 0L -> liveTtftMs
                            result.turns.isNotEmpty() -> result.turns.firstOrNull()?.ttftMs ?: 0L
                            else -> 0L
                        }
                        val currentTotalDurationMs = result.totalDurationMs + liveElapsedMs
                        val liveDecodeMs = if (result.isRunning && result.activeTurnFirstTokenTime > 0L) {
                            (liveNow - result.activeTurnFirstTokenTime).coerceAtLeast(1L)
                        } else {
                            0L
                        }
                        val displayTps = if (result.isRunning) {
                            val liveTotalDecodeMs = result.turns.sumOf { it.generationMs } + liveDecodeMs
                            if (liveTotalDecodeMs > 0L && currentTotalTokens > 0) {
                                (currentTotalTokens.toDouble() * 1000.0) / liveTotalDecodeMs
                            } else {
                                result.overallTokPerSec
                            }
                        } else {
                            result.overallTokPerSec
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (result.isImage) {
                                val stepsPerSec = result.turns.firstOrNull()?.tokPerSec ?: 0.0
                                MetricPill(label = "1st Step", value = formatBenchmarkTtft(displayTtft), color = Color(0xFFF06292))
                                MetricPill(label = "Steps/s", value = if (stepsPerSec > 0.0) String.format("%.1f", stepsPerSec) else "---", color = Color(0xFFF48FB1))
                            } else if (result.isSpeech) {
                                MetricPill(label = if (result.task == BenchmarkTask.STT) "1st Token" else "1st Audio", value = formatBenchmarkTtft(displayTtft), color = Color(0xFF00B0FF))
                                var showRtfInfo by remember { mutableStateOf(false) }
                                if (showRtfInfo) {
                                    val (title, desc) = rtfExplainer()
                                    InfoTooltipDialog(title = title, infoText = desc, onDismiss = { showRtfInfo = false })
                                }
                                MetricPill(label = BenchmarkSpeech.RTF_LABEL, value = BenchmarkSpeech.rtfText(result.overallRealTimeFactor), color = BenchmarkSpeech.rtfColor(result.overallRealTimeFactor), onClick = { showRtfInfo = true })
                                MetricPill(label = "Audio", value = String.format("%.1fs", result.totalAudioMs / 1000.0), color = Color(0xFFCE93D8))
                            } else {
                                MetricPill(label = "TTFT", value = formatBenchmarkTtft(displayTtft), color = Color(0xFF00B0FF))
                                MetricPill(label = "Throughput", value = if (displayTps > 0) String.format("%.1f t/s", displayTps) else "---", color = Color(0xFF00E676))
                                MetricPill(label = "Tokens", value = "$currentTotalTokens", color = Color(0xFFF59E0B))
                            }
                            MetricPill(label = "Total Duration", value = String.format("%.2fs", currentTotalDurationMs / 1000.0), color = Color(0xFFEC4899))
                            MetricPill(label = "ΔTemp", value = "+${String.format("%.1f", result.tempDeltaCelsius)}°C", color = Color(0xFFFF5252), onClick = onOpenThermal)
                        }
                    }
                }
            }

            // Rendered Conversation View (Prompts + Streaming/Finished Responses)
            // Auto-scrolls smoothly as tokens arrive using FollowStream
            val listScrollState = rememberScrollState()
            val followingBottom = remember { mutableStateOf(true) }
            val followMaxPx = remember { intArrayOf(-1) }
            val totalTurnUnits = (result?.turns?.size ?: 0) + (if (result?.isRunning == true) 1 else 0)
            val streamFollow = rememberFollowStreamConnection(listScrollState, followingBottom, totalTurnUnits)

            LaunchedEffect(result?.currentStreamingResponse, result?.currentStreamingThinking) {
                if (result?.isRunning == true && followingBottom.value) {
                    listScrollState.animateScrollTo(listScrollState.maxValue)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = 10.dp)
                    .nestedScroll(streamFollow)
                    .pinFollowGrowth(listScrollState, followingBottom, followMaxPx)
                    .verticalScrollWithIndicator(listScrollState)
                    .padding(horizontal = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (result == null) {
                    Box(modifier = Modifier.fillMaxSize().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                        Text("Waiting in benchmark queue...", color = Color.Gray, fontSize = 13.sp)
                    }
                } else {
                    if (result.skippedReason != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF33281A),
                            border = BorderStroke(1.dp, Color(0xFFFFA726)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (result.turns.isEmpty()) result.skippedReason.orEmpty() else "${result.skippedReason} \u2014 showing previous results",
                                color = Color(0xFFFFA726),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                    val runError = BenchmarkErrors.message(result)
                    if (runError != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF381818),
                            border = BorderStroke(1.dp, Color(0xFFFF5252)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Error: $runError",
                                color = Color(0xFFFF5252),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }

                    // Render completed turns with parsed thinking disclosures & Spoke Chat metrics
                    val isMultiTurn = prompts.size > 1
                    result.turns.forEachIndexed { turnIdx, turn ->
                        UserMessageBubble(
                            text = turn.prompt,
                            captionSlot = if (isMultiTurn) {
                                {
                                    Text(
                                        text = "Turn ${turnIdx + 1}",
                                        fontSize = 10.sp,
                                        color = Color(0xFF78909C),
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            } else {
                                null
                            },
                        )
                        AssistantMessageBubble(
                            text = turn.response,
                            thinkingText = turn.thinkingText,
                            isGenerating = false,
                            isStillThinking = false,
                            modelName = candidate.model.displayName,
                            ttftMs = if (result.isImage) 0L else turn.ttftMs,
                            tokensPerSec = if (result.isImage) 0.0 else turn.tokPerSec,
                            totalTokens = if (result.isImage) 0 else turn.tokens,
                            durationMs = if (isMultiTurn) turn.durationMs else 0L,
                            captionSlot = if (turn.evalPassed != null) {
                                {
                                    val (evalStr, evalClr) = if (turn.evalPassed) "EVAL: PASS" to Color(0xFF00E676) else "EVAL: FAIL" to Color(0xFFFF5252)
                                    Text(
                                        text = "$evalStr (Expected: \"${turn.expectedAnswer}\")",
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = evalClr,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            } else {
                                null
                            },
                        )
                        turn.error?.let { err ->
                            Text(
                                text = "Turn ${turnIdx + 1} failed: $err",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = BenchmarkErrors.ERROR_COLOR,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        // Throttle signals: thermal status (primary) and decode slices (secondary), labelled separately.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = BenchmarkThrottle.turnThermalLine(turn),
                                fontSize = 10.5.sp,
                                fontWeight = if (BenchmarkThrottle.isThrottled(turn.maxThermalStatus)) FontWeight.Bold else FontWeight.Normal,
                                color = BenchmarkThrottle.statusColor(turn.maxThermalStatus),
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (turnIdx == 0) {
                                MarkdownInfoLink(
                                    label = "About",
                                    title = "Thermal and headroom",
                                    asset = BenchmarkAboutAssets.THERMAL,
                                )
                            }
                        }
                        BenchmarkThrottle.turnDecodeLine(turn)?.let { line ->
                            Text(
                                text = line,
                                fontSize = 10.5.sp,
                                color = BenchmarkThrottle.tpsColor(turn.tpsDropRatio),
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        if (result.isSpeech) {
                            BenchmarkSpeech.turnRtfLine(turn.generationMs, turn.audioDurationMs)?.let { line ->
                                Text(
                                    text = line,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BenchmarkSpeech.rtfColor(turn.generationRtf),
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                        turn.wordErrorRate?.let { wer ->
                            BenchmarkWerLine(wer, turn.expectedAnswer, turn.response)
                        }
                        turn.imagePath?.let { path -> BenchmarkImageResult(path) }
                        turn.audioPath?.let { path ->
                            val wavFile = remember(path) { java.io.File(path) }
                            if (wavFile.exists()) {
                                PlaygroundAudioPlayerCard(
                                    audioFile = wavFile,
                                    decodedWav = null,
                                    caption = if (result.task == BenchmarkTask.STT) "Input clip" else null,
                                )
                            }
                        }
                    }

                    // Render active in-flight turn
                    if (result.isRunning) {
                        val activeTurnIdx = result.turns.size
                        if (activeTurnIdx < prompts.size) {
                            UserMessageBubble(
                                text = prompts[activeTurnIdx],
                                captionSlot = if (isMultiTurn) {
                                    {
                                        Text(
                                            text = "Turn ${activeTurnIdx + 1}",
                                            fontSize = 10.sp,
                                            color = Color(0xFF00E676),
                                            fontFamily = FontFamily.Monospace,
                                        )
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                        val liveNow by rememberTickingNowMs(result.isRunning)
                        val liveElapsedMs = if (result.activeTurnStartTime > 0L) (liveNow - result.activeTurnStartTime).coerceAtLeast(0L) else 0L
                        val liveTtftMs = if (result.activeTurnFirstTokenTime > 0L) {
                            (result.activeTurnFirstTokenTime - result.activeTurnStartTime).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        val liveDecodeMs = if (result.activeTurnFirstTokenTime > 0L) {
                            (liveNow - result.activeTurnFirstTokenTime).coerceAtLeast(1L)
                        } else {
                            0L
                        }
                        val liveTps = if (liveDecodeMs > 0L && result.activeTurnTokenCount > 0) {
                            (result.activeTurnTokenCount.toDouble() * 1000.0) / liveDecodeMs
                        } else {
                            0.0
                        }

                        AssistantMessageBubble(
                            text = result.currentStreamingResponse,
                            thinkingText = result.currentStreamingThinking,
                            isGenerating = true,
                            isStillThinking = result.isStillThinking,
                            modelName = candidate.model.displayName,
                            captionSlot = {
                                Text(
                                    text = buildString {
                                        if (result.isImage) {
                                            if (liveTtftMs > 0L) append(String.format(java.util.Locale.US, "%.2fs 1st step • ", liveTtftMs / 1000.0))
                                        } else if (liveTtftMs > 0L) {
                                            append(String.format(java.util.Locale.US, "%.2fs TTFT • ", liveTtftMs / 1000.0))
                                        }
                                        if (!result.isImage && liveTps > 0.0) append(String.format(java.util.Locale.US, "%.1f t/s • ", liveTps))
                                        if (!result.isImage && result.activeTurnTokenCount > 0) append("${result.activeTurnTokenCount} tok • ")
                                        if (isMultiTurn) {
                                            append(String.format(java.util.Locale.US, "%.1fs", liveElapsedMs / 1000.0))
                                        }
                                    }.removeSuffix(" • "),
                                    fontSize = 11.sp,
                                    color = Color(0xFF78909C),
                                    fontFamily = FontFamily.Monospace,
                                )
                            },
                        )
                        if (result.isImage) {
                            result.livePreviewPath?.let { BenchmarkImageResult(it) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BenchmarkImageResult(path: String) {
    val bmp = remember(path) { android.graphics.BitmapFactory.decodeFile(path) } ?: return
    val aspectRatio = remember(bmp) {
        if (bmp.width > 0 && bmp.height > 0) bmp.width.toFloat() / bmp.height.toFloat() else 1f
    }
    Image(
        bitmap = bmp.asImageBitmap(),
        contentDescription = "Generated image",
        contentScale = ContentScale.FillWidth,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspectRatio)
            .clip(RoundedCornerShape(8.dp)),
    )
}

@Composable
private fun MetricPill(label: String, value: String, color: Color, onClick: (() -> Unit)? = null) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    ) {
        Text(text = label, color = Color.Gray, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
        Text(text = value, color = color, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}
