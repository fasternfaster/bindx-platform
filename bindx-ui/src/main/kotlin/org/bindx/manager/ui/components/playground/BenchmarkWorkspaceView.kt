package org.bindx.manager.ui.components.playground

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import org.bindx.runtime.common.ui.chat.pinFollowGrowth
import org.bindx.runtime.common.ui.chat.rememberFollowStreamConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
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
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.manager.ui.components.ModelChromeStatus
import org.bindx.manager.ui.components.ModelStatusParkingStrip
import org.bindx.manager.ui.components.ParkingModality
import org.bindx.manager.ui.components.PlaygroundTestBadge
import org.bindx.manager.ui.components.ResidentModalitySlot
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.attachment.ImageAttachmentHelper
import org.bindx.runtime.common.attachment.ImageAttachmentPicker
import org.bindx.runtime.common.frame.ImageFrameLoader
import org.bindx.runtime.common.hardware.HardwareThermalMonitor
import org.bindx.runtime.common.ui.ModalityTags
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.runtime.common.ui.chat.AssistantMessageBubble
import org.bindx.runtime.common.ui.chat.UserMessageBubble

/** Tasks offered in the Benchmark chooser. */
internal val BENCHMARK_TASKS_OFFERED = listOf(BenchmarkTask.TEXT, BenchmarkTask.TTS, BenchmarkTask.STT)

data class TurnResult(
    val prompt: String,
    val expectedAnswer: String = "",
    val response: String,
    val thinkingText: String? = null,
    val ttftMs: Long = 0L,
    val tokPerSec: Double = 0.0,
    val promptTokens: Int = 0,
    val prefillMs: Long = 0L,
    val prefillTokPerSec: Double = 0.0,
    val tokens: Int = 0,
    val thoughtTokens: Int = 0,
    val durationMs: Long = 0L,
    val evalPassed: Boolean? = null,
    /** TTS: synthesized audio length. STT: input clip length. */
    val audioDurationMs: Long = 0L,
    /** Generation time / audio time (below 1.0 = faster than real time); 0 = generation time not reported. */
    val realTimeFactor: Double = 0.0,
    /** TTS: saved WAV for playback. */
    val audioPath: String? = null,
    /** STT: word error rate vs. expected transcript (0.0 = exact). */
    val wordErrorRate: Double? = null,
    /** Worker peak RSS for this turn (InferenceStats.peakRssKb, VmHWM reset at turn start); 0 = not measured. */
    val peakRssKb: Long = 0L,
    /** Backend the daemon reports for this turn (InferenceStats.backend), e.g. "Qualcomm Adreno GPU"; "" = unknown. */
    val backend: String = "",
    /** This turn failed (daemon error event or stream failure); the run stops after it. */
    val error: String? = null,
    /** Max Android thermal status (PowerManager.THERMAL_STATUS_*) from turn start to stream end; null = not recorded (older saves, API < 29). */
    val maxThermalStatus: Int? = null,
    /** Min PowerManager.getThermalHeadroom(0) sampled in the turn (1.0 = throttling point); null = not available. */
    val minThermalHeadroom: Float? = null,
    /** Decode tok/s of the last 16-token slice / the first; null = too few tokens or not text. Below 0.75 = "TPS drop". */
    val tpsDropRatio: Double? = null,
    /** Fastest 16-token decode slice (tok/s); null = fewer than 17 tokens or not text. */
    val peakTokPerSec: Double? = null,
    /**
     * Speech: runtime generation time (InferenceStats.generationMs, no load or prompt read); for Android platform
     * TTS the synthesize-to-file wall clock. 0 = not reported (and in saves from before generation-only RTF).
     */
    val generationMs: Long = 0L,
) {

    /** Generation-only RTF; 0 (n/a) when the generation time was not reported. Never uses [durationMs]. */
    val generationRtf: Double get() = BenchmarkSpeech.realTimeFactor(generationMs, audioDurationMs)
}

data class BenchmarkCandidateResult(
    val candidate: BenchmarkCandidate,
    val task: BenchmarkTask = BenchmarkTask.TEXT,
    val turns: List<TurnResult> = emptyList(),
    val currentStreamingResponse: String = "",
    val currentStreamingThinking: String? = null,
    val isStillThinking: Boolean = false,
    val activeTurnStartTime: Long = 0L,
    val activeTurnFirstTokenTime: Long = 0L,
    val activeTurnTokenCount: Int = 0,
    val totalTokens: Int = 0,
    val totalThoughtTokens: Int = 0,
    val totalDurationMs: Long = 0L,
    val startTempCelsius: Float = 0.0f,
    val endTempCelsius: Float = 0.0f,
    val isRunning: Boolean = false,
    val isFinished: Boolean = false,
    val errorMessage: String? = null,
    /** Set when the run skipped this candidate (e.g. model not installed); turns are the previous run's, untouched. */
    val skippedReason: String? = null,
) {
    val tempDeltaCelsius: Float get() = (endTempCelsius - startTempCelsius).coerceAtLeast(0.0f)
    val overallTokPerSec: Double
        get() = if (totalDurationMs > 0 && totalTokens > 0) (totalTokens * 1000.0) / totalDurationMs else 0.0
    val totalAudioMs: Long get() = turns.sumOf { it.audioDurationMs }
    /** Sum of generation time / sum of audio; 0 (n/a) when any audio turn did not report generation time. */
    val overallRealTimeFactor: Double
        get() {
            val audioTurns = turns.filter { it.audioDurationMs > 0 }
            if (audioTurns.isEmpty() || audioTurns.any { it.generationMs <= 0L }) return 0.0
            return BenchmarkSpeech.realTimeFactor(audioTurns.sumOf { it.generationMs }, audioTurns.sumOf { it.audioDurationMs })
        }
    val isSpeech: Boolean get() = task != BenchmarkTask.TEXT
    val meanWordErrorRate: Double?
        get() = turns.mapNotNull { it.wordErrorRate }.takeIf { it.isNotEmpty() }?.average()
    /** Highest per-turn worker peak RSS, or null when no turn was measured. */
    val peakRssKb: Long?
        get() = turns.maxOfOrNull { it.peakRssKb }?.takeIf { it > 0L }
}

