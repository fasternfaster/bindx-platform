package org.bindx.manager.ui.components.playground

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.hardware.HardwareThermalMonitor
import org.bindx.runtime.common.ui.chat.AssistantMessageBubble
import org.bindx.runtime.common.ui.chat.UserMessageBubble

data class TurnResult(
    val prompt: String,
    val response: String,
    val ttftMs: Long = 0L,
    val tokPerSec: Double = 0.0,
    val tokens: Int = 0,
    val durationMs: Long = 0L,
)

data class BenchmarkCandidateResult(
    val candidate: BenchmarkCandidate,
    val turns: List<TurnResult> = emptyList(),
    val currentStreamingResponse: String = "",
    val totalTokens: Int = 0,
    val totalDurationMs: Long = 0L,
    val startTempCelsius: Float = 0.0f,
    val endTempCelsius: Float = 0.0f,
    val isRunning: Boolean = false,
    val isFinished: Boolean = false,
    val errorMessage: String? = null,
) {
    val tempDeltaCelsius: Float get() = (endTempCelsius - startTempCelsius).coerceAtLeast(0.0f)
    val overallTokPerSec: Double
        get() = if (totalDurationMs > 0 && totalTokens > 0) (totalTokens * 1000.0) / totalDurationMs else 0.0
}

/**
 * Top-Level Benchmark Workspace Tab View.
 *
 * SPRINT_25:
 * - 4th Tab in ManagerDashboard
 * - Full-screen Benchmark Settings
 * - Pre-run guidance banner
 * - Dynamic list of prompts (User can add as many follow-up prompts as wished)
 * - Dedicated full-screen Execution / Results View with rich rendered message bubbles
 * - Swipable cards with summary matrix as the final page, plus prev/next navigation
 * - Interactive thermal progression graph dialog with event milestones and baseline
 */
