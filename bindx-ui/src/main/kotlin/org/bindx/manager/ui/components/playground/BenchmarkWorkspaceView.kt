package org.bindx.manager.ui.components.playground

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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

/**
 * Result of a single candidate model's benchmark run.
 */
data class BenchmarkCandidateResult(
    val candidate: BenchmarkCandidate,
    val responseText: String = "",
    val loadTimeMs: Long = 0L,
    val ttftMs: Long = 0L,
    val tokPerSec: Double = 0.0,
    val totalTokens: Int = 0,
    val totalDurationMs: Long = 0L,
    val peakRssMb: Long = 0L,
    val startTempCelsius: Float = 0.0f,
    val endTempCelsius: Float = 0.0f,
    val isRunning: Boolean = false,
    val errorMessage: String? = null,
) {
    val tempDeltaCelsius: Float get() = (endTempCelsius - startTempCelsius).coerceAtLeast(0.0f)
}

/**
 * Interactive Serial Benchmark Workspace View.
 *
 * SPRINT_25 Tasks 1-7:
 * - Candidate selector (≥ 2 models)
 * - Standardized settings drawer
 * - Serial execution runner (Unload → Cooldown → Load → Infer → Measure → Unload)
 * - Swipable comparative output cards with sticky telemetry headers
 * - Summary comparison matrix table with Markdown export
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
    var isSettingsSheetOpen by remember { mutableStateOf(false) }
    var showGuidanceCard by remember { mutableStateOf(true) }
    var showSummaryMatrix by remember { mutableStateOf(false) }

    // Prompt input
    var promptInput by remember { mutableStateOf("Explain quantum computing in three clear, simple sentences.") }

    // Execution state
    var isBenchmarkRunning by remember { mutableStateOf(false) }
    var currentRunningCandidateIndex by remember { mutableIntStateOf(-1) }
    var cooldownStatusText by remember { mutableStateOf<String?>(null) }
    var cancelRequested by remember { mutableStateOf(false) }

    // Results per candidate key
    var results by remember { mutableStateOf(mapOf<String, BenchmarkCandidateResult>()) }

    // Pre-run guidance dismiss handler
    val onDismissGuidance: (Boolean) -> Unit = { dontShowAgain ->
        showGuidanceCard = false
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Guidance card if active
        if (showGuidanceCard) {
            BenchmarkPreRunGuidanceCard(
                candidateCount = selectedCandidates.size,
                visible = showGuidanceCard,
                onDismiss = onDismissGuidance,
            )
        }

        // Top Controls: Settings Button & Candidate Picker Toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF222228),
                    border = BorderStroke(1.dp, Color(0xFF333333)),
                    modifier = Modifier.clickable { isSettingsSheetOpen = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = Color(0xFF00E676),
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Settings (${benchmarkSettings.runMode.label})",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                // Thermal Live Badge
                val currentTemp = remember(isBenchmarkRunning) {
                    HardwareThermalMonitor.getBatteryTemperature(context)
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF1E1E22),
                    border = BorderStroke(1.dp, Color(0xFF2A2A2A)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Thermostat,
                            contentDescription = null,
                            tint = if (currentTemp >= 38f) Color(0xFFFF5252) else Color(0xFF00E676),
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "${String.format("%.1f", currentTemp)}°C",
                            color = Color.LightGray,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            // Summary Matrix Toggle
            if (results.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (showSummaryMatrix) Color(0xFF1E3A2B) else Color(0xFF222228),
                    border = BorderStroke(1.dp, if (showSummaryMatrix) Color(0xFF00E676) else Color(0xFF333333)),
                    modifier = Modifier.clickable { showSummaryMatrix = !showSummaryMatrix },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.TableChart,
                            contentDescription = null,
                            tint = if (showSummaryMatrix) Color(0xFF00E676) else Color.Gray,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Summary",
                            color = if (showSummaryMatrix) Color(0xFF00E676) else Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        // Candidate Selection Section
        BenchmarkCandidateSelector(
            availableModels = availableModels,
            selectedCandidates = selectedCandidates,
            onToggleCandidate = { candidate ->
                if (!isBenchmarkRunning) {
                    selectedCandidates = if (selectedCandidates.any { it.uniqueKey == candidate.uniqueKey }) {
                        selectedCandidates.filterNot { it.uniqueKey == candidate.uniqueKey }.toSet()
                    } else {
                        selectedCandidates + candidate
                    }
                }
            },
            activeModality = null,
        )

        // Benchmark Prompt Input Box
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A)),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, Color(0xFF2A2A2A)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Standardized Prompt (Delivered to all models):",
                    color = Color.Gray,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedTextField(
                    value = promptInput,
                    onValueChange = { if (!isBenchmarkRunning) promptInput = it },
                    placeholder = { Text("Enter prompt to evaluate across models...", fontSize = 12.sp, color = Color.Gray) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFF00E676),
                        unfocusedBorderColor = Color(0xFF333333),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                    ),
                    maxLines = 3,
                )

                // Run / Cancel Button & Status
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (cooldownStatusText != null) {
                        Text(
                            text = cooldownStatusText ?: "",
                            color = Color(0xFF00E676),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    } else if (isBenchmarkRunning) {
                        Text(
                            text = "Running model ${currentRunningCandidateIndex + 1} of ${selectedCandidates.size}...",
                            color = Color(0xFF00E676),
                            fontSize = 11.sp,
                        )
                    } else {
                        Text(
                            text = "${selectedCandidates.size} models ready",
                            color = Color.Gray,
                            fontSize = 11.sp,
                        )
                    }

                    if (isBenchmarkRunning) {
                        Button(
                            onClick = { cancelRequested = true },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252)),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Stop", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Button(
                            onClick = {
                                if (selectedCandidates.size >= 2 && promptInput.isNotBlank()) {
                                    cancelRequested = false
                                    isBenchmarkRunning = true
                                    coroutineScope.launch {
                                        runSerialBenchmark(
                                            context = context,
                                            client = bindxClient,
                                            candidates = selectedCandidates.toList(),
                                            prompt = promptInput,
                                            settings = benchmarkSettings,
                                            onUpdateResult = { res ->
                                                results = results + (res.candidate.uniqueKey to res)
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
                            enabled = selectedCandidates.size >= 2 && promptInput.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Run Benchmark", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Swipable Output Cards or Summary Matrix View
        if (showSummaryMatrix) {
            BenchmarkSummaryMatrixView(
                results = results.values.toList(),
                onCopyMarkdown = {
                    val md = generateMarkdownSummary(results.values.toList(), promptInput)
                    clipboardManager.setText(AnnotatedString(md))
                },
                modifier = Modifier.weight(1f),
            )
        } else if (results.isNotEmpty()) {
            val candidateList = selectedCandidates.toList()
            val pagerState = rememberPagerState(pageCount = { candidateList.size })

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Pager Indicators
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    candidateList.forEachIndexed { idx, candidate ->
                        val isSelected = pagerState.currentPage == idx
                        val res = results[candidate.uniqueKey]
                        val dotColor = when {
                            res?.isRunning == true -> Color(0xFF00E676)
                            res?.errorMessage != null -> Color(0xFFFF5252)
                            res != null -> Color(0xFF00B0FF)
                            else -> Color.Gray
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

                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) { page ->
                    val candidate = candidateList.getOrNull(page)
                    val result = candidate?.let { results[it.uniqueKey] }
                    if (candidate != null) {
                        BenchmarkComparativeCard(
                            candidate = candidate,
                            result = result,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        // Benchmark Settings Bottom Sheet
        if (isSettingsSheetOpen) {
            BenchmarkSettingsSheet(
                settings = benchmarkSettings,
                onSettingsChange = { benchmarkSettings = it },
                onDismiss = { isSettingsSheetOpen = false },
            )
        }
    }
}

/**
 * Execution runner executing Load -> Infer -> Unload serially across candidate models.
 */
