package org.bindx.manager.ui.components.playground

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.manager.ui.components.ParkingModality
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.attachment.ImageAttachmentHelper
import org.bindx.runtime.common.attachment.ImageAttachmentPicker
import org.bindx.runtime.common.hardware.HardwareThermalMonitor
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus

// Benchmark workspace state (split from BenchmarkWorkspaceView.kt, Sprint 26).

internal const val DEFAULT_BENCHMARK_NAME = "Quick Benchmark"

internal class BenchmarkWorkspaceState(
    internal val context: Context,
    internal val coroutineScope: CoroutineScope,
    initialAvailableModels: List<PlaygroundModel>,
) {
    internal var availableModels: List<PlaygroundModel> = initialAvailableModels
    internal var bindxClient: BindXClient? = null
    internal var onNavigateBack: () -> Unit = {}
    internal var pickBenchmarkImage: () -> Unit = {}
    internal var pickAudioClip: () -> Unit = {}

    private val initialSavedBenchmarks = BenchmarkStorageManager.loadAllMergedBenchmarks(context)
    internal var savedBenchmarks by mutableStateOf(initialSavedBenchmarks)

    // Saved benchmarks that failed to load (e.g. an unknown run mode); shown once, never silently replaced.
    internal var loadErrors by mutableStateOf(BenchmarkStorageManager.loadErrors(context))

    private val lastActiveTask = BenchmarkStorageManager.getLastActiveTask(context)
    private val initialConfig = BenchmarkTaskScope.initial(
        initialSavedBenchmarks,
        BenchmarkStorageManager.getLastActiveBenchmarkName(context),
        lastActiveTask,
    )
    private val initialTask = initialConfig?.let(BenchmarkTaskScope::task) ?: lastActiveTask ?: BenchmarkTask.TEXT

    internal var selectedCandidates by mutableStateOf(
        run {
            val candidatesFromConfig = initialConfig?.let { cfg ->
                val matching = cfg.candidateKeys
                    .map { key ->
                        BenchmarkResultCodec.resolveCandidate(
                            key,
                            initialAvailableModels,
                            cfg.savedResults.firstOrNull { it.candidateKey == key },
                            BenchmarkTask.fromName(cfg.task),
                            BenchmarkResultCodec.keysOf(cfg),
                        )
                    }
                // Same as applyConfig: a saved slot reopens exactly its entries, not-installed ones included; presets keep the default.
                if (matching.isNotEmpty() || !BenchmarkTaskScope.isPreset(cfg, SAMPLE_BENCHMARKS)) matching.toSet() else null
            }
            candidatesFromConfig
                ?: if (initialTask == BenchmarkTask.TEXT) {
                    initialAvailableModels.take(1).map { BenchmarkAcceleration.newCandidate(it, initialTask) }.toSet()
                } else {
                    emptySet()
                }
        },
    )

    // Run Selected: entries the user unticked (new entries start ticked). Saved with the benchmark.
    internal var untickedKeys by mutableStateOf(initialConfig?.untickedKeys?.toSet() ?: emptySet())
    internal var benchmarkSettings by mutableStateOf(initialConfig?.settings ?: BenchmarkSettings())
    internal var isSettingsFullScreen by mutableStateOf(false)
    internal var showThermalDialog by mutableStateOf(false)

    internal var prompts by mutableStateOf(
        initialConfig?.prompts?.takeIf { it.isNotEmpty() } ?: BenchmarkTaskScope.freshPrompts(initialTask),
    )
    internal var expectedAnswers by mutableStateOf(
        initialConfig?.let { cfg ->
            if (cfg.expectedAnswers.isNotEmpty()) cfg.expectedAnswers else List(cfg.prompts.size.coerceAtLeast(1)) { "" }
        } ?: listOf(""),
    )
    internal var results by mutableStateOf(
        run {
            val initialResultsMap = mutableMapOf<String, BenchmarkCandidateResult>()
            initialConfig?.savedResults?.forEach { s ->
                val cand = BenchmarkResultCodec.resolveCandidate(
                    s.candidateKey,
                    initialAvailableModels,
                    s,
                    BenchmarkTask.fromName(initialConfig?.task),
                    BenchmarkResultCodec.keysOf(initialConfig),
                )
                initialResultsMap[cand.uniqueKey] = BenchmarkResultCodec.toResult(cand, s)
            }
            // Only the opened task's results: Text, TTS and STT never share a matrix.
            BenchmarkTaskScope.resultsFor(initialResultsMap, BenchmarkTask.fromName(initialConfig?.task))
        },
    )
    internal var pendingChange by mutableStateOf<(() -> Unit)?>(null)
    internal var benchmarkImages by mutableStateOf(initialConfig?.images ?: emptyList())
    internal var benchmarkClips by mutableStateOf(initialConfig?.clips ?: emptyList())
    internal var benchmarkTask by mutableStateOf(initialTask)
    internal var showExpectedAnswerInfoDialog by mutableStateOf(false)
    internal var expandedPromptIndex by mutableStateOf<Int?>(null)
    internal var currentBenchmarkName by mutableStateOf(initialConfig?.name ?: DEFAULT_BENCHMARK_NAME)
    internal var showSaveDialog by mutableStateOf(false)
    internal var newBenchmarkNameInput by mutableStateOf("")
    internal var showBenchmarkListMenu by mutableStateOf(false)
    internal var isResultsViewActive by mutableStateOf(false)
    internal var resultsInitialPageIndex by mutableIntStateOf(0)
    internal var isBenchmarkRunning by mutableStateOf(false)
    internal var currentRunningCandidateIndex by mutableIntStateOf(-1)
    internal var runQueueKeys by mutableStateOf<List<String>>(emptyList())
    internal var currentExecutionStatus by mutableStateOf<ModelChromeStatus?>(null)
    internal var currentActiveModality by mutableStateOf<ParkingModality?>(null)
    internal var cooldownStatusText by mutableStateOf<String?>(null)
    internal var isCoolingDown by mutableStateOf(false)
    internal var skipCooldownRequested by mutableStateOf(false)
    internal var cancelRequested by mutableStateOf(false)
    internal var thermalPoints by mutableStateOf(listOf<BenchmarkThermalPoint>())
    internal var suiteStartingTemp by mutableFloatStateOf(HardwareThermalMonitor.getBatteryTemperature(context))
    internal var pendingRemoval by mutableStateOf<BenchmarkEntries.Removal?>(null)
    internal var pendingDeleteConfig by mutableStateOf<SavedBenchmarkConfig?>(null)
}

