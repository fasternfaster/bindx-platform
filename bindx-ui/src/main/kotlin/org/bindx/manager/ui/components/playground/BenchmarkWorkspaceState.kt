package org.bindx.manager.ui.components.playground

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.manager.ui.components.ParkingModality
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.attachment.ImageAttachmentHelper
import org.bindx.runtime.common.attachment.ImageAttachmentPicker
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
    internal var pickBenchmarkDocument: () -> Unit = {}
    internal var pickBenchmarkVideo: () -> Unit = {}
    internal var pickAudioClip: () -> Unit = {}
    internal var previewBitmap by mutableStateOf<android.graphics.Bitmap?>(null)
    internal var previewTitle by mutableStateOf("")
    internal var previewSpecs by mutableStateOf("")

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

    /** Null opens the recent suite (every model and the cooldown). A candidate key opens that model's run only. */
    internal var thermalGraphModelKey by mutableStateOf<String?>(null)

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
    internal var thermalPoints by mutableStateOf(initialConfig?.recentThermal ?: emptyList())
    internal var suiteStartingTemp by mutableFloatStateOf(
        initialConfig?.recentThermalBaseline?.takeIf { it > 0f }
            ?: initialConfig?.recentThermal?.firstOrNull()?.tempCelsius
            ?: 0f,
    )
    internal var pendingRemoval by mutableStateOf<BenchmarkEntries.Removal?>(null)
    internal var pendingDeleteConfig by mutableStateOf<SavedBenchmarkConfig?>(null)

    /** Another benchmark the user picked while this one still has unsaved results or a running suite. */
    internal var pendingOpen by mutableStateOf<SavedBenchmarkConfig?>(null)

    /** Bumped when a suite is abandoned so its late updates cannot land on the benchmark opened next. */
    internal var runEpoch by mutableIntStateOf(0)
}

internal fun BenchmarkWorkspaceState.currentConfig(
    currentResults: Map<String, BenchmarkCandidateResult>,
): SavedBenchmarkConfig {
    val resultsList = selectedCandidates.map { candidate ->
        BenchmarkResultCodec.toSaved(candidate, currentResults[candidate.uniqueKey], benchmarkTask)
    }
    return SavedBenchmarkConfig(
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
        recentThermal = thermalPoints,
        recentThermalBaseline = suiteStartingTemp,
    )
}

internal fun BenchmarkWorkspaceState.clearSuiteThermal() {
    thermalPoints = emptyList()
    suiteStartingTemp = 0f
}

internal fun BenchmarkWorkspaceState.restoreSuiteThermal(config: SavedBenchmarkConfig) {
    thermalPoints = config.recentThermal
    suiteStartingTemp = config.recentThermalBaseline.takeIf { it > 0f }
        ?: config.recentThermal.firstOrNull()?.tempCelsius
        ?: 0f
}

internal fun BenchmarkWorkspaceState.onImagesPicked(uris: List<Uri>) {
    if (uris.isEmpty()) return
    if (benchmarkImages.any { it.isVideo }) {
        Toast.makeText(context, "Remove the video before adding images.", Toast.LENGTH_LONG).show()
        return
    }
    val plan = ImageAttachmentPicker.plan(uris, benchmarkImages.size)
    coroutineScope.launch {
        val staged = withContext(Dispatchers.IO) {
            plan.accepted.map { uri ->
                val meta = ImageAttachmentHelper.stagePickedImage(context, context.filesDir, uri)
                BenchmarkImage(meta.name, meta.uriString, BenchmarkImage.KIND_IMAGE)
            }
        }
        guardedEdit { benchmarkImages = benchmarkImages + staged }
        plan.message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }
}

internal fun BenchmarkWorkspaceState.onDocumentPicked(uri: Uri) {
    if (!ImageAttachmentHelper.canAddAttachment(benchmarkImages.size)) {
        Toast.makeText(context, ImageAttachmentPicker.limitMessage(), Toast.LENGTH_LONG).show()
        return
    }
    coroutineScope.launch {
        try {
            val doc = withContext(Dispatchers.IO) { readDocument(uri) }
            guardedEdit { benchmarkImages = benchmarkImages + doc }
        } catch (e: Exception) {
            Toast.makeText(context, e.message ?: "Could not read file", Toast.LENGTH_LONG).show()
        }
    }
}

