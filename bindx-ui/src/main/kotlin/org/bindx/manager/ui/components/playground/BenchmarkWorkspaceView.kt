package org.bindx.manager.ui.components.playground

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.client.BindXClient
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.attachment.ImageAttachmentPicker
import org.bindx.runtime.common.hardware.HardwareThermalMonitor
import org.bindx.runtime.common.ui.BitmapGalleryActions
import org.bindx.runtime.common.ui.FullscreenImageViewer

/** Tasks offered in the Benchmark chooser. */
internal val BENCHMARK_TASKS_OFFERED = listOf(BenchmarkTask.TEXT, BenchmarkTask.TTS, BenchmarkTask.STT, BenchmarkTask.IMAGE)

/**
 * Top-Level Benchmark Workspace Tab View.
 *
 * SPRINT_25:
 * - 4th Tab in ManagerDashboard
 * - Benchmark Calibration with compact header
 * - Dropdown-based model selection matching Playground
 * - Named Benchmark Persistence (create, save, load, and accumulate model runs)
 * - Dynamic prompt list (User can add as many follow-up prompts as wished)
 * - Dedicated full-screen Execution / Results View with parsed thinking disclosures
 * - Swipable cards with summary matrix as the final page, plus prev/next navigation
 * - Thermal progression graph dialog with periodic sampling, labeled axes, and event tags
 */
@Composable
fun BenchmarkWorkspaceView(
    availableModels: List<PlaygroundModel>,
    bindxClient: BindXClient?,
    onNavigateBack: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    val state = remember(context) {
        BenchmarkWorkspaceState(
            context = context,
            coroutineScope = coroutineScope,
            initialAvailableModels = availableModels,
        )
    }
    state.availableModels = availableModels
    state.bindxClient = bindxClient
    state.onNavigateBack = onNavigateBack

    val benchmarkImagePicker = rememberLauncherForActivityResult(ImageAttachmentPicker.contract()) { uris: List<Uri> ->
        state.onImagesPicked(uris)
    }
    state.pickBenchmarkImage = { benchmarkImagePicker.launch(ImageAttachmentPicker.MIME) }
    val benchmarkDocumentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) state.onDocumentPicked(uri)
    }
    state.pickBenchmarkDocument = { benchmarkDocumentPicker.launch(arrayOf("*/*")) }
    val benchmarkVideoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) state.onVideoPicked(uri)
    }
    state.pickBenchmarkVideo = { benchmarkVideoPicker.launch(PlaygroundVideo.MIME) }
    val benchmarkClipPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) state.addClip { BenchmarkSttInputs.importClip(context, uri) }
    }
    state.pickAudioClip = { benchmarkClipPicker.launch("audio/*") }

    val tutorial = org.bindx.manager.ui.components.rememberTutorialState(
        org.bindx.manager.ui.components.FeatureTutorials.BENCHMARK,
    )
    val imageCount = state.benchmarkImages.count { it.isImage }
    val hasVideo = state.benchmarkImages.any { it.isVideo }
    val modalityRequirements = remember(state.benchmarkTask, imageCount, hasVideo) {
        BenchmarkModalityGate.requirements(state.benchmarkTask, imageCount, hasVideo)
    }
    state.attachBenchmarkEffects(modalityRequirements)

    BackHandler(enabled = true) {
        when {
            state.previewBitmap != null -> state.previewBitmap = null
            state.expandedPromptIndex != null -> state.expandedPromptIndex = null
            state.showThermalDialog -> state.showThermalDialog = false
            state.showExpectedAnswerInfoDialog -> state.showExpectedAnswerInfoDialog = false
            state.pendingChange != null -> state.pendingChange = null
            state.pendingOpen != null -> state.pendingOpen = null
            state.showSaveDialog -> state.showSaveDialog = false
            state.isSettingsFullScreen -> state.isSettingsFullScreen = false
            state.isResultsViewActive -> state.isResultsViewActive = false
            else -> state.onNavigateBack()
        }
    }

    if (state.BenchmarkWorkspaceChrome(modifier, clipboardManager)) return
    state.BenchmarkWorkspaceSections(modifier, tutorial, modalityRequirements)
    val preview = state.previewBitmap
    if (preview != null) {
        FullscreenImageViewer(
            bitmap = preview,
            alt = state.previewTitle,
            specs = state.previewSpecs,
            onDismiss = { state.previewBitmap = null },
            onSave = { BitmapGalleryActions.saveToGallery(context, preview, "bindx_benchmark") },
            onCopy = { BitmapGalleryActions.copyToClipboard(context, preview, "BindX Benchmark Image") },
            titleFallback = "Benchmark Image",
        )
    }
}