/** Matrix layout for a mix of text / TTS / STT results. */
internal fun matrixColumnsFor(
    results: List<BenchmarkCandidateResult>,
    maxTurnCount: Int,
    hasAnyReasoning: Boolean,
    hasAnyEval: Boolean,
): List<SummaryMatrixColumn> {
    val speechTasks = results.filter { it.isSpeech }.map { it.task }.toSet()
    return buildSummaryMatrixColumns(
        maxTurnCount, hasAnyReasoning, hasAnyEval,
        hasText = results.isEmpty() || results.any { !it.isSpeech },
        hasSpeech = speechTasks.isNotEmpty(),
        hasWer = results.any { r -> r.turns.any { it.wordErrorRate != null } },
        hasIssues = BenchmarkErrors.anyIssue(results),
        firstOutTitle = when (speechTasks) {
            setOf(BenchmarkTask.STT) -> "1st Token"
            setOf(BenchmarkTask.TTS) -> "1st Audio"
            else -> "1st Out"
        },
    )
}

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

    // Resolve initial benchmark configuration:
    // 1. Check last active benchmark name
    // 2. Or pick the first benchmark that has saved results
    // 3. Fallback to first available benchmark or default
    val initialConfig = remember(availableModels) {
        val lastActiveName = BenchmarkStorageManager.getLastActiveBenchmarkName(context)
        val matchedByName = if (lastActiveName != null) {
            initialSavedBenchmarks.firstOrNull { it.name.equals(lastActiveName, ignoreCase = true) }
        } else null

        val withResults = initialSavedBenchmarks.firstOrNull { it.savedResults.isNotEmpty() }
        matchedByName ?: withResults ?: initialSavedBenchmarks.firstOrNull()
    }

    var selectedCandidates by remember {
        val candidatesFromConfig = initialConfig?.let { cfg ->
            val matching = cfg.candidateKeys
                .map { key ->
                    BenchmarkResultCodec.resolveCandidate(
                        key, availableModels, cfg.savedResults.firstOrNull { it.candidateKey == key }, BenchmarkTask.fromName(cfg.task),
                    )
                }
                .filter { it.isModelAvailable }
            if (matching.isNotEmpty()) matching.toSet() else null
        }
        val initial = candidatesFromConfig
            ?: availableModels.take(1).map { BenchmarkAcceleration.newCandidate(it, BenchmarkTask.fromName(initialConfig?.task)) }.toSet()
        mutableStateOf(initial)
    }

    var benchmarkSettings by remember {
        mutableStateOf(initialConfig?.settings ?: BenchmarkSettings())
    }
    var isSettingsFullScreen by remember { mutableStateOf(false) }
    val tutorial = org.bindx.manager.ui.components.rememberTutorialState(org.bindx.manager.ui.components.FeatureTutorials.BENCHMARK)
    var showThermalDialog by remember { mutableStateOf(false) }

    // Dynamic prompt list: Initial prompt + optional follow-ups
    var prompts by remember {
        val initPrompts = initialConfig?.prompts?.takeIf { it.isNotEmpty() }
            ?: listOf(DEFAULT_PROMPT)
        mutableStateOf(initPrompts)
    }
    var expectedAnswers by remember {
        val initAnswers = initialConfig?.let { cfg ->
            if (cfg.expectedAnswers.isNotEmpty()) cfg.expectedAnswers else List(cfg.prompts.size) { "" }
        } ?: listOf("")
        mutableStateOf(initAnswers)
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
            benchmarkImages = benchmarkImages + staged
            plan.message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        }
    }
    // Shared STT test clips (Task 8): every clip is transcribed by every candidate, one clip per turn.
    var benchmarkClips by remember { mutableStateOf(initialConfig?.clips ?: emptyList()) }
    fun addClip(load: () -> BenchmarkClip) {
        coroutineScope.launch {
            try {
                val clip = withContext(Dispatchers.IO) { load() }
                benchmarkClips = benchmarkClips + clip
            } catch (e: Exception) {
                Toast.makeText(context, "Audio import failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
    val benchmarkClipPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) addClip { BenchmarkSttInputs.importClip(context, uri) }
    }

    // Modality gating (Task 8): candidates must have every required modality; others are unselected.
    var benchmarkTask by remember { mutableStateOf(BenchmarkTask.fromName(initialConfig?.task)) }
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
    var currentExecutionStatus by remember { mutableStateOf<ModelChromeStatus?>(null) }
    var currentActiveModality by remember { mutableStateOf<ParkingModality?>(null) }
    var cooldownStatusText by remember { mutableStateOf<String?>(null) }
    var isCoolingDown by remember { mutableStateOf(false) }
    var skipCooldownRequested by remember { mutableStateOf(false) }
    var cancelRequested by remember { mutableStateOf(false) }

    // Results per candidate key (Accumulated across runs & restored on startup)
    var results by remember {
        val initialResultsMap = mutableMapOf<String, BenchmarkCandidateResult>()
        initialConfig?.savedResults?.forEach { s ->
            val cand = BenchmarkResultCodec.resolveCandidate(s.candidateKey, availableModels, s, BenchmarkTask.fromName(initialConfig?.task))
            initialResultsMap[cand.uniqueKey] = BenchmarkResultCodec.toResult(cand, s)
        }
        // Only the opened task's results: Text, TTS and STT never share a matrix.
        mutableStateOf(BenchmarkTaskScope.resultsFor(initialResultsMap, BenchmarkTask.fromName(initialConfig?.task)))
    }

    // Thermal history points
    var thermalPoints by remember { mutableStateOf(listOf<BenchmarkThermalPoint>()) }
    var suiteStartingTemp by remember { mutableFloatStateOf(HardwareThermalMonitor.getBatteryTemperature(context)) }

    // Invalidation confirmation dialog when user edits settings of a run with existing results
    var pendingNewSettings by remember { mutableStateOf<BenchmarkSettings?>(null) }
    var showSettingsInvalidateDialog by remember { mutableStateOf(false) }

    // Removing entries with results, or deleting a saved benchmark with results, asks first; null = no prompt.
    var pendingRemoval by remember { mutableStateOf<BenchmarkEntries.Removal?>(null) }
    var pendingDeleteConfig by remember { mutableStateOf<SavedBenchmarkConfig?>(null) }

    // Intercept system back button hierarchically
    BackHandler(enabled = true) {
        when {
            expandedPromptIndex != null -> expandedPromptIndex = null
            showThermalDialog -> showThermalDialog = false
            showExpectedAnswerInfoDialog -> showExpectedAnswerInfoDialog = false
            showSettingsInvalidateDialog -> {
                showSettingsInvalidateDialog = false
                pendingNewSettings = null
            }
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
        )
        BenchmarkStorageManager.saveBenchmark(context, config)
        BenchmarkStorageManager.setLastActiveBenchmarkName(context, currentBenchmarkName)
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

    fun deleteSaved(config: SavedBenchmarkConfig) {
        BenchmarkStorageManager.deleteBenchmark(context, config.name, BenchmarkTaskScope.task(config))
        savedBenchmarks = BenchmarkStorageManager.loadAllMergedBenchmarks(context)
        if (BenchmarkTaskScope.isSlot(config, currentBenchmarkName, benchmarkTask)) currentBenchmarkName = DEFAULT_BENCHMARK_NAME
    }

    /** Opens one saved (name, task) slot: its inputs, candidates and only its own results. */
    fun applyConfig(config: SavedBenchmarkConfig) {
        currentBenchmarkName = config.name
        BenchmarkStorageManager.setLastActiveBenchmarkName(context, config.name)
        benchmarkSettings = config.settings
        if (config.prompts.isNotEmpty()) prompts = config.prompts
        benchmarkImages = config.images
        expectedAnswers = if (config.expectedAnswers.isNotEmpty()) {
            config.expectedAnswers
        } else {
            List(config.prompts.size) { "" }
        }
        val candidatesList = mutableListOf<BenchmarkCandidate>()
        benchmarkTask = BenchmarkTask.fromName(config.task)
        benchmarkClips = config.clips
        config.candidateKeys.forEach { key ->
            candidatesList.add(
                BenchmarkResultCodec.resolveCandidate(
                    key, availableModels, config.savedResults.firstOrNull { it.candidateKey == key }, benchmarkTask,
                ),
            )
        }
        if (candidatesList.isNotEmpty()) selectedCandidates = candidatesList.toSet()

        // Restore previous runs and results matrix from saved config
        val restored = mutableMapOf<String, BenchmarkCandidateResult>()
        config.savedResults.forEach { s ->
            val resolved = BenchmarkResultCodec.resolveCandidate(s.candidateKey, availableModels, s, benchmarkTask)
            val cand = selectedCandidates.firstOrNull { it.uniqueKey == resolved.uniqueKey } ?: resolved
            restored[cand.uniqueKey] = BenchmarkResultCodec.toResult(cand, s)
        }
        results = BenchmarkTaskScope.resultsFor(restored, benchmarkTask)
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
            if (name != currentBenchmarkName) {
                currentBenchmarkName = name
                prompts = listOf(DEFAULT_PROMPT)
                expectedAnswers = listOf("")
            }
            benchmarkTask = task
            results = emptyMap()
        }
    }

    // Full-screen Settings sub-view
    if (isSettingsFullScreen) {
        BenchmarkSettingsFullScreen(
            settings = benchmarkSettings,
            onSettingsChange = { newSettings ->
                if (results.isNotEmpty() && newSettings != benchmarkSettings) {
                    // Changing locked parameters invalidates previous results. Offer Save as New or Overwrite.
                    pendingNewSettings = newSettings
                    showSettingsInvalidateDialog = true
                } else {
                    benchmarkSettings = newSettings
                }
            },
            onBack = { isSettingsFullScreen = false },
            modifier = modifier,
        )
        return
    }

    // Settings Invalidation Dialog (Save as New Suite vs Overwrite)
    if (showSettingsInvalidateDialog && pendingNewSettings != null) {
        AlertDialog(
            onDismissRequest = {
                showSettingsInvalidateDialog = false
                pendingNewSettings = null
            },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFFB74D), modifier = Modifier.size(22.dp))
                    Text("Calibration Settings Changed", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Modifying calibration parameters invalidates existing benchmark results for '$currentBenchmarkName'.",
                        color = Color(0xFFDDDDDD),
                        fontSize = 12.5.sp,
                    )
                    Text(
                        text = "Would you like to save these changes into a new benchmark suite or overwrite the current suite (clearing existing results)?",
                        color = Color.Gray,
                        fontSize = 11.5.sp,
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            val newSt = pendingNewSettings ?: benchmarkSettings
                            pendingNewSettings = null
                            showSettingsInvalidateDialog = false
                            benchmarkSettings = newSt
                            results = emptyMap()
                            newBenchmarkNameInput = "$currentBenchmarkName (Modified)"
                            showSaveDialog = true
                        },
                    ) {
                        Text("Save as New", color = Color(0xFF00E676), fontWeight = FontWeight.Bold)
                    }
                    TextButton(
                        onClick = {
                            val newSt = pendingNewSettings ?: benchmarkSettings
                            pendingNewSettings = null
                            showSettingsInvalidateDialog = false
                            benchmarkSettings = newSt
                            results = emptyMap()
                            autoSaveResults(emptyMap())
                        },
                    ) {
                        Text("Overwrite", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showSettingsInvalidateDialog = false
                        pendingNewSettings = null
                    },
                ) {
                    Text("Cancel", color = Color.Gray)
                }
            },
            containerColor = Color(0xFF1E1E24),
        )
    }

    // Thermal Graph Dialog (Full-screen view)
    if (showThermalDialog) {
        BenchmarkThermalGraphDialog(
            points = thermalPoints,
            startingTemp = suiteStartingTemp,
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
                                    onClick = { benchmarkClips = benchmarkClips.filterIndexed { i, _ -> i != idx } },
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
                                    benchmarkClips = benchmarkClips.mapIndexed { i, c -> if (i == idx) c.copy(expectedTranscript = v) else c }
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
                                        prompts = prompts.mapIndexed { i, txt -> if (i == index) "" else txt }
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
                                            prompts = prompts.filterIndexed { i, _ -> i != index }
                                            expectedAnswers = expectedAnswers.filterIndexed { i, _ -> i != index }
                                            if (expandedPromptIndex == index) expandedPromptIndex = null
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
                                    prompts = prompts.mapIndexed { pi, txt -> if (pi == index) phrases[i] else txt }
                                },
                                enabled = !isBenchmarkRunning,
                            )
                        }
                        val isCurrentExpanded = expandedPromptIndex == index
                        OutlinedTextField(
                            value = promptText,
                            onValueChange = { newTxt ->
                                prompts = prompts.mapIndexed { i, txt -> if (i == index) newTxt else txt }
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
                                    val updated = expectedAnswers.toMutableList()
                                    while (updated.size <= index) updated.add("")
                                    updated[index] = newExp
                                    expectedAnswers = updated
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
                            prompts = prompts + "Now summarize the above in exactly ten words."
                            expectedAnswers = expectedAnswers + ""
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
                                    onClick = { benchmarkImages = benchmarkImages.filterIndexed { i, _ -> i != imgIdx } },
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
        // Action Controls: Row 1 has View Results, Re-run All, Re-run Selected; Row 2 has full-width Run Benchmark
        // Same controls for Text, TTS and STT (BenchmarkRunControls); only the turn inputs differ.
        val runControls = BenchmarkRunControls.state(selectedCandidates, taskResults.keys, turnInputsReady, isBenchmarkRunning)
        val runnableCandidates = runControls.runnable
        val targetCandidates = runControls.target

        val startRerun: (List<BenchmarkCandidate>) -> Unit = { runList ->
            // Keep old data: only candidates that actually run get their entry replaced.
            results = BenchmarkInstallCheck.resultsForRerun(results, selectedCandidates.map { it.uniqueKey }.toSet())
            cancelRequested = false
            isBenchmarkRunning = true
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
                        currentRunningCandidateIndex = BenchmarkRerunSelection.displayIndex(selectedCandidates.toList(), runList, idx)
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
                currentRunningCandidateIndex = -1
                cooldownStatusText = null
                isCoolingDown = false
                currentExecutionStatus = ModelChromeStatus.IDLE
                currentActiveModality = null
                sendUnloadBroadcast(context)
                autoSaveResults(results)
            }
        }
        var showRerunSelectedDialog by remember { mutableStateOf(false) }
        if (showRerunSelectedDialog) {
            BenchmarkRerunSelectedDialog(
                candidates = selectedCandidates.toList(),
                onDismiss = { showRerunSelectedDialog = false },
                onRun = { chosenKeys ->
                    showRerunSelectedDialog = false
                    val runList = BenchmarkRerunSelection.toRun(selectedCandidates.toList(), chosenKeys)
                    if (runList.isNotEmpty()) startRerun(runList)
                },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // One row: View Results | Re-run All | Re-run Selected (equal widths, single-line labels); Run below.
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
                    // Re-runs every installed selected model.
                    BenchmarkRunRowButton(
                        label = "Re-run All",
                        icon = Icons.Default.Refresh,
                        color = Color(0xFFFFA726),
                        enabled = runControls.rerunAllEnabled,
                        onClick = { startRerun(runnableCandidates) },
                        modifier = Modifier.weight(1f),
                    )
                    // Re-runs only the ticked models; the others keep their results (Run cannot do this).
                    if (runControls.showRerunSelected) {
                        BenchmarkRunRowButton(
                            label = "Re-run Selected",
                            icon = Icons.Default.Refresh,
                            color = Color(0xFFFFA726),
                            enabled = runControls.rerunSelectedEnabled,
                            onClick = { showRerunSelectedDialog = true },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Row 2: Run Benchmark button on its own line so it has full width and never wraps
            Button(
                onClick = {
                    if (runControls.runEnabled) {
                        cancelRequested = false
                        isBenchmarkRunning = true
                        resultsInitialPageIndex = 0
                        isResultsViewActive = true
                        val snap = HardwareThermalMonitor.takeSnapshot(context)
                        suiteStartingTemp = snap.socTempCelsius
                        if (thermalPoints.isEmpty()) {
                            thermalPoints = listOf(
                                BenchmarkThermalPoint(
                                    timestampMs = System.currentTimeMillis(),
                                    tempCelsius = snap.socTempCelsius,
                                    batteryTempCelsius = snap.batteryTempCelsius,
                                    eventLabel = "Suite Started",
                                )
                            )
                        }

                        coroutineScope.launch {
                            runSerialBenchmarkSuite(
                                context = context,
                                client = bindxClient,
                                candidates = targetCandidates,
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
                                    currentRunningCandidateIndex = BenchmarkRerunSelection.displayIndex(selectedCandidates.toList(), targetCandidates, idx)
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
                            currentRunningCandidateIndex = -1
                            cooldownStatusText = null
                            isCoolingDown = false
                            currentExecutionStatus = ModelChromeStatus.IDLE
                            currentActiveModality = null
                            sendUnloadBroadcast(context)
                            autoSaveResults(results)
                        }
                    }
                },
                enabled = runControls.runEnabled,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                val btnLabel = runControls.runLabel
                Text(btnLabel, color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold)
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
    onCopyMarkdown: () -> Unit,
    modifier: Modifier = Modifier,
    thermalPoints: List<BenchmarkThermalPoint> = emptyList(),
    thermalStartingTemp: Float = 0f,
) {
    val coroutineScope = rememberCoroutineScope()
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
        // Top Bar: Back, Model index Title, Prev/Next & Stop / Thermal buttons
        if (showTopBar) Row(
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
                            )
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

        // Subtitle Status Text on its own dedicated full-width line so it never pushes or wraps top-bar elements
        val subStatusText = if (isBenchmarkRunning) (cooldownStatusText ?: "Running benchmark suite...") else "Benchmark Completed"
        if (showTopBar) Row(
            modifier = Modifier.fillMaxWidth().padding(start = 34.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = subStatusText,
                color = if (isCoolingDown) Color(0xFF00B0FF) else if (isBenchmarkRunning) Color(0xFF00E676) else Color.Gray,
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
                    prompts = prompts,
                    showEvalColumn = showEvalColumn,
                    benchmarkName = benchmarkName,
                    benchmarkSettings = benchmarkSettings,
                    onCopyMarkdown = onCopyMarkdown,
                    onBack = onBackToSetup,
                    onOpenThermalGraph = onOpenThermalGraph,
                    thermalPoints = thermalPoints,
                    thermalStartingTemp = thermalStartingTemp,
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
                            else -> "Pending"
                        }
                        val statusColor = when {
                            result?.isRunning == true -> Color(0xFF00E676)
                            result?.skippedReason != null -> Color(0xFFFFA726)
                            result?.errorMessage != null -> Color(0xFFFF5252)
                            result?.isFinished == true -> Color(0xFF00B0FF)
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
                        } else 0L
                        val liveTtftMs = if (result.isRunning && result.activeTurnFirstTokenTime > 0L) {
                            (result.activeTurnFirstTokenTime - result.activeTurnStartTime).coerceAtLeast(0L)
                        } else 0L
                        val liveTurnTokens = if (result.isRunning) result.activeTurnTokenCount else 0
                        val currentTotalTokens = result.totalTokens + liveTurnTokens

                        val displayTtft = when {
                            liveTtftMs > 0L -> liveTtftMs
                            result.turns.isNotEmpty() -> result.turns.firstOrNull()?.ttftMs ?: 0L
                            else -> 0L
                        }
                        val currentTotalDurationMs = result.totalDurationMs + liveElapsedMs
                        val displayTps = if (currentTotalDurationMs > 0L && currentTotalTokens > 0) {
                            (currentTotalTokens.toDouble() * 1000.0) / currentTotalDurationMs
                        } else {
                            result.overallTokPerSec
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (result.isSpeech) {
                                MetricPill(label = if (result.task == BenchmarkTask.STT) "1st Token" else "1st Audio", value = if (displayTtft > 0) "${displayTtft}ms" else "---", color = Color(0xFF00B0FF))
                                MetricPill(label = BenchmarkSpeech.RTF_LABEL, value = BenchmarkSpeech.rtfText(result.overallRealTimeFactor), color = BenchmarkSpeech.rtfColor(result.overallRealTimeFactor))
                                MetricPill(label = "Audio", value = String.format("%.1fs", result.totalAudioMs / 1000.0), color = Color(0xFFCE93D8))
                            } else {
                                MetricPill(label = "TTFT", value = if (displayTtft > 0) "${displayTtft}ms" else "---", color = Color(0xFF00B0FF))
                                MetricPill(label = "Throughput", value = if (displayTps > 0) String.format("%.1f t/s", displayTps) else "---", color = Color(0xFF00E676))
                                MetricPill(label = "Tokens", value = "$currentTotalTokens", color = Color(0xFFF59E0B))
                            }
                            MetricPill(label = "Total Duration", value = String.format("%.2fs", currentTotalDurationMs / 1000.0), color = Color(0xFFEC4899))
                            MetricPill(label = "ΔTemp", value = "+${String.format("%.1f", result.tempDeltaCelsius)}°C", color = Color(0xFFFF5252))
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
                    .padding(10.dp)
                    .nestedScroll(streamFollow)
                    .pinFollowGrowth(listScrollState, followingBottom, followMaxPx)
                    .verticalScroll(listScrollState),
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
                            } else null,
                        )
                        AssistantMessageBubble(
                            text = turn.response,
                            thinkingText = turn.thinkingText,
                            isGenerating = false,
                            isStillThinking = false,
                            modelName = candidate.model.displayName,
                            ttftMs = turn.ttftMs,
                            tokensPerSec = turn.tokPerSec,
                            totalTokens = turn.tokens,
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
                            } else null,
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
                        Text(
                            text = BenchmarkThrottle.turnThermalLine(turn),
                            fontSize = 10.5.sp,
                            fontWeight = if (BenchmarkThrottle.isThrottled(turn.maxThermalStatus)) FontWeight.Bold else FontWeight.Normal,
                            color = BenchmarkThrottle.statusColor(turn.maxThermalStatus),
                            fontFamily = FontFamily.Monospace,
                        )
                        BenchmarkThrottle.turnDecodeLine(turn)?.let { line ->
                            Text(
                                text = line,
                                fontSize = 10.5.sp,
                                color = BenchmarkThrottle.tpsColor(turn.tpsDropRatio),
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        if (result.isSpeech) BenchmarkSpeech.turnRtfLine(turn.generationMs, turn.audioDurationMs)?.let { line ->
                            Text(
                                text = line,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = BenchmarkSpeech.rtfColor(turn.generationRtf),
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        turn.wordErrorRate?.let { wer ->
                            BenchmarkWerLine(wer, turn.expectedAnswer, turn.response)
                        }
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
                                } else null,
                            )
                        }
                        val liveNow by rememberTickingNowMs(result.isRunning)
                        val liveElapsedMs = if (result.activeTurnStartTime > 0L) (liveNow - result.activeTurnStartTime).coerceAtLeast(0L) else 0L
                        val liveTtftMs = if (result.activeTurnFirstTokenTime > 0L) {
                            (result.activeTurnFirstTokenTime - result.activeTurnStartTime).coerceAtLeast(0L)
                        } else 0L
                        val liveTps = if (liveElapsedMs > 0L && result.activeTurnTokenCount > 0) {
                            (result.activeTurnTokenCount.toDouble() * 1000.0) / liveElapsedMs
                        } else 0.0

                        AssistantMessageBubble(
                            text = result.currentStreamingResponse,
                            thinkingText = result.currentStreamingThinking,
                            isGenerating = true,
                            isStillThinking = result.isStillThinking,
                            modelName = candidate.model.displayName,
                            captionSlot = {
                                Text(
                                    text = buildString {
                                        if (liveTtftMs > 0L) append(String.format(java.util.Locale.US, "%.2fs TTFT • ", liveTtftMs / 1000.0))
                                        if (liveTps > 0.0) append(String.format(java.util.Locale.US, "%.1f t/s • ", liveTps))
                                        if (result.activeTurnTokenCount > 0) append("${result.activeTurnTokenCount} tok • ")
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
                    }
                }
            }
        }
    }
}

/** Suite thermal sample interval. On-die sensors change faster than this; a read of ~45 zones costs ~1.5 ms. */
internal const val THERMAL_SAMPLE_MS = 250L

/**
 * Execution runner running Thermal gate -> Load -> Turn 1 -> Turn 2 -> Unload serially.
 */
private suspend fun runSerialBenchmarkSuite(
    context: Context,
    client: BindXClient?,
    candidates: List<BenchmarkCandidate>,
    prompts: List<String>,
    expectedAnswers: List<String>,
    images: List<BenchmarkImage> = emptyList(),
    task: BenchmarkTask = BenchmarkTask.TEXT,
    clips: List<BenchmarkClip> = emptyList(),
    settings: BenchmarkSettings,
    onUpdateResult: (BenchmarkCandidateResult) -> Unit,
    onRecordThermalRaw: (BenchmarkThermalPoint) -> Unit,
    onStatusChange: (Int, String?, ModelChromeStatus, ParkingModality) -> Unit,
    isCancelRequested: () -> Boolean,
    isSkipCooldownRequested: () -> Boolean = { false },
    onCooldownActive: (Boolean) -> Unit = {},
    previousResult: (BenchmarkCandidate) -> BenchmarkCandidateResult? = { null },
) {
    if (client == null) return

    // Thermal status is device-wide, so the Manager watches it for the whole suite; every sample carries it and is logged.
    lateinit var onRecordThermal: (BenchmarkThermalPoint) -> Unit
    var platformTts: android.speech.tts.TextToSpeech? = null
    val watcher = BenchmarkThermalWatcher(context) { status ->
        val snap = HardwareThermalMonitor.takeSnapshot(context)
        onRecordThermal(
            BenchmarkThermalPoint(
                timestampMs = System.currentTimeMillis(),
                tempCelsius = snap.socTempCelsius,
                batteryTempCelsius = snap.batteryTempCelsius,
                thermalStatus = status,
            ),
        )
    }
    onRecordThermal = { p ->
        val pt = if (p.thermalStatus == null) p.copy(thermalStatus = watcher.status) else p
        android.util.Log.i(
            "BenchmarkWorkspace",
            BenchmarkThrottle.logLine(pt.tempCelsius, pt.batteryTempCelsius, pt.thermalStatus, watcher.headroom(), pt.eventLabel),
        )
        onRecordThermalRaw(pt)
    }
    // Real SoC samples every THERMAL_SAMPLE_MS for the whole suite (every task); the read runs on IO, no smoothing.
    val thermalSampler = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext()).launch {
        while (true) {
            val snap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { HardwareThermalMonitor.takeSnapshot(context) }
            onRecordThermalRaw(
                BenchmarkThermalPoint(
                    timestampMs = snap.timestampMs,
                    tempCelsius = snap.socTempCelsius,
                    batteryTempCelsius = snap.batteryTempCelsius,
                    thermalStatus = watcher.status,
                ),
            )
            kotlinx.coroutines.delay(THERMAL_SAMPLE_MS)
        }
    }
    try {

        for ((index, candidate) in candidates.withIndex()) {
            if (isCancelRequested()) break

            val candidateModality = ParkingModality.fromHubCode(candidate.model.modality) ?: ParkingModality.TEXT
            val candidateNumber = index + 1

            // Installed check right before each candidate: a missing model is skipped and keeps its old results.
            val installedIds = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                Modality.ALL.flatMap { client.getAvailableModels(it) }.map { it.id }.toSet()
            }
            val skipped = BenchmarkInstallCheck.skipResult(candidate, task, installedIds, previousResult(candidate))
            if (skipped != null) {
                android.util.Log.w("BenchmarkWorkspace", "BENCH_SKIP_NOT_INSTALLED model=${candidate.model.id} installed=${installedIds.size}")
                onUpdateResult(skipped)
                onStatusChange(index, BenchmarkInstallCheck.SKIPPED_NOT_INSTALLED, ModelChromeStatus.IDLE, candidateModality)
                continue
            }

            // Thermal gate before EVERY run (first one included): hold until SoC/Bat are at or below resume.
            if (settings.enableThermalCooldown) {
                val batResume = settings.cooldownTargetCelsius
                var cooldownStarted = false
                val outcome = try {
                    BenchmarkCooldownPolicy.awaitResume(
                        batteryResumeCelsius = batResume,
                        read = {
                            val snap = HardwareThermalMonitor.takeSnapshot(context)
                            BenchmarkCooldownPolicy.Reading(snap.socTempCelsius, snap.batteryTempCelsius)
                        },
                        isCancelled = isCancelRequested,
                        isSkipped = isSkipCooldownRequested,
                        onWaiting = { r, elapsedMs ->
                            if (!cooldownStarted) {
                                cooldownStarted = true
                                onCooldownActive(true)
                            }
                            onRecordThermal(
                                BenchmarkThermalPoint(
                                    timestampMs = System.currentTimeMillis(),
                                    tempCelsius = r.socCelsius,
                                    batteryTempCelsius = r.batteryCelsius,
                                    eventLabel = if (elapsedMs == 0L) "$candidateNumber Cooldown Start" else null,
                                    isCooldown = elapsedMs == 0L,
                                )
                            )
                            onStatusChange(
                                index,
                                BenchmarkCooldownPolicy.statusText(r, batResume, elapsedMs),
                                ModelChromeStatus.IDLE,
                                candidateModality,
                            )
                        },
                    )
                } catch (e: BenchmarkCooldownPolicy.SensorUnavailableException) {
                    onCooldownActive(false)
                    onUpdateResult(
                        BenchmarkCandidateResult(
                            candidate = candidate,
                            isFinished = true,
                            errorMessage = e.message,
                        )
                    )
                    onStatusChange(index, null, ModelChromeStatus.IDLE, candidateModality)
                    break
                }
                if (cooldownStarted) {
                    val endCd = HardwareThermalMonitor.takeSnapshot(context)
                    onRecordThermal(
                        BenchmarkThermalPoint(
                            timestampMs = System.currentTimeMillis(),
                            tempCelsius = endCd.socTempCelsius,
                            batteryTempCelsius = endCd.batteryTempCelsius,
                            eventLabel = if (outcome == BenchmarkCooldownPolicy.Outcome.SKIPPED) "$candidateNumber Cooldown Skipped" else "$candidateNumber Cooldown End",
                            isCooldown = true,
                        )
                    )
                    onCooldownActive(false)
                }
                if (outcome == BenchmarkCooldownPolicy.Outcome.CANCELLED) break
            }

            val startSnap = HardwareThermalMonitor.takeSnapshot(context)
            val startTemp = startSnap.socTempCelsius
            onRecordThermal(
                BenchmarkThermalPoint(
                    timestampMs = System.currentTimeMillis(),
                    tempCelsius = startSnap.socTempCelsius,
                    batteryTempCelsius = startSnap.batteryTempCelsius,
                    eventLabel = "$candidateNumber Start: ${candidate.model.displayName}",
                )
            )

            var result = BenchmarkCandidateResult(
                candidate = candidate,
                task = task,
                isRunning = true,
                startTempCelsius = startTemp,
            )
            onUpdateResult(result)
            onStatusChange(index, null, ModelChromeStatus.LOADING_WEIGHTS, candidateModality)

            val completedTurns = mutableListOf<TurnResult>()
            var suiteTokens = 0
            var totalDuration = 0L

            try {
                onStatusChange(index, "Unloading previous model...", ModelChromeStatus.UNLOADING, candidateModality)
                sendUnloadBroadcast(context)
                delay(250)

                // Warm Priming if enabled
                if (settings.runMode == BenchmarkRunMode.WARM_PRIMED) {
                    onStatusChange(index, "Priming ${candidate.model.displayName}...", ModelChromeStatus.WARMING_UP, candidateModality)
                    val primeReq = if (task == BenchmarkTask.TTS && PlatformTts.isPlatform(candidate.model.id)) {
                        null
                    } else if (task == BenchmarkTask.STT && candidate.model.id == BenchmarkSttInputs.PLATFORM_STT_ID) {
                        null
                    } else if (task == BenchmarkTask.TTS) {
                        ttsBenchmarkRequest(candidate, "Hi.")
                    } else if (task == BenchmarkTask.STT) {
                        sttBenchmarkRequest(candidate, readClipWav(clips.first()))
                    } else {
                        InferenceRequest(
                            requestId = UUID.randomUUID().toString(),
                            prompt = "Hi",
                            modality = Modality.TEXT_LLM,
                            preferredModelId = candidate.model.id,
                            executionMode = ExecutionMode.INTERACTIVE,
                            textParams = TextGenerationParams(temperature = 0.0f, maxTokens = 4),
                            acceleration = candidate.acceleration,
                        )
                    }
                    if (primeReq != null) try {
                        client.streamEvents(primeReq).collect {}
                    } catch (_: Throwable) {}
                    delay(150)
                }

                // Decode shared test images once per candidate at this model's max edge.
                val frames = if (images.isEmpty() || task != BenchmarkTask.TEXT) {
                    emptyList()
                } else {
                    val maxEdge = candidate.model.maxImageEdge.takeIf { it > 0 } ?: ImageFrameLoader.MAX_PATCH_EDGE
                    withContext(Dispatchers.IO) {
                        images.map { img ->
                            try {
                                ImageFrameLoader.load(context, Uri.parse(img.uri), maxEdge)
                            } catch (e: IllegalArgumentException) {
                                throw IllegalStateException("Could not decode test image ${img.name}: ${e.message}", e)
                            }
                        }
                    }
                }

                // Execute each prompt in queue
                for ((turnIdx, promptText) in prompts.withIndex()) {
                    if (isCancelRequested()) break
                    val turnExpected = expectedAnswers.getOrNull(turnIdx) ?: ""
                    onStatusChange(index, "Generating Turn ${turnIdx + 1} with ${candidate.model.displayName}...", ModelChromeStatus.GENERATING, candidateModality)

                    if (task != BenchmarkTask.TEXT) {
                        result = result.copy(activeTurnStartTime = System.currentTimeMillis(), activeTurnFirstTokenTime = 0L)
                        onUpdateResult(result)
                        val speechThermal = watcher.beginTurn()
                        val turn = try { if (task == BenchmarkTask.TTS && PlatformTts.isPlatform(candidate.model.id)) {
                            // OS engine, run here in the Manager; opened once per suite, fails clearly if init fails.
                            val engine = platformTts ?: PlatformTts.open(context).also { platformTts = it }
                            runPlatformTtsBenchmarkTurn(context, engine, candidate, promptText)
                        } else if (task == BenchmarkTask.TTS) {
                            runTtsBenchmarkTurn(context, client, candidate, promptText) { startMs, firstMs ->
                                result = result.copy(activeTurnStartTime = startMs, activeTurnFirstTokenTime = firstMs)
                                onUpdateResult(result)
                            }
                        } else if (candidate.model.id == BenchmarkSttInputs.PLATFORM_STT_ID) {
                            // OS recognizer, run here in the Manager on the clip's PCM (API 33 audio-source pipe, no mic).
                            runPlatformSttBenchmarkTurn(context, clips[turnIdx])
                        } else {
                            runSttBenchmarkTurn(client, candidate, clips[turnIdx]) { startMs, firstMs, count, text ->
                                result = result.copy(
                                    activeTurnStartTime = startMs,
                                    activeTurnFirstTokenTime = firstMs,
                                    activeTurnTokenCount = count,
                                    currentStreamingResponse = text,
                                )
                                onUpdateResult(result)
                            }
                        } } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Record the failed turn so its error shows on the results page and in the matrix.
                            val msg = e.message ?: "Execution failed"
                            watcher.endTurn(speechThermal)
                            completedTurns.add(
                                TurnResult(
                                    prompt = promptText, expectedAnswer = turnExpected, response = "", error = msg,
                                    maxThermalStatus = speechThermal.maxStatus, minThermalHeadroom = speechThermal.minHeadroom,
                                ),
                            )
                            result = result.copy(
                                turns = completedTurns.toList(),
                                currentStreamingResponse = "",
                                activeTurnStartTime = 0L,
                                activeTurnFirstTokenTime = 0L,
                                activeTurnTokenCount = 0,
                                errorMessage = result.errorMessage ?: msg,
                            )
                            onUpdateResult(result)
                            break
                        }
                        watcher.endTurn(speechThermal)
                        completedTurns.add(turn.copy(maxThermalStatus = speechThermal.maxStatus, minThermalHeadroom = speechThermal.minHeadroom))
                        totalDuration += turn.durationMs
                        val snap = HardwareThermalMonitor.takeSnapshot(context)
                        onRecordThermal(
                            BenchmarkThermalPoint(
                                timestampMs = System.currentTimeMillis(),
                                tempCelsius = snap.socTempCelsius,
                                batteryTempCelsius = snap.batteryTempCelsius,
                                eventLabel = null,
                            )
                        )
                        suiteTokens += turn.tokens
                        result = result.copy(
                            turns = completedTurns.toList(),
                            currentStreamingResponse = "",
                            activeTurnStartTime = 0L,
                            activeTurnFirstTokenTime = 0L,
                            activeTurnTokenCount = 0,
                            totalTokens = suiteTokens,
                            totalDurationMs = totalDuration,
                        )
                        onUpdateResult(result)
                        continue
                    }

                    val turnStartTime = System.currentTimeMillis()
                    val turnThermal = watcher.beginTurn()
                    // Token arrival times, stamped off the main thread (flowOn below) so UI work does not skew the slices.
                    val tokenTimesNs = ArrayList<Long>()
                    var firstTokenTime = 0L
                    var tokenCount = 0
                    val rawAccumulated = StringBuilder()
                    var promptTokensCount = 0
                    var prefillDurationMs = 0L
                    var prefillTps = 0.0
                    var peakRssKb = 0L
                    var backend = ""

                    val baseReq = InferenceRequest(
                        requestId = UUID.randomUUID().toString(),
                        prompt = promptText,
                        modality = BenchmarkVisionInputs.requestModality(candidate.model.modality, frames.isNotEmpty()),
                        preferredModelId = candidate.model.id,
                        executionMode = ExecutionMode.INTERACTIVE,
                        textParams = TextGenerationParams(
                            temperature = settings.temperature,
                            maxTokens = settings.maxTokens,
                            applyChatTemplate = true,
                            thoughtTier = settings.thoughtTier,
                        ),
                        acceleration = candidate.acceleration,
                    )
                    // Client closes these shared-memory regions after the send.
                    val req = if (frames.isEmpty()) baseReq else FrameMemoryHelper.attachFrames(baseReq, frames.map { it.toFrameInput() })

                    var turnError: String? = null
                    client.streamEvents(req)
                        .map { it to System.nanoTime() }
                        .flowOn(Dispatchers.Default)
                        .catch { e ->
                            turnError = e.message ?: "Stream error"
                            result = result.copy(errorMessage = result.errorMessage ?: turnError)
                        }
                        .collect { (event, atNs) ->
                            when (event) {
                                is InferenceEvent.Prefill -> {
                                    promptTokensCount = event.promptTokens
                                    prefillDurationMs = event.prefillMs
                                    if (prefillDurationMs > 0 && promptTokensCount > 0) {
                                        prefillTps = (promptTokensCount.toDouble() * 1000.0) / prefillDurationMs
                                    }
                                }
                                is InferenceEvent.Token -> {
                                    val now = System.currentTimeMillis()
                                    if (firstTokenTime == 0L) {
                                        firstTokenTime = now
                                    }
                                    tokenCount++
                                    tokenTimesNs.add(atNs)
                                    rawAccumulated.append(event.text)

                                    val parsed = parseThoughtTags(rawAccumulated.toString(), isStreaming = true)
                                    result = result.copy(
                                        currentStreamingResponse = parsed.answer,
                                        currentStreamingThinking = parsed.thinking,
                                        isStillThinking = parsed.isStillThinking,
                                        activeTurnStartTime = turnStartTime,
                                        activeTurnFirstTokenTime = firstTokenTime,
                                        activeTurnTokenCount = tokenCount,
                                    )
                                    onUpdateResult(result)
                                }
                                is InferenceEvent.Complete -> {
                                    val stats = event.stats
                                    if (stats != null) {
                                        peakRssKb = stats.peakRssKb
                                        backend = stats.backend
                                        if (promptTokensCount == 0 && stats.promptTokens > 0) {
                                            promptTokensCount = stats.promptTokens
                                        }
                                        if (prefillDurationMs == 0L && stats.prefillMs > 0L) {
                                            prefillDurationMs = stats.prefillMs
                                        }
                                        if (prefillDurationMs > 0L && promptTokensCount > 0) {
                                            prefillTps = (promptTokensCount.toDouble() * 1000.0) / prefillDurationMs
                                        }
                                    }
                                }
                                is InferenceEvent.Error -> {
                                    turnError = event.message.ifBlank { "Inference failed" }
                                    result = result.copy(errorMessage = result.errorMessage ?: turnError)
                                }
                                else -> {}
                            }
                        }

                    watcher.endTurn(turnThermal)
                    val turnEndTime = System.currentTimeMillis()
                    val turnDuration = turnEndTime - turnStartTime
                    val ttft = if (firstTokenTime > 0) firstTokenTime - turnStartTime else 0L
                    val tps = if (turnDuration > 0 && tokenCount > 0) (tokenCount.toDouble() / (turnDuration / 1000.0)) else 0.0

                    // Fallback for prefill if engine did not report explicit prefill event
                    if (prefillDurationMs == 0L && ttft > 0L) {
                        prefillDurationMs = ttft
                    }
                    if (promptTokensCount == 0) {
                        promptTokensCount = (promptText.length / 4).coerceAtLeast(1)
                    }
                    if (prefillTps == 0.0 && prefillDurationMs > 0L) {
                        prefillTps = (promptTokensCount.toDouble() * 1000.0) / prefillDurationMs
                    }

                    val finalParsed = parseThoughtTags(rawAccumulated.toString(), isStreaming = false)
                    val isEvalTurn = settings.enableAutomatedEval && turnExpected.isNotBlank()
                    val evalPassed = if (isEvalTurn && turnError == null) {
                        finalParsed.answer.contains(turnExpected.trim(), ignoreCase = true)
                    } else {
                        null
                    }

                    val thoughtTokensCount = if (!finalParsed.thinking.isNullOrBlank()) {
                        (finalParsed.thinking.length / 4).coerceAtLeast(1)
                    } else 0

                    completedTurns.add(
                        TurnResult(
                            prompt = promptText,
                            expectedAnswer = turnExpected,
                            response = finalParsed.answer,
                            thinkingText = finalParsed.thinking,
                            ttftMs = ttft,
                            tokPerSec = tps,
                            promptTokens = promptTokensCount,
                            prefillMs = prefillDurationMs,
                            prefillTokPerSec = prefillTps,
                            tokens = tokenCount,
                            thoughtTokens = thoughtTokensCount,
                            durationMs = turnDuration,
                            evalPassed = evalPassed,
                            peakRssKb = peakRssKb,
                            backend = backend,
                            error = turnError,
                            maxThermalStatus = turnThermal.maxStatus,
                            minThermalHeadroom = turnThermal.minHeadroom,
                            tpsDropRatio = BenchmarkThrottle.tpsDropRatio(tokenTimesNs),
                            peakTokPerSec = BenchmarkThrottle.peakSliceTps(tokenTimesNs),
                        )
                    )

                    suiteTokens += tokenCount
                    totalDuration += turnDuration

                    result = result.copy(
                        turns = completedTurns.toList(),
                        currentStreamingResponse = "",
                        currentStreamingThinking = null,
                        isStillThinking = false,
                        activeTurnStartTime = 0L,
                        activeTurnFirstTokenTime = 0L,
                        activeTurnTokenCount = 0,
                        totalTokens = suiteTokens,
                        totalThoughtTokens = completedTurns.sumOf { it.thoughtTokens },
                        totalDurationMs = totalDuration,
                    )
                    onUpdateResult(result)
                    // Fail fast: later turns build on this one, so the candidate stops at its first error.
                    if (turnError != null) break
                }
            } catch (e: Exception) {
                result = result.copy(errorMessage = e.message ?: "Execution failed")
            } finally {
                val endSnap = HardwareThermalMonitor.takeSnapshot(context)
                onRecordThermal(
                    BenchmarkThermalPoint(
                        timestampMs = System.currentTimeMillis(),
                        tempCelsius = endSnap.socTempCelsius,
                        batteryTempCelsius = endSnap.batteryTempCelsius,
                        eventLabel = "$candidateNumber End: ${candidate.model.displayName}",
                    )
                )

                result = result.copy(
                    isRunning = false,
                    isFinished = true,
                    endTempCelsius = endSnap.socTempCelsius,
                )
                onUpdateResult(result)

                onStatusChange(index, "Unloading model...", ModelChromeStatus.UNLOADING, candidateModality)
                sendUnloadBroadcast(context)
                delay(250)

                onStatusChange(index, null, ModelChromeStatus.IDLE, candidateModality)
            }
        }
    } finally {
        watcher.close()
        thermalSampler.cancel()
        platformTts?.shutdown()
    }
}

private fun sendUnloadBroadcast(context: Context) {
    try {
        val intent = Intent("org.bindx.runtime.action.UNLOAD_KEEP_WARM").apply {
            setPackage("org.bindx.runtime")
        }
        context.startService(intent)
    } catch (_: Throwable) {}
}

@Composable
private fun MetricPill(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, color = Color.Gray, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
        Text(text = value, color = color, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}

/**
 * One sortable column of the Summary Performance Matrix.
 * Header text uses [color], the same color as the cell text (per-cell overrides via [cellColor]).
 */
internal data class SummaryMatrixColumn(
    val id: String,
    val title: String,
    val width: androidx.compose.ui.unit.Dp,
    val color: Color,
    val text: (BenchmarkCandidateResult) -> String,
    /** Double for numeric columns, String for text columns, null when the cell is empty ("---"). */
    val sortValue: (BenchmarkCandidateResult) -> Any?,
    val cellColor: (BenchmarkCandidateResult) -> Color = { color },
    val bold: (BenchmarkCandidateResult) -> Boolean = { false },
    val monospace: Boolean = true,
    /** Numeric columns sort high-to-low on first tap, text columns A-Z. */
    val numeric: Boolean = true,
    /** Numeric columns where smaller is better (RTF, WER) sort low-to-high on first tap. */
    val lowerIsBetter: Boolean = false,
)

/** Natural ("numeric-aware") string compare: "Qwen 1.7B" < "Qwen 14B", case-insensitive. */
internal fun naturalCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            val si = i
            val sj = j
            while (i < a.length && a[i].isDigit()) i++
            while (j < b.length && b[j].isDigit()) j++
            val na = a.substring(si, i).trimStart('0')
            val nb = b.substring(sj, j).trimStart('0')
            if (na.length != nb.length) return na.length - nb.length
            val c = na.compareTo(nb)
            if (c != 0) return c
        } else {
            val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (c != 0) return c
            i++
            j++
        }
    }
    return (a.length - i) - (b.length - j)
}

/** Numbers compare numerically, everything else naturally. */
internal fun compareMatrixValues(a: Any, b: Any): Int =
    if (a is Number && b is Number) a.toDouble().compareTo(b.toDouble())
    else naturalCompare(a.toString(), b.toString())

/** Stable sort; rows with no value ("---") always go last regardless of direction. */
internal fun <T> sortMatrixRows(rows: List<T>, ascending: Boolean, key: (T) -> Any?): List<T> {
    val (present, missing) = rows.partition { key(it) != null }
    val sorted = present.sortedWith { x, y ->
        val c = compareMatrixValues(key(x)!!, key(y)!!)
        if (ascending) c else -c
    }
    return sorted + missing
}

private fun fmt1(v: Double): String = String.format("%.1f", v)

internal fun buildSummaryMatrixColumns(
    maxTurnCount: Int,
    hasAnyReasoning: Boolean,
    hasAnyEval: Boolean,
    hasText: Boolean = true,
    hasSpeech: Boolean = false,
    hasWer: Boolean = false,
    firstOutTitle: String = "1st Audio",
    hasIssues: Boolean = false,
): List<SummaryMatrixColumn> {
    val cols = mutableListOf<SummaryMatrixColumn>()
    cols += SummaryMatrixColumn(
        id = "model", title = "Model", width = 130.dp, color = Color.White,
        text = { it.candidate.displayLabel }, sortValue = { it.candidate.displayLabel },
        cellColor = { r -> if (BenchmarkErrors.hasError(r)) BenchmarkErrors.ERROR_COLOR else Color.White },
        monospace = false, numeric = false,
    )
    if (hasIssues) {
        // Error state per row: red "Error: <message>", amber "Skipped", else "OK". Sorts A-Z like other text columns.
        cols += SummaryMatrixColumn(
            id = "status", title = "Status", width = 180.dp, color = Color(0xFFB0BEC5),
            text = { r -> BenchmarkErrors.statusText(r) }, sortValue = { r -> BenchmarkErrors.statusText(r) },
            cellColor = { r ->
                when {
                    BenchmarkErrors.hasError(r) -> BenchmarkErrors.ERROR_COLOR
                    r.skippedReason != null -> Color(0xFFFFA726)
                    else -> Color(0xFF00E676)
                }
            },
            bold = { r -> BenchmarkErrors.hasError(r) },
            monospace = false, numeric = false,
        )
    }
    cols += SummaryMatrixColumn(
        id = "format", title = "Format", width = 62.dp, color = Color(0xFF90CAF9),
        text = { it.candidate.model.format }, sortValue = { it.candidate.model.format.ifBlank { null } },
        numeric = false,
    )
    if (hasText) cols += accelMatrixColumn()
    if (hasSpeech) {
        // Primary speech metric (TTS and STT): generation time / audio duration, lower is better; n/a when not reported.
        cols += SummaryMatrixColumn(
            id = "rtf", title = "RTF", width = 56.dp, color = BenchmarkSpeech.RTF_FAST_COLOR,
            text = { r -> BenchmarkSpeech.rtfText(r.overallRealTimeFactor) },
            sortValue = { r -> r.overallRealTimeFactor.takeIf { it > 0 } },
            cellColor = { r -> BenchmarkSpeech.rtfColor(r.overallRealTimeFactor) },
            bold = { true },
            lowerIsBetter = true,
        )
        cols += SummaryMatrixColumn(
            id = "ttfa", title = firstOutTitle, width = 70.dp, color = Color(0xFF00B0FF),
            text = { r -> r.turns.firstOrNull()?.takeIf { r.isSpeech && it.ttftMs > 0 }?.let { "${it.ttftMs}ms" } ?: "---" },
            sortValue = { r -> r.turns.firstOrNull()?.takeIf { r.isSpeech && it.ttftMs > 0 }?.ttftMs?.toDouble() },
        )
        cols += SummaryMatrixColumn(
            id = "audio", title = "Audio", width = 62.dp, color = Color(0xFFCE93D8),
            text = { r -> if (r.totalAudioMs > 0) String.format("%.1fs", r.totalAudioMs / 1000.0) else "---" },
            sortValue = { r -> r.totalAudioMs.takeIf { it > 0 }?.toDouble() },
        )
    }
    if (hasWer) {
        cols += SummaryMatrixColumn(
            id = "wer", title = "WER", width = 58.dp, color = Color(0xFFFFD54F),
            text = { r -> r.meanWordErrorRate?.let { String.format("%.1f%%", it * 100) } ?: "---" },
            sortValue = { r -> r.meanWordErrorRate },
            bold = { true },
            lowerIsBetter = true,
        )
    }
    if (hasText) cols += textMatrixColumns(maxTurnCount, hasAnyReasoning)
    cols += peakRamMatrixColumn()
    cols += SummaryMatrixColumn(
        id = "total", title = "Total Time", width = 74.dp, color = Color(0xFFEC4899),
        text = { r -> String.format("%.2fs", r.totalDurationMs / 1000.0) },
        sortValue = { r -> r.totalDurationMs.toDouble() },
    )
    cols += SummaryMatrixColumn(
        id = "dtemp", title = "\u0394Temp", width = 60.dp, color = Color(0xFFFF5252),
        text = { r -> "+${fmt1(r.tempDeltaCelsius.toDouble())}\u00B0C" },
        sortValue = { r -> r.tempDeltaCelsius.toDouble() },
    )
    cols += thermalMatrixColumn()
    if (hasAnyEval) cols += evalMatrixColumn()
    return cols
}

/** Max Android thermal status over the run's turns: red "Throttled (X)" at MODERATE+, amber LIGHT, green NONE, "---" unknown. */
private fun thermalMatrixColumn(): SummaryMatrixColumn =
    SummaryMatrixColumn(
        id = "thermal", title = "Thermal", width = 132.dp, color = Color(0xFFB0BEC5),
        text = { r -> BenchmarkThrottle.statusText(BenchmarkThrottle.maxStatus(r)) },
        sortValue = { r -> BenchmarkThrottle.maxStatus(r)?.toDouble() },
        cellColor = { r -> BenchmarkThrottle.statusColor(BenchmarkThrottle.maxStatus(r)) },
        bold = { r -> BenchmarkThrottle.isThrottled(BenchmarkThrottle.maxStatus(r)) },
    )

private fun textMatrixColumns(maxTurnCount: Int, hasAnyReasoning: Boolean): List<SummaryMatrixColumn> {
    val cols = mutableListOf<SummaryMatrixColumn>()
    val turnIndices = if (maxTurnCount > 1) (0 until maxTurnCount).toList() else listOf(0)
    for (i in turnIndices) {
        val prefix = if (maxTurnCount > 1) "P${i + 1} " else ""
        cols += SummaryMatrixColumn(
            id = "prefill$i", title = if (maxTurnCount > 1) "${prefix}Prefill" else "Prefill t/s",
            width = 80.dp, color = Color(0xFF81D4FA),
            text = { r -> r.turns.getOrNull(i)?.prefillTokPerSec?.takeIf { it > 0 }?.let { fmt1(it) } ?: "---" },
            sortValue = { r -> r.turns.getOrNull(i)?.prefillTokPerSec?.takeIf { it > 0 } },
        )
        cols += SummaryMatrixColumn(
            id = "gen$i", title = "${prefix}Gen t/s",
            width = 78.dp, color = Color(0xFF80CBC4),
            text = { r -> r.turns.getOrNull(i)?.tokPerSec?.takeIf { it > 0 }?.let { fmt1(it) } ?: "---" },
            sortValue = { r -> r.turns.getOrNull(i)?.tokPerSec?.takeIf { it > 0 } },
        )
    }
    cols += SummaryMatrixColumn(
        id = "avg", title = "Avg t/s", width = 66.dp, color = Color(0xFF00E676),
        text = { r -> if (r.overallTokPerSec > 0) fmt1(r.overallTokPerSec) else "---" },
        sortValue = { r -> r.overallTokPerSec.takeIf { it > 0 } },
        bold = { true },
    )
    // Fastest 16-token decode slice over the run's turns (client-side arrival times).
    cols += SummaryMatrixColumn(
        id = "peaktps", title = "Peak t/s", width = 68.dp, color = Color(0xFF69F0AE),
        text = { r -> BenchmarkThrottle.peakTps(r)?.let { fmt1(it) } ?: "---" },
        sortValue = { r -> BenchmarkThrottle.peakTps(r) },
    )
    // Secondary throttle hint, separate from Thermal: worst last/first 16-token slice ratio; amber below 0.75.
    cols += SummaryMatrixColumn(
        id = "tpsdrop", title = "TPS drop", width = 70.dp, color = Color(0xFFFFA726),
        text = { r -> BenchmarkThrottle.minTpsRatio(r)?.let { String.format(java.util.Locale.US, "%.2f\u00D7", it) } ?: "---" },
        sortValue = { r -> BenchmarkThrottle.minTpsRatio(r) },
        cellColor = { r -> BenchmarkThrottle.tpsColor(BenchmarkThrottle.minTpsRatio(r)) },
    )
    cols += SummaryMatrixColumn(
        id = "tokens", title = "Tokens", width = 62.dp, color = Color(0xFFFFD54F),
        text = { r -> "${r.totalTokens}" }, sortValue = { r -> r.totalTokens.toDouble() },
        bold = { true },
    )
    if (hasAnyReasoning) {
        cols += SummaryMatrixColumn(
            id = "reasoning", title = "Reasoning", width = 76.dp, color = Color(0xFFCE93D8),
            text = { r -> if (r.totalThoughtTokens > 0) "${r.totalThoughtTokens}" else "---" },
            sortValue = { r -> r.totalThoughtTokens.takeIf { it > 0 }?.toDouble() },
            cellColor = { r -> if (r.totalThoughtTokens > 0) Color(0xFFCE93D8) else Color.DarkGray },
            bold = { r -> r.totalThoughtTokens > 0 },
        )
    }
    return cols
}

internal fun formatPeakRam(kb: Long): String = "${kb / 1024} MB"

/** Worker peak RSS (max over turns). Lower is better; "---" when the runtime did not measure it. */
/** Task 10: backend the turns ran on ("GPU"); "requested → actual" in red only when an explicit profile ran elsewhere. */
private fun accelMatrixColumn(): SummaryMatrixColumn =
    SummaryMatrixColumn(
        id = "accel", title = "Accel", width = 84.dp, color = BenchmarkAcceleration.GPU_COLOR,
        text = { r -> BenchmarkAcceleration.cellText(r) },
        sortValue = { r -> BenchmarkAcceleration.cellText(r) },
        cellColor = { r -> BenchmarkAcceleration.cellColor(r) },
        numeric = false,
    )

private fun peakRamMatrixColumn(): SummaryMatrixColumn =
    SummaryMatrixColumn(
        id = "peakram", title = "Peak RAM", width = 76.dp, color = Color(0xFFFFAB40),
        text = { r -> r.peakRssKb?.let(::formatPeakRam) ?: "---" },
        sortValue = { r -> r.peakRssKb?.toDouble() },
    )

private fun evalMatrixColumn(): SummaryMatrixColumn =
        SummaryMatrixColumn(
            id = "eval", title = "Eval", width = 56.dp, color = Color(0xFF00E676),
            text = { r -> evalLabel(r) },
            sortValue = { r -> when (evalLabel(r)) { "PASS" -> 1.0; "FAIL" -> 0.0; else -> null } },
            cellColor = { r ->
                when (evalLabel(r)) {
                    "PASS" -> Color(0xFF00E676)
                    "FAIL" -> Color(0xFFFF5252)
                    else -> Color.Gray
                }
            },
            bold = { true },
        )

private fun evalLabel(r: BenchmarkCandidateResult): String {
    val evalTurns = r.turns.mapNotNull { it.evalPassed }
    return when {
        evalTurns.isEmpty() -> "--"
        evalTurns.all { it } -> "PASS"
        else -> "FAIL"
    }
}

/** Name of an unsaved benchmark, and its first prompt. */
private const val DEFAULT_BENCHMARK_NAME = "Quick Benchmark"
private const val DEFAULT_PROMPT = "Explain quantum computing in three clear, simple sentences."

/** Yes/no prompt before deleting results (entry Remove, picker untoggle, saved benchmark Delete). */
@Composable
private fun BenchmarkConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold) },
        text = { Text(message, color = Color(0xFFDDDDDD), fontSize = 12.5.sp) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirmLabel, color = Color(0xFFFF5252), fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Color.Gray) } },
        containerColor = Color(0xFF1E1E24),
    )
}