internal fun BenchmarkWorkspaceState.onVideoPicked(uri: Uri) {
    when {
        benchmarkImages.any { it.isImage } -> {
            Toast.makeText(context, "Remove the images before adding a video.", Toast.LENGTH_LONG).show()
            return
        }

        benchmarkImages.any { it.isVideo } -> {
            Toast.makeText(context, "A benchmark carries one video.", Toast.LENGTH_LONG).show()
            return
        }

        !ImageAttachmentHelper.canAddAttachment(benchmarkImages.size) -> {
            Toast.makeText(context, ImageAttachmentPicker.limitMessage(), Toast.LENGTH_LONG).show()
            return
        }
    }
    coroutineScope.launch {
        try {
            val staged = withContext(Dispatchers.IO) {
                val probed = PlaygroundVideo.probe(context, uri)
                val copied = copyIntoAttachments(context, uri, probed.name, "mp4")
                BenchmarkImage(probed.name, copied, BenchmarkImage.KIND_VIDEO)
            }
            guardedEdit { benchmarkImages = benchmarkImages + staged }
        } catch (e: Exception) {
            Toast.makeText(context, e.message ?: "Could not read the video.", Toast.LENGTH_LONG).show()
        }
    }
}

private fun BenchmarkWorkspaceState.readDocument(uri: Uri): BenchmarkImage {
    var fileName = "document.txt"
    context.contentResolver?.query(uri, null, null, null, null)?.use { cursor ->
        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (cursor.moveToFirst() && nameIdx >= 0) fileName = cursor.getString(nameIdx) ?: fileName
    }
    val head = context.contentResolver?.openInputStream(uri)?.use { stream ->
        val buffer = ByteArray(BenchmarkVisionInputs.MAX_DOCUMENT_BYTES)
        var filled = 0
        while (filled < buffer.size) {
            val n = stream.read(buffer, filled, buffer.size - filled)
            if (n < 0) break
            filled += n
        }
        buffer.copyOf(filled)
    } ?: ByteArray(0)
    return BenchmarkVisionInputs.documentFromBytes(fileName, head)
}

/** Copies a picked file into app storage. Skips the image EXIF rewrite, which would damage a video. */
internal fun copyIntoAttachments(context: Context, uri: Uri, name: String, fallbackExt: String): String {
    val dir = File(context.filesDir, "attachments").apply { mkdirs() }
    val rawExt = name.substringAfterLast('.', "")
    val ext = rawExt.takeIf { it.isNotBlank() && it.length <= 5 && '/' !in it && ' ' !in it } ?: fallbackExt
    val dest = File(dir, "att_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.$ext")
    val copied = context.contentResolver?.openInputStream(uri)?.use { input ->
        dest.outputStream().use { input.copyTo(it) }
        dest.length()
    } ?: 0L
    if (copied <= 0L) {
        dest.delete()
        error("Could not copy $name")
    }
    return "file://${dest.absolutePath}"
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
    val config = currentConfig(currentResults)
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

/** Stops a suite so its callbacks cannot write into the benchmark opened next. */
internal fun BenchmarkWorkspaceState.leaveRunningSuite() {
    if (!isBenchmarkRunning) return
    runEpoch++
    cancelRequested = true
    isBenchmarkRunning = false
    runQueueKeys = emptyList()
    currentRunningCandidateIndex = -1
    cooldownStatusText = null
    isCoolingDown = false
    currentExecutionStatus = ModelChromeStatus.IDLE
    currentActiveModality = null
}

/**
 * Opens [config] immediately when this benchmark's results are already stored.
 * Otherwise asks to save or discard them first.
 */
internal fun BenchmarkWorkspaceState.requestOpen(config: SavedBenchmarkConfig) {
    if (BenchmarkTaskScope.isSlot(config, currentBenchmarkName, benchmarkTask)) return
    val stored = BenchmarkTaskScope.find(savedBenchmarks, currentBenchmarkName, benchmarkTask)
        ?.takeUnless { BenchmarkTaskScope.isPreset(it, SAMPLE_BENCHMARKS) }
    if (BenchmarkSwitch.needsOffer(isBenchmarkRunning, currentConfig(results), stored)) {
        pendingOpen = config
    } else {
        applyConfig(config)
    }
}

internal fun BenchmarkWorkspaceState.confirmOpen(save: Boolean) {
    val target = pendingOpen ?: return
    pendingOpen = null
    leaveRunningSuite()
    if (save) autoSaveResults(results, evenWithoutResults = true)
    applyConfig(target)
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
    restoreSuiteThermal(config)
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
            clearSuiteThermal()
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
        clearSuiteThermal()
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
