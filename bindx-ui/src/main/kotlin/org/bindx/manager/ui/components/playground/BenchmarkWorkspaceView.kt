package org.bindx.manager.ui.components.playground

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus
import org.bindx.manager.ui.components.ModelStatusParkingStrip
import org.bindx.manager.ui.components.ParkingModality
import org.bindx.manager.ui.components.ResidentModalitySlot
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.attachment.ImageAttachmentHelper
import org.bindx.runtime.common.attachment.ImageAttachmentPicker
import org.bindx.runtime.common.hardware.HardwareThermalMonitor
import org.bindx.runtime.common.ui.ModalityTags
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Tasks offered in the Benchmark chooser. */
internal val BENCHMARK_TASKS_OFFERED = listOf(BenchmarkTask.TEXT, BenchmarkTask.TTS, BenchmarkTask.STT)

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

    // Load all benchmarks (user saved configs take precedence over built-in presets)
    val initialSavedBenchmarks = remember {
        BenchmarkStorageManager.loadAllMergedBenchmarks(context)
    }
    var savedBenchmarks by remember { mutableStateOf(initialSavedBenchmarks) }
    // Saved benchmarks that failed to load (e.g. an unknown run mode); shown once, never silently replaced.
    var loadErrors by remember { mutableStateOf(BenchmarkStorageManager.loadErrors(context)) }

    // App start reopens the last-used (name, task) slot; see BenchmarkTaskScope.initial.
    val lastActiveTask = remember { BenchmarkStorageManager.getLastActiveTask(context) }
    val initialConfig = remember(availableModels) {
        BenchmarkTaskScope.initial(initialSavedBenchmarks, BenchmarkStorageManager.getLastActiveBenchmarkName(context), lastActiveTask)
    }
    val initialTask = initialConfig?.let(BenchmarkTaskScope::task) ?: lastActiveTask ?: BenchmarkTask.TEXT

    var selectedCandidates by remember {
        val candidatesFromConfig = initialConfig?.let { cfg ->
            val matching = cfg.candidateKeys
                .map { key ->
                    BenchmarkResultCodec.resolveCandidate(
                        key, availableModels, cfg.savedResults.firstOrNull { it.candidateKey == key }, BenchmarkTask.fromName(cfg.task),
                        BenchmarkResultCodec.keysOf(cfg),
                    )
                }
            // Same as applyConfig: a saved slot reopens exactly its entries, not-installed ones included; presets keep the default.
            if (matching.isNotEmpty() || !BenchmarkTaskScope.isPreset(cfg, SAMPLE_BENCHMARKS)) matching.toSet() else null
        }
        val initial = candidatesFromConfig
            ?: if (initialTask == BenchmarkTask.TEXT) {
                availableModels.take(1).map { BenchmarkAcceleration.newCandidate(it, initialTask) }.toSet()
            } else {
                emptySet()
            }
        mutableStateOf(initial)
    }
    // Installed models can change (model list still loading, or a file moved): entries follow availability.
    LaunchedEffect(availableModels) {
        selectedCandidates = selectedCandidates.map { c ->
            val m = availableModels.firstOrNull { it.id == c.model.id }
            when {
                m != null && !c.isModelAvailable -> c.copy(model = m, isModelAvailable = true)
                m == null && c.isModelAvailable -> c.copy(isModelAvailable = false)
                else -> c
            }
        }.toSet()
    }
    // Run Selected: entries the user unticked (new entries start ticked). Saved with the benchmark.
    var untickedKeys by remember { mutableStateOf(initialConfig?.untickedKeys?.toSet() ?: emptySet()) }

    var benchmarkSettings by remember {
        mutableStateOf(initialConfig?.settings ?: BenchmarkSettings())
    }
    var isSettingsFullScreen by remember { mutableStateOf(false) }
    val tutorial = org.bindx.manager.ui.components.rememberTutorialState(org.bindx.manager.ui.components.FeatureTutorials.BENCHMARK)
    var showThermalDialog by remember { mutableStateOf(false) }

    // Dynamic prompt list: Initial prompt + optional follow-ups
    var prompts by remember {
        val initPrompts = initialConfig?.prompts?.takeIf { it.isNotEmpty() }
            ?: BenchmarkTaskScope.freshPrompts(initialTask)
        mutableStateOf(initPrompts)
    }
    var expectedAnswers by remember {
        val initAnswers = initialConfig?.let { cfg ->
            if (cfg.expectedAnswers.isNotEmpty()) cfg.expectedAnswers else List(cfg.prompts.size.coerceAtLeast(1)) { "" }
        } ?: listOf("")
        mutableStateOf(initAnswers)
    }
    // Results per candidate key (Accumulated across runs & restored on startup)
    var results by remember {
        val initialResultsMap = mutableMapOf<String, BenchmarkCandidateResult>()
        initialConfig?.savedResults?.forEach { s ->
            val cand = BenchmarkResultCodec.resolveCandidate(
                s.candidateKey, availableModels, s, BenchmarkTask.fromName(initialConfig?.task), BenchmarkResultCodec.keysOf(initialConfig),
            )
            initialResultsMap[cand.uniqueKey] = BenchmarkResultCodec.toResult(cand, s)
        }
        // Only the opened task's results: Text, TTS and STT never share a matrix.
        mutableStateOf(BenchmarkTaskScope.resultsFor(initialResultsMap, BenchmarkTask.fromName(initialConfig?.task)))
    }

    // Any settings, prompt, image or clip change on a benchmark with results asks first: Clear results or Save as new.
    var pendingChange by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun guardedEdit(apply: () -> Unit) {
        if (BenchmarkEntries.resultKeys(results).isNotEmpty()) pendingChange = apply else apply()
    }

    // Shared vision test images (Task 8): sent with every turn to every candidate.
    var benchmarkImages by remember { mutableStateOf(initialConfig?.images ?: emptyList()) }
    val benchmarkImagePicker = rememberLauncherForActivityResult(ImageAttachmentPicker.contract()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val plan = ImageAttachmentPicker.plan(uris, benchmarkImages.size)
        coroutineScope.launch {
            val staged = withContext(Dispatchers.IO) {
                plan.accepted.map { uri ->
                    val meta = ImageAttachmentHelper.stagePickedImage(context, context.filesDir, uri)
                    BenchmarkImage(meta.name, meta.uriString)
                }
            }
            guardedEdit { benchmarkImages = benchmarkImages + staged }
            plan.message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        }
    }
    // Shared STT test clips (Task 8): every clip is transcribed by every candidate, one clip per turn.
    var benchmarkClips by remember { mutableStateOf(initialConfig?.clips ?: emptyList()) }
    fun addClip(load: () -> BenchmarkClip) {
        coroutineScope.launch {
            try {
                val clip = withContext(Dispatchers.IO) { load() }
                guardedEdit { benchmarkClips = benchmarkClips + clip }
            } catch (e: Exception) {
                Toast.makeText(context, "Audio import failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
    val benchmarkClipPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) addClip { BenchmarkSttInputs.importClip(context, uri) }
    }

    // Modality gating (Task 8): candidates must have every required modality; others are unselected.
    var benchmarkTask by remember { mutableStateOf(initialTask) }
    val modalityRequirements = remember(benchmarkTask, benchmarkImages.isNotEmpty()) {
        BenchmarkModalityGate.requirements(benchmarkTask, benchmarkImages.size)
    }
    // STT turns are clips, not prompts.
    val turnLabels = if (benchmarkTask == BenchmarkTask.STT) benchmarkClips.map { it.label } else prompts
    val turnInputsReady = BenchmarkRunControls.inputsReady(benchmarkTask, prompts, benchmarkClips.size)
    val voicesOf = { c: BenchmarkCandidate -> BenchmarkSpeech.voiceOptions(c.model.id, c.model.voices) }
    LaunchedEffect(modalityRequirements) {
        val normalized = BenchmarkAcceleration.normalize(
            BenchmarkSpeech.normalizeVoices(selectedCandidates.toList(), benchmarkTask, voicesOf),
            benchmarkTask,
        ).toSet()
        if (normalized != selectedCandidates) selectedCandidates = normalized
        val tagsOf = { c: BenchmarkCandidate -> ModalityTags.of(c.model.modality, c.model.modalitiesCsv) }
        // Deleted models keep their saved results; only gate models that can run.
        val (kept, removed) = BenchmarkModalityGate.prune(selectedCandidates.filter { it.isModelAvailable }, tagsOf, modalityRequirements)
        if (removed.isNotEmpty()) {
            selectedCandidates = (selectedCandidates.filterNot { it.isModelAvailable } + kept).toSet()
            val labels = removed.flatMap { c -> BenchmarkModalityGate.missing(tagsOf(c), modalityRequirements).map { it.label } }
            Toast.makeText(context, BenchmarkModalityGate.pruneNotice(removed.map { it.displayLabel }, labels), Toast.LENGTH_LONG).show()
        }
    }
    var showExpectedAnswerInfoDialog by remember { mutableStateOf(false) }
    var expandedPromptIndex by remember { mutableStateOf<Int?>(null) }

    // Benchmark Suite Name & Management
    var currentBenchmarkName by remember {
        mutableStateOf(initialConfig?.name ?: DEFAULT_BENCHMARK_NAME)
    }
    var showSaveDialog by remember { mutableStateOf(false) }
    var newBenchmarkNameInput by remember { mutableStateOf("") }
    var showBenchmarkListMenu by remember { mutableStateOf(false) }

    // Execution & Screen states
    var isResultsViewActive by remember { mutableStateOf(false) }
    var resultsInitialPageIndex by remember { mutableIntStateOf(0) }
    var isBenchmarkRunning by remember { mutableStateOf(false) }
    var currentRunningCandidateIndex by remember { mutableIntStateOf(-1) }
    // Entry keys of the active run, in run order (per-entry Queued state); empty when idle.
    var runQueueKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var currentExecutionStatus by remember { mutableStateOf<ModelChromeStatus?>(null) }
    var currentActiveModality by remember { mutableStateOf<ParkingModality?>(null) }
    var cooldownStatusText by remember { mutableStateOf<String?>(null) }
    var isCoolingDown by remember { mutableStateOf(false) }
    var skipCooldownRequested by remember { mutableStateOf(false) }
    var cancelRequested by remember { mutableStateOf(false) }

    // Thermal history points
    var thermalPoints by remember { mutableStateOf(listOf<BenchmarkThermalPoint>()) }
    var suiteStartingTemp by remember { mutableFloatStateOf(HardwareThermalMonitor.getBatteryTemperature(context)) }


    // Removing entries with results, or deleting a saved benchmark with results, asks first; null = no prompt.
    var pendingRemoval by remember { mutableStateOf<BenchmarkEntries.Removal?>(null) }
    var pendingDeleteConfig by remember { mutableStateOf<SavedBenchmarkConfig?>(null) }

    // Intercept system back button hierarchically
    BackHandler(enabled = true) {
        when {
            expandedPromptIndex != null -> expandedPromptIndex = null
            showThermalDialog -> showThermalDialog = false
            showExpectedAnswerInfoDialog -> showExpectedAnswerInfoDialog = false
            pendingChange != null -> pendingChange = null
            showSaveDialog -> showSaveDialog = false
            isSettingsFullScreen -> isSettingsFullScreen = false
            isResultsViewActive -> isResultsViewActive = false
            else -> onNavigateBack()
        }
    }

    fun autoSaveResults(currentResults: Map<String, BenchmarkCandidateResult>, evenWithoutResults: Boolean = false) {
        if (currentResults.isEmpty() && !evenWithoutResults) return
        val resultsList = selectedCandidates.map { candidate ->
            BenchmarkResultCodec.toSaved(candidate, currentResults[candidate.uniqueKey], benchmarkTask)
        }
        val config = SavedBenchmarkConfig(
            name = currentBenchmarkName,
            settings = benchmarkSettings,
            prompts = prompts,
            expectedAnswers = expectedAnswers,
            candidateKeys = selectedCandidates.map { it.uniqueKey },
            savedResults = resultsList,
            images = benchmarkImages,
            task = benchmarkTask.name,
            clips = benchmarkClips,
            untickedKeys = BenchmarkRunSelection.saved(untickedKeys, selectedCandidates),
        )
        BenchmarkStorageManager.saveBenchmark(context, config)
        BenchmarkStorageManager.setLastActive(context, currentBenchmarkName, benchmarkTask)
        savedBenchmarks = BenchmarkStorageManager.loadAllMergedBenchmarks(context)
    }

    /** Drops [entries] and their results; saves at once so deleted results stay deleted. */
    fun removeEntries(entries: List<BenchmarkCandidate>) {
        val gone = entries.map { it.uniqueKey }.toSet()
        selectedCandidates = selectedCandidates.filterNot { it.uniqueKey in gone }.toSet()
        if (results.keys.any { it in gone }) {
            results = results - gone
            autoSaveResults(results, evenWithoutResults = true)
        }
    }

    /** Remove (X) and picker untoggle: confirm only when results would be deleted. */
    fun requestRemoval(entries: List<BenchmarkCandidate>) {
        val removal = BenchmarkEntries.removal(entries, BenchmarkEntries.resultKeys(results))
        if (removal.needsConfirm) pendingRemoval = removal else removeEntries(entries)
    }

    /** Opens one saved (name, task) slot: its inputs, candidates and only its own results. */
    fun applyConfig(config: SavedBenchmarkConfig) {
        currentBenchmarkName = config.name
        BenchmarkStorageManager.setLastActive(context, config.name, BenchmarkTaskScope.task(config))
        benchmarkSettings = config.settings
        prompts = config.prompts.ifEmpty { BenchmarkTaskScope.freshPrompts(BenchmarkTaskScope.task(config)) }
        benchmarkImages = config.images
        expectedAnswers = if (config.expectedAnswers.isNotEmpty()) {
            config.expectedAnswers
        } else {
            List(prompts.size) { "" }
        }
        val candidatesList = mutableListOf<BenchmarkCandidate>()
        benchmarkTask = BenchmarkTask.fromName(config.task)
        benchmarkClips = config.clips
        config.candidateKeys.forEach { key ->
            candidatesList.add(
                BenchmarkResultCodec.resolveCandidate(
                    key, availableModels, config.savedResults.firstOrNull { it.candidateKey == key }, benchmarkTask,
                    BenchmarkResultCodec.keysOf(config),
                ),
            )
        }
        // Presets carry prompts only and keep the current entries; a saved slot opens exactly its own entries.
        if (candidatesList.isNotEmpty() || !BenchmarkTaskScope.isPreset(config, SAMPLE_BENCHMARKS)) selectedCandidates = candidatesList.toSet()
        untickedKeys = config.untickedKeys.toSet()

        // Restore previous runs and results matrix from saved config
        val restored = mutableMapOf<String, BenchmarkCandidateResult>()
        config.savedResults.forEach { s ->
            val resolved = BenchmarkResultCodec.resolveCandidate(s.candidateKey, availableModels, s, benchmarkTask, BenchmarkResultCodec.keysOf(config))
            val cand = selectedCandidates.firstOrNull { it.uniqueKey == resolved.uniqueKey } ?: resolved
            restored[cand.uniqueKey] = BenchmarkResultCodec.toResult(cand, s)
        }
        results = BenchmarkTaskScope.resultsFor(restored, benchmarkTask)
    }

    fun deleteSaved(config: SavedBenchmarkConfig) {
        BenchmarkStorageManager.deleteBenchmark(context, config.name, BenchmarkTaskScope.task(config))
        savedBenchmarks = BenchmarkStorageManager.loadAllMergedBenchmarks(context)
        if (BenchmarkTaskScope.isSlot(config, currentBenchmarkName, benchmarkTask)) {
            // The open benchmark was deleted: its results go too (the dialog said so), entries and inputs stay.
            val fallback = BenchmarkTaskScope.find(savedBenchmarks, DEFAULT_BENCHMARK_NAME, benchmarkTask)
            if (fallback != null && !config.name.equals(DEFAULT_BENCHMARK_NAME, ignoreCase = true)) {
                applyConfig(fallback)
            } else {
                currentBenchmarkName = DEFAULT_BENCHMARK_NAME
                results = emptyMap()
            }
        }
    }

    /** Task chip: saves this task's slot, then opens [task]'s own slot under the same name (empty when never run). */
    fun switchTask(task: BenchmarkTask) {
        if (task == benchmarkTask) return
        // Keep this task's inputs and picks even before it has run, so coming back restores them.
        autoSaveResults(results, evenWithoutResults = true)
        val all = BenchmarkStorageManager.loadAllMergedBenchmarks(context)
        // Text presets are Text-only: leaving one for TTS/STT opens that task's own slot, never one under the preset's name.
        val name = BenchmarkTaskScope.slotNameFor(currentBenchmarkName, task, all, SAMPLE_BENCHMARKS, DEFAULT_BENCHMARK_NAME)
        val slot = BenchmarkTaskScope.find(all, name, task)
        if (slot != null) {
            applyConfig(slot)
        } else {
            // Never saved: this task's own defaults, nothing carried over from the other task.
            currentBenchmarkName = name
            prompts = BenchmarkTaskScope.freshPrompts(task)
            expectedAnswers = List(prompts.size) { "" }
            benchmarkImages = emptyList()
            benchmarkClips = emptyList()
            benchmarkSettings = BenchmarkSettings()
            selectedCandidates = emptySet()
            benchmarkTask = task
            results = emptyMap()
            untickedKeys = emptySet()
            BenchmarkStorageManager.setLastActive(context, name, task)
        }
    }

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
        return
    }

    // Thermal Graph Dialog (Full-screen view)
    if (showThermalDialog) {
        BenchmarkThermalGraphDialog(
            points = thermalPoints,
            startingTemp = suiteStartingTemp,
            live = isBenchmarkRunning,
            onDismiss = { showThermalDialog = false },
            modifier = modifier,
        )
        return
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
                        val resultsList = selectedCandidates.map { candidate ->
                            BenchmarkResultCodec.toSaved(candidate, results[candidate.uniqueKey], benchmarkTask)
                        }

                        val config = SavedBenchmarkConfig(
                            name = name,
                            settings = benchmarkSettings,
                            prompts = prompts,
                            expectedAnswers = expectedAnswers,
                            candidateKeys = selectedCandidates.map { it.uniqueKey },
                            savedResults = resultsList,
                            images = benchmarkImages,
                            task = benchmarkTask.name,
                            clips = benchmarkClips,
                            untickedKeys = BenchmarkRunSelection.saved(untickedKeys, selectedCandidates),
                        )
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
            onOpenThermalGraph = { showThermalDialog = true },
            thermalPoints = thermalPoints,
            thermalStartingTemp = suiteStartingTemp,
            onCopyMarkdown = {
                val md = generateMarkdownSummary(
                    taskResults.values.toList(), turnLabels, benchmarkSettings.enableAutomatedEval && benchmarkTask == BenchmarkTask.TEXT, benchmarkImages.map { it.name },
                    hiddenColumns = BenchmarkMatrixColumns.loadHidden(context),
                    task = benchmarkTask,
                )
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
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Tutorial (What / Why / How + thermal notes); "(i) Notice" on the Benchmark row reopens it.
        org.bindx.manager.ui.components.FeatureTutorialCard(tutorial)

        // Top Toolbar: Named Benchmark Selector & Live Thermal Clickable Gauge
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Benchmark Name Pill with Dropdown Menu (shrinks with an ellipsis so the row never wraps)
            Box(modifier = Modifier.weight(1f, fill = false)) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF222228),
                    border = BorderStroke(1.dp, Color(0xFF333333)),
                    modifier = Modifier.clickable { showBenchmarkListMenu = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(imageVector = Icons.Default.Bookmark, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(14.dp))
                        Text(
                            text = currentBenchmarkName,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(imageVector = Icons.Default.ArrowDropDown, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(16.dp))
                    }
                }

                DropdownMenu(
                    expanded = showBenchmarkListMenu,
                    onDismissRequest = { showBenchmarkListMenu = false },
                    modifier = Modifier.background(Color(0xFF1E1E22)),
                ) {
                    DropdownMenuItem(
                        text = { Text("+ Save Benchmark As...", color = Color(0xFF00E676), fontSize = 12.5.sp, fontWeight = FontWeight.Bold) },
                        onClick = {
                            showBenchmarkListMenu = false
                            newBenchmarkNameInput = currentBenchmarkName
                            showSaveDialog = true
                        },
                    )
                    HorizontalDivider(color = Color(0xFF333333))
                    BenchmarkTaskScope.offeredFor(savedBenchmarks, benchmarkTask).forEach { config ->
                        val isPreset = BenchmarkTaskScope.isPreset(config, SAMPLE_BENCHMARKS)
                        val isCurrent = BenchmarkTaskScope.isSlot(config, currentBenchmarkName, benchmarkTask)
                        DropdownMenuItem(
                            text = {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f, fill = false)) {
                                        Text(
                                            // Each task is its own slot under a name.
                                            text = "${config.name} \u00B7 ${BenchmarkTaskScope.task(config).label}",
                                            color = if (isCurrent) Color(0xFF00E676) else Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                        )
                                        if (isPreset) {
                                            Text("Built-in Preset", color = Color(0xFF00B0FF), fontSize = 10.sp)
                                        }
                                    }
                                    if (!isPreset) {
                                        IconButton(
                                            onClick = {
                                                if (BenchmarkEntries.savedResultCount(config) > 0) {
                                                    showBenchmarkListMenu = false
                                                    pendingDeleteConfig = config
                                                } else {
                                                    deleteSaved(config)
                                                }
                                            },
                                            modifier = Modifier.size(24.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "Delete Benchmark",
                                                tint = Color(0xFFFF5252),
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                            },
                            onClick = {
                                showBenchmarkListMenu = false
                                applyConfig(config)
                            },
                        )
                    }
                }
            }

            // Right side: Settings Button & Thermal Clickable Badge with Modality Parking Strip
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // Modality status parking strip: only visible when a model is active/transitioning, or executing
                if (currentExecutionStatus != null && currentExecutionStatus != ModelChromeStatus.IDLE) {
                    val parkingModality = currentActiveModality ?: ParkingModality.TEXT
                    ModelStatusParkingStrip(
                        slots = listOf(
                            ResidentModalitySlot(
                                modality = parkingModality,
                                status = currentExecutionStatus ?: ModelChromeStatus.IDLE,
                            )
                        ),
                        modifier = Modifier.height(34.dp),
                    )
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF222228),
                    border = BorderStroke(1.dp, Color(0xFF333333)),
                    modifier = Modifier.clickable { isSettingsFullScreen = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(imageVector = Icons.Default.Tune, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(14.dp))
                        Text(text = "Settings", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                    }
                }

                val snapshot = rememberLiveThermalSnapshot()
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF1E1E22),
                    border = BorderStroke(1.dp, Color(0xFF2A2A2A)),
                    modifier = Modifier.clickable { showThermalDialog = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Thermostat,
                            contentDescription = null,
                            tint = if (snapshot.peakTempCelsius >= 45f) Color(0xFFFF5252) else Color(0xFF00E676),
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = formatThermalChip(snapshot),
                            color = Color.LightGray,
                            fontSize = 10.sp,
                            lineHeight = 11.sp,
                            maxLines = 2,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }

        // Benchmark task (Task 8): sets which models can be picked and which metrics are measured.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Benchmark:", color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            // Task chips scroll sideways as modalities are added; Notice stays pinned at the end.
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BENCHMARK_TASKS_OFFERED.forEach { task ->
                    FilterChip(
                        selected = benchmarkTask == task,
                        onClick = { switchTask(task) },
                        enabled = !isBenchmarkRunning,
                        label = { Text(task.label, fontSize = 12.sp, maxLines = 1, softWrap = false) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF00E676).copy(alpha = 0.2f),
                            selectedLabelColor = Color(0xFF00E676),
                            labelColor = Color.LightGray,
                        ),
                    )
                }
            }
            // Reopens the tutorial, even after "Don't show again".
            Row(
                modifier = Modifier
                    .clickable { tutorial.open() }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFE5A93C), modifier = Modifier.size(13.dp))
                Text("Notice", color = Color(0xFFE5A93C), fontSize = 11.sp, maxLines = 1, softWrap = false)
            }
        }

        // Candidate Selector Dropdown (Replaces static card, uses single-model dropdown design)
        BenchmarkCandidateDropdownSelector(
            models = availableModels,
            selectedCandidates = selectedCandidates,
            completedCandidateKeys = taskResults.filterValues { it.isFinished || it.turns.isNotEmpty() }.keys,
            onToggleCandidate = { cand ->
                val entries = selectedCandidates.filter { it.model.id == cand.model.id }
                if (entries.isNotEmpty()) requestRemoval(entries) else selectedCandidates = selectedCandidates + cand
            },
            onRemoveCandidate = { cand -> requestRemoval(listOf(cand)) },
            untickedKeys = untickedKeys,
            // Untick never confirms: it only skips the entry on the next Run Selected.
            entryStates = { cand ->
                val run = if (isBenchmarkRunning) {
                    BenchmarkRunProgress(
                        queue = runQueueKeys,
                        currentKey = selectedCandidates.toList().getOrNull(currentRunningCandidateIndex)?.uniqueKey,
                        coolingDown = isCoolingDown,
                        status = currentExecutionStatus,
                    )
                } else null
                BenchmarkEntryState.chips(cand, taskResults[cand.uniqueKey], run)
            },
            onToggleTick = { cand ->
                untickedKeys = BenchmarkRunSelection.toggle(untickedKeys, cand)
                autoSaveResults(results, evenWithoutResults = true)
            },
            onViewCandidateResult = { cand ->
                val candIndex = selectedCandidates.indexOfFirst { it.uniqueKey == cand.uniqueKey }
                resultsInitialPageIndex = if (candIndex >= 0) candIndex else 0
                isResultsViewActive = true
            },
            requirements = modalityRequirements,
            requiredFilters = BenchmarkModalityGate.requiredFilters(benchmarkTask, benchmarkImages.size),
            voicesFor = { m -> if (benchmarkTask == BenchmarkTask.TTS) BenchmarkSpeech.voiceOptions(m.id, m.voices) else emptyList() },
            // With results the old entry keeps them and the new combo gets its own entry; else edit in place.
            onChangeVoice = { cand, voice ->
                selectedCandidates = BenchmarkEntries.change(
                    selectedCandidates.toList(), cand, cand.copy(voiceId = voice), BenchmarkEntries.resultKeys(results),
                ).toSet()
            },
            onAddVoice = { cand ->
                val used = selectedCandidates.filter { it.model.id == cand.model.id }.map { it.voiceId }
                val next = BenchmarkSpeech.nextUnusedVoice(BenchmarkSpeech.voiceOptions(cand.model.id, cand.model.voices), used)
                    ?: error("No unused voice for ${cand.model.displayName}")
                // Insert right after the last candidate of the same model so voices stay grouped.
                val list = selectedCandidates.toMutableList()
                list.add(list.indexOfLast { it.model.id == cand.model.id } + 1, cand.copy(voiceId = next))
                selectedCandidates = list.toSet()
            },
            accelerationTask = benchmarkTask,
            onChangeAcceleration = { cand, profile ->
                selectedCandidates = BenchmarkEntries.change(
                    selectedCandidates.toList(), cand, cand.copy(acceleration = profile), BenchmarkEntries.resultKeys(results),
                ).toSet()
            },
            onAddAcceleration = { cand ->
                val used = selectedCandidates.filter { it.model.id == cand.model.id && it.voiceId == cand.voiceId }.map { it.acceleration }
                val next = BenchmarkAcceleration.nextUnused(cand.model, benchmarkTask, used)
                    ?: error("No unused acceleration profile for ${cand.model.displayName}")
                // Keep a model's profiles grouped, like voices.
                val list = selectedCandidates.toMutableList()
                list.add(list.indexOfLast { it.model.id == cand.model.id } + 1, cand.copy(acceleration = next))
                selectedCandidates = list.toSet()
            },
        )

        // STT test clips (Task 8) replace prompts for speech-to-text runs.
        if (benchmarkTask == BenchmarkTask.STT) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF18181C)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Test Audio Clips", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        org.bindx.runtime.common.ui.InfoIconButton(
                            title = "Test audio clips",
                            infoText = BenchmarkSttInputs.CLIPS_INFO,
                        )
                    }
                    if (benchmarkClips.isEmpty()) {
                        Text("Add at least one clip to run an STT benchmark.", color = Color.Gray, fontSize = 11.sp)
                    }
                    benchmarkClips.forEachIndexed { idx, clip ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "Clip ${idx + 1}: ${clip.label}",
                                    color = Color(0xFF00E676),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { guardedEdit { benchmarkClips = benchmarkClips.filterIndexed { i, _ -> i != idx } } },
                                    enabled = !isBenchmarkRunning,
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Remove clip", tint = Color.Gray, modifier = Modifier.size(14.dp))
                                }
                            }
                            // Listen before, during or after a run (plays in the Manager, not the runtime).
                            val clipFile = remember(clip.path) { java.io.File(clip.path) }
                            if (clipFile.exists()) {
                                PlaygroundAudioPlayerCard(audioFile = clipFile, decodedWav = null, caption = "Input clip")
                            } else {
                                Text("Clip file missing: ${clip.path}", color = Color(0xFFFF8A80), fontSize = 11.sp)
                            }
                            OutlinedTextField(
                                value = clip.expectedTranscript,
                                onValueChange = { v ->
                                    guardedEdit { benchmarkClips = benchmarkClips.mapIndexed { i, c -> if (i == idx) c.copy(expectedTranscript = v) else c } }
                                },
                                enabled = !isBenchmarkRunning,
                                label = { Text("Expected transcript (for WER)", fontSize = 10.sp) },
                                placeholder = { Text("What the clip says; leave empty to skip WER", fontSize = 11.sp) },
                                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = Color.White),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { benchmarkClipPicker.launch("audio/*") }, enabled = !isBenchmarkRunning) {
                            Text("+ Audio File", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { addClip { BenchmarkSttInputs.importSample(context) } }, enabled = !isBenchmarkRunning) {
                            Text("+ Sample Speech", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Prompt Queue Card (Prompt 1 + Follow-ups)
        if (benchmarkTask != BenchmarkTask.STT) Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF18181C)),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (benchmarkTask == BenchmarkTask.TTS) "Text to Speak" else "Benchmark Evaluation Prompt(s)",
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
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (benchmarkTask == BenchmarkTask.TTS && promptText.isNotBlank() && !isBenchmarkRunning) {
                                    PlaygroundPromptClearButton(onClick = {
                                        guardedEdit { prompts = prompts.mapIndexed { i, txt -> if (i == index) "" else txt } }
                                    })
                                }
                                val isExpanded = expandedPromptIndex == index
                                IconButton(
                                    onClick = { expandedPromptIndex = if (isExpanded) null else index },
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                        contentDescription = if (isExpanded) "Collapse" else "Expand Editor",
                                        tint = if (isExpanded) Color(0xFF00E676) else Color.Gray,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                                if (index > 0) {
                                    TextButton(
                                        onClick = {
                                            guardedEdit {
                                                prompts = prompts.filterIndexed { i, _ -> i != index }
                                                expectedAnswers = expectedAnswers.filterIndexed { i, _ -> i != index }
                                                if (expandedPromptIndex == index) expandedPromptIndex = null
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                        modifier = Modifier.height(24.dp),
                                    ) {
                                        Text("Remove", color = Color(0xFFFF5252), fontSize = 11.sp)
                                    }
                                }
                            }
                        }

                        if (benchmarkTask == BenchmarkTask.TTS) {
                            // Same sample texts as the TTS Playground; editing the field below makes it custom text.
                            val phrases = TtsSamplePhrases.load(context)
                            TtsSamplePhraseChips(
                                count = phrases.size,
                                selectedIndex = TtsSamplePhrases.indexOf(phrases, promptText),
                                onClick = { i ->
                                    guardedEdit { prompts = prompts.mapIndexed { pi, txt -> if (pi == index) phrases[i] else txt } }
                                },
                                enabled = !isBenchmarkRunning,
                            )
                        }
                        val isCurrentExpanded = expandedPromptIndex == index
                        OutlinedTextField(
                            value = promptText,
                            onValueChange = { newTxt ->
                                guardedEdit { prompts = prompts.mapIndexed { i, txt -> if (i == index) newTxt else txt } }
                            },
                            placeholder = { Text("Enter prompt text...", fontSize = 12.sp, color = Color.Gray) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (isCurrentExpanded) Modifier.heightIn(min = 180.dp, max = 320.dp) else Modifier),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color(0xFF00E676),
                                unfocusedBorderColor = Color(0xFF333333),
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                            ),
                            maxLines = if (isCurrentExpanded) 16 else 3,
                        )

                        // Automated Expected Answer input (Optional for TEXT_LLM eval); meaningless for TTS, so omitted.
                        val curExpected = expectedAnswers.getOrNull(index) ?: ""
                        if (benchmarkTask != BenchmarkTask.TTS) Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            OutlinedTextField(
                                value = curExpected,
                                onValueChange = { newExp ->
                                    guardedEdit {
                                        val updated = expectedAnswers.toMutableList()
                                        while (updated.size <= index) updated.add("")
                                        updated[index] = newExp
                                        expectedAnswers = updated
                                    }
                                },
                                placeholder = { Text("Expected Answer / Substring (Optional for auto-eval)...", fontSize = 11.sp, color = Color.DarkGray) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Color(0xFF00E676),
                                    unfocusedBorderColor = Color(0xFF262626),
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                ),
                            )
                            IconButton(
                                onClick = { showExpectedAnswerInfoDialog = true },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Info,
                                    contentDescription = "Expected Answer Info",
                                    tint = Color.Gray,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                // Follow-up turns are Text only: TTS speaks one text, STT transcribes one clip per turn.
                if (benchmarkTask == BenchmarkTask.TEXT) {
                    TextButton(
                        onClick = {
                            guardedEdit {
                                prompts = prompts + "Now summarize the above in exactly ten words."
                                expectedAnswers = expectedAnswers + ""
                            }
                        },
                        enabled = !isBenchmarkRunning,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(26.dp),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = Color(0xFF00B0FF), modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("Add Follow-up", color = Color(0xFF00B0FF), fontSize = 11.sp, maxLines = 1)
                    }
                }

                // Vision test images (Task 8): adding one unselects models without vision input.
                if (benchmarkTask == BenchmarkTask.TEXT) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Test Images (every turn): ${benchmarkImages.size}",
                                color = Color(0xFFC4B5FD),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            TextButton(
                                onClick = { benchmarkImagePicker.launch(ImageAttachmentPicker.MIME) },
                                enabled = !isBenchmarkRunning,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                modifier = Modifier.height(26.dp),
                            ) {
                                Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = Color(0xFFC4B5FD), modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(3.dp))
                                Text("Add Image", color = Color(0xFFC4B5FD), fontSize = 11.sp)
                            }
                        }
                        benchmarkImages.forEachIndexed { imgIdx, img ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.Image, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = img.name,
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { guardedEdit { benchmarkImages = benchmarkImages.filterIndexed { i, _ -> i != imgIdx } } },
                                    enabled = !isBenchmarkRunning,
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                    modifier = Modifier.height(24.dp),
                                ) {
                                    Text("Remove", color = Color(0xFFFF5252), fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }

            }
        }

        // Run controls: shared by Text, TTS and STT (outside the prompt card, which STT replaces with clips).
        // Row 1 (with results): View Results | Re-run All. Row 2: full-width Run Selected (N).
        val runControls = BenchmarkRunControls.state(selectedCandidates, untickedKeys, taskResults.keys, turnInputsReady, isBenchmarkRunning)

        val startRun: (List<BenchmarkCandidate>) -> Unit = { runList ->
            // Keep old data: only entries that actually run get their result replaced.
            results = BenchmarkInstallCheck.resultsForRerun(results, selectedCandidates.map { it.uniqueKey }.toSet())
            cancelRequested = false
            isBenchmarkRunning = true
            runQueueKeys = runList.map { it.uniqueKey }
            resultsInitialPageIndex = 0
            isResultsViewActive = true
            val snap = HardwareThermalMonitor.takeSnapshot(context)
            suiteStartingTemp = snap.socTempCelsius
            thermalPoints = listOf(
                BenchmarkThermalPoint(
                    timestampMs = System.currentTimeMillis(),
                    tempCelsius = snap.socTempCelsius,
                    batteryTempCelsius = snap.batteryTempCelsius,
                    eventLabel = "Suite Restarted",
                )
            )

            coroutineScope.launch {
                runSerialBenchmarkSuite(
                    context = context,
                    client = bindxClient,
                    candidates = runList,
                    prompts = turnLabels,
                    expectedAnswers = expectedAnswers,
                    images = benchmarkImages,
                    clips = benchmarkClips,
                    task = benchmarkTask,
                    settings = benchmarkSettings,
                    onUpdateResult = { res ->
                        results = results + (res.candidate.uniqueKey to res)
                    },
                    previousResult = { c -> results[c.uniqueKey] },
                    onRecordThermalRaw = { pt ->
                        thermalPoints = thermalPoints + pt
                    },
                    onStatusChange = { idx, status, chromeStatus, modality ->
                        currentRunningCandidateIndex = BenchmarkRunSelection.displayIndex(selectedCandidates.toList(), runList, idx)
                        cooldownStatusText = status
                        currentExecutionStatus = chromeStatus
                        currentActiveModality = modality
                    },
                    isCancelRequested = { cancelRequested },
                    isSkipCooldownRequested = { skipCooldownRequested },
                    onCooldownActive = { active ->
                        skipCooldownRequested = false
                        isCoolingDown = active
                    },
                )
                isBenchmarkRunning = false
                runQueueKeys = emptyList()
                currentRunningCandidateIndex = -1
                cooldownStatusText = null
                isCoolingDown = false
                currentExecutionStatus = ModelChromeStatus.IDLE
                currentActiveModality = null
                sendUnloadBroadcast(context)
                autoSaveResults(results)
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (runControls.showViewResults) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BenchmarkRunRowButton(
                        label = "View Results (${BenchmarkEntries.completedCount(selectedCandidates, taskResults)})",
                        icon = Icons.Default.Assessment,
                        color = Color(0xFF00E676),
                        enabled = true,
                        onClick = {
                            resultsInitialPageIndex = selectedCandidates.size
                            isResultsViewActive = true
                        },
                        modifier = Modifier.weight(1f),
                    )
                    // Re-runs every entry, ticked or not; not-installed ones are marked Skipped and keep their results.
                    BenchmarkRunRowButton(
                        label = "Re-run All",
                        icon = Icons.Default.Refresh,
                        color = Color(0xFFFFA726),
                        enabled = runControls.rerunAllEnabled,
                        onClick = { startRun(runControls.rerunAll) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Runs exactly the ticked, installed entries; the others keep their results.
            Button(
                onClick = { if (runControls.runSelectedEnabled) startRun(runControls.runSelected) },
                enabled = runControls.runSelectedEnabled,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(runControls.runSelectedLabel, color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** Name of an unsaved benchmark, and its first prompt. */
private const val DEFAULT_BENCHMARK_NAME = "Quick Benchmark"