private suspend fun runSerialBenchmark(
    context: Context,
    client: BindXClient?,
    candidates: List<BenchmarkCandidate>,
    prompt: String,
    settings: BenchmarkSettings,
    onUpdateResult: (BenchmarkCandidateResult) -> Unit,
    onStatusChange: (Int, String?) -> Unit,
    isCancelRequested: () -> Boolean,
) {
    if (client == null) return

    for ((index, candidate) in candidates.withIndex()) {
        if (isCancelRequested()) break

        val startTemp = HardwareThermalMonitor.getBatteryTemperature(context)
        var result = BenchmarkCandidateResult(
            candidate = candidate,
            isRunning = true,
            startTempCelsius = startTemp,
        )
        onUpdateResult(result)
        onStatusChange(index, null)

        val startTime = System.currentTimeMillis()
        var firstTokenTime = 0L
        var tokenCount = 0
        val sb = StringBuilder()

        try {
            // Signal unload via intent broadcast to purge prior resident engine
            sendUnloadBroadcast(context)
            delay(250) // Settle wait

            // If warm primed run mode, send a quick handshake prompt first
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

            onStatusChange(index, "Generating with ${candidate.model.displayName}...")
            val req = InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = prompt,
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
                            result = result.copy(responseText = sb.toString())
                            onUpdateResult(result)
                        }
                        is InferenceEvent.Complete -> {
                            // Turn completed
                        }
                        is InferenceEvent.Error -> {
                            result = result.copy(errorMessage = event.message)
                        }
                        else -> {}
                    }
                }
        } catch (e: Exception) {
            result = result.copy(errorMessage = e.message ?: "Execution failed")
        } finally {
            val endTime = System.currentTimeMillis()
            val endTemp = HardwareThermalMonitor.getBatteryTemperature(context)
            val ttft = if (firstTokenTime > 0) firstTokenTime - startTime else 0L
            val duration = endTime - startTime
            val tokPerSec = if (duration > 0 && tokenCount > 0) (tokenCount.toDouble() / (duration / 1000.0)) else 0.0

            result = result.copy(
                isRunning = false,
                responseText = sb.toString(),
                ttftMs = ttft,
                totalTokens = tokenCount,
                totalDurationMs = duration,
                tokPerSec = tokPerSec,
                endTempCelsius = endTemp,
            )
            onUpdateResult(result)

            // Strictly trigger unload broadcast to clean up candidate engine
            sendUnloadBroadcast(context)
            delay(250)

            // Adaptive Cooldown if thermal rise is detected and enabled
            if (settings.enableThermalCooldown && index < candidates.size - 1 && !isCancelRequested()) {
                val currentTemp = HardwareThermalMonitor.getBatteryTemperature(context)
                if (currentTemp > settings.cooldownTargetCelsius) {
                    for (cd in 15 downTo 1) {
                        if (isCancelRequested()) break
                        onStatusChange(index, "Cooling down SoC: ${String.format("%.1f", currentTemp)}°C (Pause ${cd}s)...")
                        delay(1000)
                    }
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

/**
 * Individual Swipable Card showing candidate output with sticky telemetry header.
 */
@Composable
fun BenchmarkComparativeCard(
    candidate: BenchmarkCandidate,
    result: BenchmarkCandidateResult?,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF161618)),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Sticky Telemetry Header
            Surface(
                color = Color(0xFF1F1F24),
                border = BorderStroke(0.dp, Color.Transparent),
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
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${candidate.model.format} · ${candidate.model.sizeMb} MB",
                                color = Color.Gray,
                                fontSize = 11.sp,
                            )
                        }

                        if (result?.isRunning == true) {
                            CircularProgressIndicator(
                                color = Color(0xFF00E676),
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    // Key Metrics Pill
                    if (result != null && !result.isRunning) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MetricPill(label = "TTFT", value = if (result.ttftMs > 0) "${result.ttftMs}ms" else "---", color = Color(0xFF00B0FF))
                            MetricPill(label = "Throughput", value = if (result.tokPerSec > 0) String.format("%.1f t/s", result.tokPerSec) else "---", color = Color(0xFF00E676))
                            MetricPill(label = "Tokens", value = "${result.totalTokens}", color = Color(0xFFF59E0B))
                            MetricPill(label = "Total", value = String.format("%.2fs", result.totalDurationMs / 1000.0), color = Color(0xFFEC4899))
                            MetricPill(label = "ΔTemp", value = "+${String.format("%.1f", result.tempDeltaCelsius)}°C", color = Color(0xFFFF5252))
                        }
                    }
                }
            }

            // Generated Output Body
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (result == null) {
                    Text("Queued to run...", color = Color.Gray, fontSize = 12.sp)
                } else if (result.errorMessage != null) {
                    Text("Error: ${result.errorMessage}", color = Color(0xFFFF5252), fontSize = 12.sp)
                } else if (result.responseText.isBlank()) {
                    Text("Generating response...", color = Color.LightGray, fontSize = 12.sp)
                } else {
                    Text(
                        text = result.responseText,
                        color = Color(0xFFE0E0E0),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricPill(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, color = Color.Gray, fontSize = 9.sp)
        Text(text = value, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}

/**
 * Summary matrix table aggregating side-by-side performance metrics across evaluated models.
 */
@Composable
fun BenchmarkSummaryMatrixView(
    results: List<BenchmarkCandidateResult>,
    onCopyMarkdown: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF161618)),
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
                    text = "Performance Matrix",
                    color = Color.White,
                    fontSize = 14.sp,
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

            // Scrollable Table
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
                        Text(
                            text = if (res.ttftMs > 0) "${res.ttftMs}ms" else "---",
                            color = Color(0xFF00B0FF),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (res.tokPerSec > 0) String.format("%.1f", res.tokPerSec) else "---",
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

private fun generateMarkdownSummary(results: List<BenchmarkCandidateResult>, prompt: String): String {
    val sb = StringBuilder()
    sb.appendLine("### BindX Serial Multi-Model Benchmark Report")
    sb.appendLine("**Prompt:** \"$prompt\"")
    sb.appendLine()
    sb.appendLine("| Model | Format | TTFT (ms) | Tok/s | Total Time | Tokens | ΔTemp (°C) |")
    sb.appendLine("| :--- | :--- | :---: | :---: | :---: | :---: | :---: |")
    results.forEach { r ->
        sb.appendLine("| ${r.candidate.displayLabel} | ${r.candidate.model.format} | ${r.ttftMs} | ${String.format("%.1f", r.tokPerSec)} | ${String.format("%.2fs", r.totalDurationMs / 1000.0)} | ${r.totalTokens} | +${String.format("%.1f", r.tempDeltaCelsius)} |")
    }
    return sb.toString()
}