@Composable
internal fun BenchmarkWorkspaceState.BenchmarkWorkspaceChrome(
    modifier: Modifier,
    clipboardManager: androidx.compose.ui.platform.ClipboardManager,
): Boolean {
    val turnLabels = if (benchmarkTask == BenchmarkTask.STT) benchmarkClips.map { it.label } else prompts

    if (loadErrors.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { loadErrors = emptyList() },
            title = { Text("Saved benchmarks not loaded", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = { Text(loadErrors.joinToString("\n"), color = Color(0xFFDDDDDD), fontSize = 12.5.sp) },
            confirmButton = { TextButton(onClick = { loadErrors = emptyList() }) { Text("OK", color = Color(0xFF00E676)) } },
            containerColor = Color(0xFF1E1E24),
        )
    }

    // Results invalidation (C18): settings, prompt, image or clip edits on a benchmark with results.
    pendingChange?.let { apply ->
        AlertDialog(
            onDismissRequest = { pendingChange = null },
            title = { Text("Results no longer match", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "This change invalidates the results of '$currentBenchmarkName'.",
                    color = Color(0xFFDDDDDD),
                    fontSize = 12.5.sp,
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    // Old benchmark keeps its saved results; the edit continues under a new name.
                    TextButton(
                        onClick = {
                            pendingChange = null
                            apply()
                            results = emptyMap()
                            clearSuiteThermal()
                            newBenchmarkNameInput = "$currentBenchmarkName (Modified)"
                            isSettingsFullScreen = false
                            showSaveDialog = true
                        },
                    ) {
                        Text("Save as new benchmark", color = Color(0xFF00E676), fontWeight = FontWeight.Bold)
                    }
                    TextButton(
                        onClick = {
                            pendingChange = null
                            apply()
                            results = emptyMap()
                            clearSuiteThermal()
                            autoSaveResults(emptyMap(), evenWithoutResults = true)
                        },
                    ) {
                        Text("Clear results", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold)
                    }
                    TextButton(onClick = { pendingChange = null }) {
                        Text("Cancel", color = Color.Gray)
                    }
                }
            },
            containerColor = Color(0xFF1E1E24),
        )
    }

    // Full-screen Settings sub-view
    if (isSettingsFullScreen) {
        BenchmarkSettingsFullScreen(
            settings = benchmarkSettings,
            task = benchmarkTask,
            onSettingsChange = { newSettings ->
                if (newSettings != benchmarkSettings) guardedEdit { benchmarkSettings = newSettings }
            },
            onBack = { isSettingsFullScreen = false },
            modifier = modifier,
        )
        return true
    }

    // Thermal Graph Dialog (Full-screen view)
    if (showThermalDialog) {
        val focusKey = thermalGraphModelKey
        val focusResult = focusKey?.let { results[it] }
        val graphPoints = if (focusKey == null) {
            thermalPoints
        } else {
            BenchmarkThermalSeries.modelGraph(focusKey, thermalPoints, focusResult?.thermalPoints.orEmpty(), focusResult?.isRunning == true)
        }
        val graphBaseline = if (focusKey == null) {
            suiteStartingTemp
        } else {
            focusResult?.startTempCelsius?.takeIf { it > 0f } ?: graphPoints.firstOrNull()?.tempCelsius ?: suiteStartingTemp
        }
        BenchmarkThermalGraphDialog(
            points = graphPoints,
            startingTemp = graphBaseline,
            live = if (focusKey == null) isBenchmarkRunning else focusResult?.isRunning == true,
            onDismiss = { showThermalDialog = false },
            modifier = modifier,
            title = if (focusKey == null) "Recent run" else focusResult?.candidate?.displayLabel ?: "Model run",
        )
        return true
    }

    // Expected Answer (Eval) Info Dialog
    if (showExpectedAnswerInfoDialog) {
        AlertDialog(
            onDismissRequest = { showExpectedAnswerInfoDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(20.dp))
                    Text("Automated Answer Verification", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Specify an expected answer or key phrase to automatically verify accuracy for each turn.",
                        color = Color(0xFFDDDDDD),
                        fontSize = 12.5.sp,
                    )
                    Text(
                        text = "• Verification strips internal reasoning (<think> tags) and tests the final response.\n" +
                            "• Matches case-insensitively as a substring or exact token.\n" +
                            "• Adds an 'Eval' column in the Summary Matrix showing PASS or FAIL.",
                        color = Color.Gray,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showExpectedAnswerInfoDialog = false }) {
                    Text("Got It", color = Color(0xFF00E676), fontWeight = FontWeight.Bold)
                }
            },
            containerColor = Color(0xFF1E1E24),
        )
    }

    // Save Named Benchmark Dialog
    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Save Benchmark Configuration", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter a unique name to save the current parameters, prompts, and candidate models.", color = Color.Gray, fontSize = 12.sp)
                    OutlinedTextField(
                        value = newBenchmarkNameInput,
                        onValueChange = { newBenchmarkNameInput = it },
                        placeholder = { Text("e.g. Reasoning Depth Suite") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFF00E676),
                            unfocusedBorderColor = Color(0xFF333333),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                        ),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = newBenchmarkNameInput.trim().ifBlank { "Benchmark ${savedBenchmarks.size + 1}" }
                        val config = currentConfig(results).copy(name = name)
                        BenchmarkStorageManager.saveBenchmark(context, config)
                        val userSaved = BenchmarkStorageManager.loadAllBenchmarks(context)
                        // Same merge as everywhere else: a preset is hidden only by a save of its own (name, task) slot.
                        savedBenchmarks = BenchmarkTaskScope.withPresets(userSaved, SAMPLE_BENCHMARKS)
                        currentBenchmarkName = name
                        showSaveDialog = false
                    },
                ) {
                    Text("Save", color = Color(0xFF00E676), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text("Cancel", color = Color.Gray)
                }
            },
            containerColor = Color(0xFF1E1E24),
        )
    }

    pendingOpen?.let { target ->
        val unsaved = BenchmarkEntries.savedResultCount(currentConfig(results)) > 0
        AlertDialog(
            onDismissRequest = { pendingOpen = null },
            title = {
                Text(
                    if (unsaved) "Save benchmark results?" else "Benchmark is running",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    if (unsaved) {
                        "Results for '$currentBenchmarkName' are not saved. Opening '${target.name}' discards them."
                    } else {
                        "'$currentBenchmarkName' is still running. Opening '${target.name}' stops it."
                    },
                    color = Color(0xFFDDDDDD),
                    fontSize = 12.5.sp,
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (unsaved) {
                        TextButton(onClick = { confirmOpen(save = true) }) {
                            Text("Save", color = Color(0xFF00E676), fontWeight = FontWeight.Bold)
                        }
                        TextButton(onClick = { confirmOpen(save = false) }) {
                            Text("Discard", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold)
                        }
                    } else {
                        TextButton(onClick = { confirmOpen(save = false) }) {
                            Text("Stop and switch", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold)
                        }
                    }
                    TextButton(onClick = { pendingOpen = null }) {
                        Text("Cancel", color = Color.Gray)
                    }
                }
            },
            containerColor = Color(0xFF1E1E24),
        )
    }

    pendingRemoval?.let { removal ->
        val names = removal.entries.map { it.model.displayName }.distinct().joinToString()
        BenchmarkConfirmDialog(
            title = "Remove $names?",
            message = removal.message,
            confirmLabel = "Remove",
            onConfirm = {
                pendingRemoval = null
                removeEntries(removal.entries)
            },
            onDismiss = { pendingRemoval = null },
        )
    }
    pendingDeleteConfig?.let { config ->
        val n = BenchmarkEntries.savedResultCount(config)
        BenchmarkConfirmDialog(
            title = "Delete ${config.name} \u00B7 ${BenchmarkTaskScope.task(config).label}?",
            message = "Deletes $n ${if (n == 1) "result" else "results"}.",
            confirmLabel = "Delete",
            onConfirm = {
                pendingDeleteConfig = null
                deleteSaved(config)
            },
            onDismiss = { pendingDeleteConfig = null },
        )
    }

    // Matrix, results pages, Copy MD and run controls only ever see the selected task's results.
    val taskResults = BenchmarkTaskScope.resultsFor(results, benchmarkTask)

    // If Results View is active, load dedicated execution/results full-screen
    if (isResultsViewActive) {
        BenchmarkResultsFullScreen(
            candidates = selectedCandidates.toList(),
            prompts = turnLabels,
            results = taskResults,
            isBenchmarkRunning = isBenchmarkRunning,
            currentRunningCandidateIndex = currentRunningCandidateIndex,
            cooldownStatusText = cooldownStatusText,
            isCoolingDown = isCoolingDown,
            onSkipCooldown = { skipCooldownRequested = true },
            currentExecutionStatus = currentExecutionStatus,
            currentActiveModality = currentActiveModality,
            currentTempCelsius = HardwareThermalMonitor.getBatteryTemperature(context),
            initialPageIndex = resultsInitialPageIndex,
            showEvalColumn = benchmarkSettings.enableAutomatedEval && benchmarkTask == BenchmarkTask.TEXT,
            benchmarkName = currentBenchmarkName,
            benchmarkSettings = benchmarkSettings,
            onStop = { cancelRequested = true },
            onBackToSetup = { isResultsViewActive = false },
            onOpenThermalGraph = {
                thermalGraphModelKey = null
                showThermalDialog = true
            },
            onOpenModelThermal = { key ->
                thermalGraphModelKey = key
                showThermalDialog = true
            },
            onCopyMarkdown = {
                val md = generateMarkdownSummary(
                    taskResults.values.toList(),
                    turnLabels,
                    benchmarkSettings.enableAutomatedEval && benchmarkTask == BenchmarkTask.TEXT,
                    benchmarkImages.map { img ->
                        when {
                            img.isDocument -> "${img.name} (document)"
                            img.isVideo -> "${img.name} (video)"
                            else -> img.name
                        }
                    },
                    hiddenColumns = BenchmarkMatrixColumns.loadHidden(context),
                    task = benchmarkTask,
                )
                clipboardManager.setText(AnnotatedString(md))
            },
            modifier = modifier,
        )
        return true
    }
    return false
}