/**
 * Summary Performance Matrix View comparing all tested candidates.
 * Tap a column heading to sort (tap again to flip direction).
 */
@Composable
fun BenchmarkSummaryMatrixView(
    results: List<BenchmarkCandidateResult>,
    prompts: List<String>,
    showEvalColumn: Boolean = true,
    benchmarkName: String? = null,
    benchmarkSettings: BenchmarkSettings? = null,
    onCopyMarkdown: () -> Unit,
    onBack: (() -> Unit)? = null,
    onOpenThermalGraph: (() -> Unit)? = null,
    thermalPoints: List<BenchmarkThermalPoint> = emptyList(),
    thermalStartingTemp: Float = 0f,
    modifier: Modifier = Modifier,
) {
    val matrixContext = LocalContext.current
    var hiddenColumns by remember { mutableStateOf(BenchmarkMatrixColumns.loadHidden(matrixContext)) }
    var showColumnsMenu by remember { mutableStateOf(false) }
    var showOptionsMenu by remember { mutableStateOf(false) }
    // Portrait: one options button (Columns, Copy MD, Thermal graph). Landscape: separate buttons, graph beside the matrix.
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val thermalBeside = landscape && onOpenThermalGraph != null
    val maxTurnCount = prompts.size.coerceAtLeast(results.maxOfOrNull { it.turns.size } ?: 1)
    val hasAnyEval = showEvalColumn && results.any { r -> r.turns.any { it.evalPassed != null } }
    val hasAnyReasoning = results.any { it.totalThoughtTokens > 0 }
    val allColumns = remember(results, maxTurnCount, hasAnyReasoning, hasAnyEval) {
        matrixColumnsFor(results, maxTurnCount, hasAnyReasoning, hasAnyEval)
    }
    val columns = BenchmarkMatrixColumns.visible(allColumns, hiddenColumns)
    val menuColumns = allColumns
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF16161A)),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
            modifier = Modifier.weight(if (thermalBeside) 1.6f else 1f).fillMaxHeight(),
        ) {
            Column(
                modifier = Modifier
                    .padding(12.dp)
                    .fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Summary Performance Matrix",
                            color = Color.White,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!benchmarkName.isNullOrBlank()) {
                            Text(
                                text = benchmarkName,
                                color = Color(0xFF00E676),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Box {
                        if (landscape) {
                            Button(
                                onClick = { showColumnsMenu = true },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222228)),
                                border = BorderStroke(1.dp, Color(0xFF333333)),
                                shape = RoundedCornerShape(6.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text("Columns", color = Color.White, fontSize = 11.sp)
                            }
                        } else {
                            IconButton(onClick = { showOptionsMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Matrix options", tint = Color.White)
                            }
                            DropdownMenu(expanded = showOptionsMenu, onDismissRequest = { showOptionsMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Columns", fontSize = 12.sp) },
                                    leadingIcon = { Icon(Icons.Default.ViewColumn, contentDescription = null) },
                                    onClick = {
                                        showOptionsMenu = false
                                        showColumnsMenu = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Copy MD", fontSize = 12.sp) },
                                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                                    onClick = {
                                        showOptionsMenu = false
                                        onCopyMarkdown()
                                    },
                                )
                                if (onOpenThermalGraph != null) {
                                    DropdownMenuItem(
                                        text = { Text("Thermal graph", fontSize = 12.sp) },
                                        leadingIcon = { Icon(Icons.Default.Thermostat, contentDescription = null) },
                                        onClick = {
                                            showOptionsMenu = false
                                            onOpenThermalGraph()
                                        },
                                    )
                                }
                            }
                        }
                        DropdownMenu(expanded = showColumnsMenu, onDismissRequest = { showColumnsMenu = false }) {
                            BenchmarkMatrixColumns.groups(menuColumns).forEach { (group, label) ->
                                DropdownMenuItem(
                                    text = { Text(label, fontSize = 12.sp) },
                                    leadingIcon = { Checkbox(checked = group !in hiddenColumns, onCheckedChange = null) },
                                    onClick = {
                                        hiddenColumns = BenchmarkMatrixColumns.toggle(hiddenColumns, group)
                                        BenchmarkMatrixColumns.saveHidden(matrixContext, hiddenColumns)
                                    },
                                )
                            }
                        }
                    }
                    if (landscape) {
                        Button(
                            onClick = onCopyMarkdown,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222228)),
                            border = BorderStroke(1.dp, Color(0xFF333333)),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(13.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Copy MD", color = Color(0xFF00E676), fontSize = 11.sp)
                        }
                    }
                    if (onBack != null) {
                        Button(
                            onClick = onBack,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222228)),
                            border = BorderStroke(1.dp, Color(0xFF333333)),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Back", color = Color.White, fontSize = 11.sp)
                        }
                    }
                }

                // Screenshot-friendly Settings Chip Header
                if (benchmarkSettings != null) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFF1C1C22),
                        border = BorderStroke(1.dp, Color(0xFF2A2A30)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("CTX: ${benchmarkSettings.contextWindow}", color = Color(0xFF81D4FA), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                            Text("MAX: ${benchmarkSettings.maxTokens}", color = Color(0xFF80CBC4), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                            Text("TEMP: ${benchmarkSettings.temperature}", color = Color(0xFFFFD54F), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                            Text("TOP-P: ${benchmarkSettings.topP}", color = Color(0xFFCE93D8), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                            Text("TOP-K: ${benchmarkSettings.topK}", color = Color(0xFFFFAB91), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                            Text("THOUGHT: ${benchmarkSettings.thoughtTier}", color = Color(0xFFB0BEC5), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }


                var sortColumnId by remember { mutableStateOf<String?>(null) }
                var sortAscending by remember { mutableStateOf(true) }
                val sortColumn = columns.firstOrNull { it.id == sortColumnId }
                val rows = if (sortColumn == null) results else sortMatrixRows(results, sortAscending, sortColumn.sortValue)

                val horizontalScrollState = androidx.compose.foundation.rememberScrollState()
                val verticalScrollState = androidx.compose.foundation.rememberScrollState()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(verticalScrollState),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(modifier = Modifier.fillMaxWidth().horizontalScroll(horizontalScrollState)) {
                        Column(
                            modifier = Modifier.width(IntrinsicSize.Max).padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // Table Header (tap to sort)
                            Row(
                                modifier = Modifier
                                    .background(Color(0xFF222226), RoundedCornerShape(4.dp))
                                    .padding(vertical = 6.dp, horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                columns.forEach { col ->
                                    val isSorted = col.id == sortColumnId
                                    val arrow = if (!isSorted) "" else if (sortAscending) " \u25B2" else " \u25BC"
                                    Text(
                                        text = col.title + arrow,
                                        color = col.color,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Clip,
                                        modifier = Modifier
                                            .width(col.width)
                                            .clickable {
                                                if (isSorted) {
                                                    sortAscending = !sortAscending
                                                } else {
                                                    sortColumnId = col.id
                                                    sortAscending = !col.numeric || col.lowerIsBetter
                                                }
                                            },
                                    )
                                }
                            }

                            rows.forEach { res ->
                                Row(
                                    modifier = Modifier.padding(vertical = 6.dp, horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    columns.forEach { col ->
                                        Text(
                                            text = col.text(res),
                                            color = col.cellColor(res),
                                            fontSize = if (col.id == "format") 10.sp else 11.sp,
                                            fontWeight = if (col.bold(res)) FontWeight.Bold else FontWeight.Normal,
                                            fontFamily = if (col.monospace) FontFamily.Monospace else FontFamily.Default,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.width(col.width),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    org.bindx.runtime.common.ui.InfoTextLink(
                        label = "About results",
                        title = "About results",
                        infoText = BenchmarkAboutResults.text(columns.map { it.id }.toSet(), results.map { it.task }.toSet()),
                    )
                }
            }
        }
        if (thermalBeside) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF141418),
                border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) {
                BenchmarkThermalGraphPanel(thermalPoints, thermalStartingTemp, Modifier.fillMaxSize().padding(10.dp))
            }
        }
    }
}

internal fun generateMarkdownSummary(
    results: List<BenchmarkCandidateResult>,
    prompts: List<String>,
    showEval: Boolean,
    imageNames: List<String> = emptyList(),
    hiddenColumns: Set<String> = emptySet(),
): String {
    val sb = StringBuilder()
    sb.appendLine("### BindX Serial Multi-Model Benchmark Report")
    if (imageNames.isNotEmpty()) sb.appendLine("**Test Images (every turn):** ${imageNames.joinToString(", ")}")
    prompts.forEachIndexed { idx, p ->
        sb.appendLine("**Turn ${idx + 1} Prompt:** \"$p\"")
    }
    sb.appendLine()
    val maxTurnCount = prompts.size.coerceAtLeast(results.maxOfOrNull { it.turns.size } ?: 1)
    val hasEval = showEval && results.any { r -> r.turns.any { it.evalPassed != null } }
    val hasReasoning = results.any { it.totalThoughtTokens > 0 }
    // Same visible columns as the on-screen matrix, so Copy MD always matches what is shown.
    val columns = BenchmarkMatrixColumns.visible(matrixColumnsFor(results, maxTurnCount, hasReasoning, hasEval), hiddenColumns)
    sb.appendLine("| " + columns.joinToString(" | ") { it.title } + " |")
    sb.appendLine("| " + columns.joinToString(" | ") { ":---:" } + " |")
    results.forEach { r ->
        sb.appendLine("| " + columns.joinToString(" | ") { it.text(r) } + " |")
    }
    if (columns.any { it.id == "rtf" }) {
        sb.appendLine()
        sb.appendLine("_${BenchmarkSpeech.RTF_NOTE}_")
    }
    return sb.toString()
}

/** Compact outlined button for the results row: shares the width equally and never wraps its label. */
@Composable
private fun BenchmarkRunRowButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    color: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        border = BorderStroke(1.dp, if (enabled) color else color.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
        modifier = modifier,
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(13.dp))
        Spacer(modifier = Modifier.width(3.dp))
        Text(
            label,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