internal fun BenchmarkWorkspaceState.onImagesPicked(uris: List<Uri>) {
    if (uris.isEmpty()) return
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

internal fun BenchmarkWorkspaceState.guardedEdit(apply: () -> Unit) {
    if (BenchmarkEntries.resultKeys(results).isNotEmpty()) pendingChange = apply else apply()
}

internal fun BenchmarkWorkspaceState.addClip(load: () -> BenchmarkClip) {
    coroutineScope.launch {
        try {
            val clip = withContext(Dispatchers.IO) { load() }
            guardedEdit { benchmarkClips = benchmarkClips + clip }
        } catch (e: Exception) {
            Toast.makeText(context, "Audio import failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}

internal fun BenchmarkWorkspaceState.autoSaveResults(currentResults: Map<String, BenchmarkCandidateResult>, evenWithoutResults: Boolean = false) {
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
internal fun BenchmarkWorkspaceState.removeEntries(entries: List<BenchmarkCandidate>) {
    val gone = entries.map { it.uniqueKey }.toSet()
    selectedCandidates = selectedCandidates.filterNot { it.uniqueKey in gone }.toSet()
    if (results.keys.any { it in gone }) {
        results = results - gone
        autoSaveResults(results, evenWithoutResults = true)
    }
}

/** Remove (X) and picker untoggle: confirm only when results would be deleted. */
internal fun BenchmarkWorkspaceState.requestRemoval(entries: List<BenchmarkCandidate>) {
    val removal = BenchmarkEntries.removal(entries, BenchmarkEntries.resultKeys(results))
    if (removal.needsConfirm) pendingRemoval = removal else removeEntries(entries)
}

/** Opens one saved (name, task) slot: its inputs, candidates and only its own results. */
internal fun BenchmarkWorkspaceState.applyConfig(config: SavedBenchmarkConfig) {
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
                key,
                availableModels,
                config.savedResults.firstOrNull { it.candidateKey == key },
                benchmarkTask,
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

internal fun BenchmarkWorkspaceState.deleteSaved(config: SavedBenchmarkConfig) {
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
internal fun BenchmarkWorkspaceState.switchTask(task: BenchmarkTask) {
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

@Composable
internal fun BenchmarkWorkspaceState.attachBenchmarkEffects(modalityRequirements: List<ModalityRequirement>) {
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
}