@Composable
fun BenchmarkWorkspaceView(
    availableModels: List<PlaygroundModel>,
    bindxClient: BindXClient?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current

    var selectedCandidates by remember {
        val initial = availableModels.take(2).map { BenchmarkCandidate(it) }.toSet()
        mutableStateOf(initial)
    }

    var benchmarkSettings by remember { mutableStateOf(BenchmarkSettings()) }
    var isSettingsFullScreen by remember { mutableStateOf(false) }
    var showGuidanceCard by remember { mutableStateOf(true) }
    var showThermalDialog by remember { mutableStateOf(false) }

    // Dynamic prompt list: Initial prompt + optional follow-ups
    var prompts by remember {
        mutableStateOf(listOf("Explain quantum computing in three clear, simple sentences."))
    }

    // Execution & Screen states
    var isResultsViewActive by remember { mutableStateOf(false) }
    var isBenchmarkRunning by remember { mutableStateOf(false) }
    var currentRunningCandidateIndex by remember { mutableIntStateOf(-1) }
    var cooldownStatusText by remember { mutableStateOf<String?>(null) }
    var cancelRequested by remember { mutableStateOf(false) }

    // Results per candidate key
    var results by remember { mutableStateOf(mapOf<String, BenchmarkCandidateResult>()) }

    // Thermal history points
    var thermalPoints by remember { mutableStateOf(listOf<BenchmarkThermalPoint>()) }
    var suiteStartingTemp by remember { mutableFloatStateOf(HardwareThermalMonitor.getBatteryTemperature(context)) }

    // Full-screen Settings sub-view
    if (isSettingsFullScreen) {
        BenchmarkSettingsFullScreen(
            settings = benchmarkSettings,
            onSettingsChange = { benchmarkSettings = it },
            onBack = { isSettingsFullScreen = false },
            modifier = modifier,
        )
        return
    }

    // Thermal Graph Dialog
    if (showThermalDialog) {
        BenchmarkThermalGraphDialog(
            points = thermalPoints,
            startingTemp = suiteStartingTemp,
            onDismiss = { showThermalDialog = false },
        )
    }

    // If Results View is active, load dedicated execution/results full-screen
    if (isResultsViewActive) {
        BenchmarkResultsFullScreen(
            candidates = selectedCandidates.toList(),
            prompts = prompts,
            results = results,
            isBenchmarkRunning = isBenchmarkRunning,
            currentRunningCandidateIndex = currentRunningCandidateIndex,
            cooldownStatusText = cooldownStatusText,
            currentTempCelsius = HardwareThermalMonitor.getBatteryTemperature(context),
            onStop = { cancelRequested = true },
            onBackToSetup = { isResultsViewActive = false },
            onOpenThermalGraph = { showThermalDialog = true },
            onCopyMarkdown = {
                val md = generateMarkdownSummary(results.values.toList(), prompts)
                clipboardManager.setText(AnnotatedString(md))
            },
            modifier = modifier,
        )
        return
    }

    // Setup & Configuration Screen
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Guidance card
        if (showGuidanceCard) {
            BenchmarkPreRunGuidanceCard(
                candidateCount = selectedCandidates.size,
                visible = showGuidanceCard,
                onDismiss = { showGuidanceCard = false },
            )
        }

        // Top Toolbar: Settings Button & Live Thermal Clickable Gauge
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF222228),
                border = BorderStroke(1.dp, Color(0xFF333333)),
                modifier = Modifier.clickable { isSettingsFullScreen = true },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(imageVector = Icons.Default.Tune, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(15.dp))
                    Text(text = "Benchmark Settings (${benchmarkSettings.runMode.label})", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            val curTemp = HardwareThermalMonitor.getBatteryTemperature(context)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF1E1E22),
                border = BorderStroke(1.dp, Color(0xFF2A2A2A)),
                modifier = Modifier.clickable { showThermalDialog = true },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Thermostat,
                        contentDescription = null,
                        tint = if (curTemp >= 38f) Color(0xFFFF5252) else Color(0xFF00E676),
                        modifier = Modifier.size(14.dp),
                    )
                    Text(text = "${String.format("%.1f", curTemp)}°C (Tap for Graph)", color = Color.LightGray, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        // Candidate Selector Card
        BenchmarkCandidateSelector(
            availableModels = availableModels,
            selectedCandidates = selectedCandidates,
            onToggleCandidate = { candidate ->
                selectedCandidates = if (selectedCandidates.any { it.uniqueKey == candidate.uniqueKey }) {
                    selectedCandidates.filterNot { it.uniqueKey == candidate.uniqueKey }.toSet()
                } else {
                    selectedCandidates + candidate
                }
            },
            activeModality = null,
        )

        // Prompt Queue Card (Prompt 1 + Follow-ups)
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF18181C)),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Benchmark Evaluation Prompt(s)",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )

                prompts.forEachIndexed { index, promptText ->
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (index == 0) "Primary Prompt (Turn 1):" else "Follow-up Prompt (Turn ${index + 1}):",
                                color = if (index == 0) Color(0xFF00E676) else Color(0xFF00B0FF),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (index > 0) {
                                TextButton(
                                    onClick = { prompts = prompts.filterIndexed { i, _ -> i != index } },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                    modifier = Modifier.height(24.dp),
                                ) {
                                    Text("Remove", color = Color(0xFFFF5252), fontSize = 11.sp)
                                }
                            }
                        }

                        OutlinedTextField(
                            value = promptText,
                            onValueChange = { newTxt ->
                                prompts = prompts.mapIndexed { i, txt -> if (i == index) newTxt else txt }
                            },
                            placeholder = { Text("Enter prompt text...", fontSize = 12.sp, color = Color.Gray) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color(0xFF00E676),
                                unfocusedBorderColor = Color(0xFF333333),
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                            ),
                            maxLines = 3,
                        )
                    }
                }

                // Add Follow-up Prompt Button & Run Button
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = { prompts = prompts + "Now summarize the above in exactly ten words." },
                        border = BorderStroke(1.dp, Color(0xFF00B0FF)),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = Color(0xFF00B0FF), modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Add Follow-up Prompt", color = Color(0xFF00B0FF), fontSize = 12.sp)
                    }

                    Button(
                        onClick = {
                            if (selectedCandidates.size >= 2 && prompts.all { it.isNotBlank() }) {
                                cancelRequested = false
                                isBenchmarkRunning = true
                                isResultsViewActive = true
                                suiteStartingTemp = HardwareThermalMonitor.getBatteryTemperature(context)
                                thermalPoints = listOf(BenchmarkThermalPoint(System.currentTimeMillis(), suiteStartingTemp, "Suite Started"))

                                coroutineScope.launch {
                                    runSerialBenchmarkSuite(
                                        context = context,
                                        client = bindxClient,
                                        candidates = selectedCandidates.toList(),
                                        prompts = prompts,
                                        settings = benchmarkSettings,
                                        onUpdateResult = { res ->
                                            results = results + (res.candidate.uniqueKey to res)
                                        },
                                        onRecordThermal = { pt ->
                                            thermalPoints = thermalPoints + pt
                                        },
                                        onStatusChange = { idx, status ->
                                            currentRunningCandidateIndex = idx
                                            cooldownStatusText = status
                                        },
                                        isCancelRequested = { cancelRequested },
                                    )
                                    isBenchmarkRunning = false
                                    currentRunningCandidateIndex = -1
                                    cooldownStatusText = null
                                }
                            }
                        },
                        enabled = selectedCandidates.size >= 2 && prompts.all { it.isNotBlank() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Run Benchmark", color = Color.Black, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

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
    currentTempCelsius: Float,
    onStop: () -> Unit,
    onBackToSetup: () -> Unit,
    onOpenThermalGraph: () -> Unit,
    onCopyMarkdown: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coroutineScope = rememberCoroutineScope()
    // Total pages = Candidates count + 1 (for Summary Matrix on final page)
    val pageCount = candidates.size + 1
    val pagerState = rememberPagerState(pageCount = { pageCount })

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF141416))
            .statusBarsPadding()
            .displayCutoutPadding()
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Top Bar: Back, Status Indicator, Prev/Next buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = onBackToSetup, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Setup", tint = Color.White)
                }
                Column {
                    val pageTitle = if (pagerState.currentPage < candidates.size) {
                        "Model ${pagerState.currentPage + 1} of ${candidates.size}"
                    } else {
                        "Summary Matrix"
                    }
                    Text(text = pageTitle, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (isBenchmarkRunning) (cooldownStatusText ?: "Running benchmark suite...") else "Benchmark Completed",
                        color = if (isBenchmarkRunning) Color(0xFF00E676) else Color.Gray,
                        fontSize = 11.sp,
                    )
                }
            }

            // Thermal & Stop / Prev-Next controls
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF1E1E22),
                    border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
                    modifier = Modifier.clickable(onClick = onOpenThermalGraph),
                ) {
                    Row(modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Thermostat, contentDescription = null, tint = Color(0xFFFF5252), modifier = Modifier.size(13.dp))
                        Text(text = "${String.format("%.1f", currentTempCelsius)}°C", color = Color.LightGray, fontSize = 11.sp)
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
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                BenchmarkSummaryMatrixView(
                    results = results.values.toList(),
                    onCopyMarkdown = onCopyMarkdown,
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
    modifier: Modifier = Modifier,
) {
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
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text(
                                text = candidate.displayLabel,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${candidate.model.format} · ${candidate.model.sizeMb} MB · Modality: ${candidate.model.modality}",
                                color = Color.Gray,
                                fontSize = 11.sp,
                            )
                        }

                        val statusBadge = when {
                            result?.isRunning == true -> "Running..."
                            result?.errorMessage != null -> "Failed"
                            result?.isFinished == true -> "Finished"
                            else -> "Pending"
                        }
                        val statusColor = when {
                            result?.isRunning == true -> Color(0xFF00E676)
                            result?.errorMessage != null -> Color(0xFFFF5252)
                            result?.isFinished == true -> Color(0xFF00B0FF)
                            else -> Color.Gray
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = statusColor.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, statusColor.copy(alpha = 0.6f)),
                        ) {
                            Text(
                                text = statusBadge,
                                color = statusColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }

                    // Telemetry Stats Row
                    if (result != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val firstTtft = result.turns.firstOrNull()?.ttftMs ?: 0L
                            MetricPill(label = "TTFT", value = if (firstTtft > 0) "${firstTtft}ms" else "---", color = Color(0xFF00B0FF))
                            MetricPill(label = "Throughput", value = if (result.overallTokPerSec > 0) String.format("%.1f t/s", result.overallTokPerSec) else "---", color = Color(0xFF00E676))
                            MetricPill(label = "Tokens", value = "${result.totalTokens}", color = Color(0xFFF59E0B))
                            MetricPill(label = "Total Duration", value = String.format("%.2fs", result.totalDurationMs / 1000.0), color = Color(0xFFEC4899))
                            MetricPill(label = "ΔTemp", value = "+${String.format("%.1f", result.tempDeltaCelsius)}°C", color = Color(0xFFFF5252))
                        }
                    }
                }
            }

            // Rendered Conversation View (Prompts + Streaming/Finished Responses)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (result == null) {
                    Box(modifier = Modifier.fillMaxSize().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                        Text("Waiting in benchmark queue...", color = Color.Gray, fontSize = 13.sp)
                    }
                } else {
                    if (result.errorMessage != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF381818),
                            border = BorderStroke(1.dp, Color(0xFFFF5252)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Engine Error: ${result.errorMessage}",
                                color = Color(0xFFFF5252),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }

                    // Render completed turns
                    result.turns.forEachIndexed { turnIdx, turn ->
                        UserMessageBubble(
                            text = turn.prompt,
                        )
                        AssistantMessageBubble(
                            text = turn.response,
                            isGenerating = false,
                            modelName = candidate.model.displayName,
                        )
                    }

                    // Render active in-flight turn
                    if (result.isRunning) {
                        val activeTurnIdx = result.turns.size
                        if (activeTurnIdx < prompts.size) {
                            UserMessageBubble(
                                text = prompts[activeTurnIdx],
                            )
                        }
                        AssistantMessageBubble(
                            text = result.currentStreamingResponse,
                            isGenerating = true,
                            modelName = candidate.model.displayName,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Execution runner running Load -> Turn 1 -> Turn 2 -> Unload -> Cooldown serially.
 */
private suspend fun runSerialBenchmarkSuite(
    context: Context,
    client: BindXClient?,
    candidates: List<BenchmarkCandidate>,
    prompts: List<String>,
    settings: BenchmarkSettings,
    onUpdateResult: (BenchmarkCandidateResult) -> Unit,
    onRecordThermal: (BenchmarkThermalPoint) -> Unit,
    onStatusChange: (Int, String?) -> Unit,
    isCancelRequested: () -> Boolean,
) {
    if (client == null) return

    for ((index, candidate) in candidates.withIndex()) {
        if (isCancelRequested()) break

        val startTemp = HardwareThermalMonitor.getBatteryTemperature(context)
        onRecordThermal(BenchmarkThermalPoint(System.currentTimeMillis(), startTemp, "Start: ${candidate.model.displayName}"))

        var result = BenchmarkCandidateResult(
            candidate = candidate,
            isRunning = true,
            startTempCelsius = startTemp,
        )
        onUpdateResult(result)
        onStatusChange(index, null)

        val completedTurns = mutableListOf<TurnResult>()
        var suiteTokens = 0
        var totalDuration = 0L

        try {
            sendUnloadBroadcast(context)
            delay(250)

            // Warm Priming if enabled
            if (settings.runMode == BenchmarkRunMode.WARM_PRIMED) {
                onStatusChange(index, "Priming ${candidate.model.displayName}...")
                val primeReq = InferenceRequest(
                    requestId = UUID.randomUUID().toString(),
                    prompt = "Hi",
                    modality = Modality.TEXT_LLM,
                    preferredModelId = candidate.model.id,
                    executionMode = ExecutionMode.INTERACTIVE,
                    textParams = TextGenerationParams(temperature = 0.7f, maxTokens = 4),
                )
                try {
                    client.streamEvents(primeReq).collect {}
                } catch (_: Throwable) {}
                delay(150)
            }

            // Execute each prompt in queue
            for ((turnIdx, promptText) in prompts.withIndex()) {
                if (isCancelRequested()) break
                onStatusChange(index, "Generating Turn ${turnIdx + 1} with ${candidate.model.displayName}...")

                val turnStartTime = System.currentTimeMillis()
                var firstTokenTime = 0L
                var tokenCount = 0
                val sb = StringBuilder()

                val req = InferenceRequest(
                    requestId = UUID.randomUUID().toString(),
                    prompt = promptText,
                    modality = candidate.model.modality.ifBlank { Modality.TEXT_LLM },
                    preferredModelId = candidate.model.id,
                    executionMode = ExecutionMode.INTERACTIVE,
                    textParams = TextGenerationParams(
                        temperature = settings.temperature,
                        maxTokens = settings.maxTokens,
                        applyChatTemplate = true,
                        thoughtTier = settings.thoughtTier,
                    ),
                )

                client.streamEvents(req)
                    .catch { e ->
                        result = result.copy(errorMessage = e.message ?: "Stream error")
                    }
                    .collect { event ->
                        when (event) {
                            is InferenceEvent.Token -> {
                                if (firstTokenTime == 0L) {
                                    firstTokenTime = System.currentTimeMillis()
                                }
                                tokenCount++
                                sb.append(event.text)
                                result = result.copy(currentStreamingResponse = sb.toString())
                                onUpdateResult(result)
                            }
                            is InferenceEvent.Error -> {
                                result = result.copy(errorMessage = event.message)
                            }
                            else -> {}
                        }
                    }

                val turnEndTime = System.currentTimeMillis()
                val turnDuration = turnEndTime - turnStartTime
                val ttft = if (firstTokenTime > 0) firstTokenTime - turnStartTime else 0L
                val tps = if (turnDuration > 0 && tokenCount > 0) (tokenCount.toDouble() / (turnDuration / 1000.0)) else 0.0

                completedTurns.add(
                    TurnResult(
                        prompt = promptText,
                        response = sb.toString(),
                        ttftMs = ttft,
                        tokPerSec = tps,
                        tokens = tokenCount,
                        durationMs = turnDuration,
                    )
                )

                suiteTokens += tokenCount
                totalDuration += turnDuration

                result = result.copy(
                    turns = completedTurns.toList(),
                    currentStreamingResponse = "",
                    totalTokens = suiteTokens,
                    totalDurationMs = totalDuration,
                )
                onUpdateResult(result)
            }
        } catch (e: Exception) {
            result = result.copy(errorMessage = e.message ?: "Execution failed")
        } finally {
            val endTemp = HardwareThermalMonitor.getBatteryTemperature(context)
            onRecordThermal(BenchmarkThermalPoint(System.currentTimeMillis(), endTemp, "End: ${candidate.model.displayName}"))

            result = result.copy(
                isRunning = false,
                isFinished = true,
                endTempCelsius = endTemp,
            )
            onUpdateResult(result)

            sendUnloadBroadcast(context)
            delay(250)

            // Adaptive Cooldown pause
            if (settings.enableThermalCooldown && index < candidates.size - 1 && !isCancelRequested()) {
                val currentTemp = HardwareThermalMonitor.getBatteryTemperature(context)
                if (currentTemp > settings.cooldownTargetCelsius) {
                    onRecordThermal(BenchmarkThermalPoint(System.currentTimeMillis(), currentTemp, "Cooldown Start", isCooldown = true))
                    for (cd in 15 downTo 1) {
                        if (isCancelRequested()) break
                        onStatusChange(index, "Cooling down SoC: ${String.format("%.1f", currentTemp)}°C (Pause ${cd}s)...")
                        delay(1000)
                    }
                    val postCdTemp = HardwareThermalMonitor.getBatteryTemperature(context)
                    onRecordThermal(BenchmarkThermalPoint(System.currentTimeMillis(), postCdTemp, "Cooldown End", isCooldown = true))
                }
            }
        }
    }
}

private fun sendUnloadBroadcast(context: Context) {
    try {
        val intent = Intent("org.bindx.runtime.action.UNLOAD_KEEP_WARM").apply {
            setPackage("org.bindx.platform")
        }
        context.startService(intent)
    } catch (_: Throwable) {}
}

@Composable
private fun MetricPill(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, color = Color.Gray, fontSize = 9.sp)
        Text(text = value, color = color, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}

/**
 * Tabular Performance Matrix on the final swipable page.
 */
@Composable
fun BenchmarkSummaryMatrixView(
    results: List<BenchmarkCandidateResult>,
    onCopyMarkdown: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF16161A)),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .padding(12.dp)
                .fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Summary Performance Matrix",
                    color = Color.White,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                )
                Button(
                    onClick = onCopyMarkdown,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222228)),
                    border = BorderStroke(1.dp, Color(0xFF333333)),
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(13.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Copy Markdown", color = Color(0xFF00E676), fontSize = 11.sp)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // Table Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF222226), RoundedCornerShape(4.dp))
                        .padding(vertical = 6.dp, horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Model", color = Color.Gray, fontSize = 10.5.sp, modifier = Modifier.weight(1.5f), fontWeight = FontWeight.Bold)
                    Text("TTFT", color = Color.Gray, fontSize = 10.5.sp, modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Text("Tok/s", color = Color.Gray, fontSize = 10.5.sp, modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Text("Total", color = Color.Gray, fontSize = 10.5.sp, modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Text("ΔTemp", color = Color.Gray, fontSize = 10.5.sp, modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold)
                }

                results.forEach { res ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp, horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = res.candidate.displayLabel,
                            color = Color.White,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1.5f),
                        )
                        val firstTtft = res.turns.firstOrNull()?.ttftMs ?: 0L
                        Text(
                            text = if (firstTtft > 0) "${firstTtft}ms" else "---",
                            color = Color(0xFF00B0FF),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (res.overallTokPerSec > 0) String.format("%.1f", res.overallTokPerSec) else "---",
                            color = Color(0xFF00E676),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = String.format("%.2fs", res.totalDurationMs / 1000.0),
                            color = Color(0xFFEC4899),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "+${String.format("%.1f", res.tempDeltaCelsius)}°C",
                            color = Color(0xFFFF5252),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

private fun generateMarkdownSummary(results: List<BenchmarkCandidateResult>, prompts: List<String>): String {
    val sb = StringBuilder()
    sb.appendLine("### BindX Serial Multi-Model Benchmark Report")
    prompts.forEachIndexed { idx, p ->
        sb.appendLine("**Turn ${idx + 1} Prompt:** \"$p\"")
    }
    sb.appendLine()
    sb.appendLine("| Model | Format | TTFT (ms) | Tok/s | Total Time | Tokens | ΔTemp (°C) |")
    sb.appendLine("| :--- | :--- | :---: | :---: | :---: | :---: | :---: |")
    results.forEach { r ->
        val firstTtft = r.turns.firstOrNull()?.ttftMs ?: 0L
        sb.appendLine("| ${r.candidate.displayLabel} | ${r.candidate.model.format} | $firstTtft | ${String.format("%.1f", r.overallTokPerSec)} | ${String.format("%.2fs", r.totalDurationMs / 1000.0)} | ${r.totalTokens} | +${String.format("%.1f", r.tempDeltaCelsius)} |")
    }
    return sb.toString()
}
