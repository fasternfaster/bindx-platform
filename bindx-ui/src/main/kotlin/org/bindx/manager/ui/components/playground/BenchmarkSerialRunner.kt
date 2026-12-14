package org.bindx.manager.ui.components.playground

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.manager.ui.components.ParkingModality
import org.bindx.runtime.common.frame.ImageFrameLoader
import org.bindx.runtime.common.hardware.HardwareThermalMonitor
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus

/** Suite thermal sample interval. On-die sensors change faster than this; a read of ~45 zones costs ~1.5 ms. */
internal const val THERMAL_SAMPLE_MS = 250L

/**
 * Execution runner running Thermal gate -> Load -> Turn 1 -> Turn 2 -> Unload serially.
 */
internal suspend fun runSerialBenchmarkSuite(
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
    /** Called when this attempt's result is kept, so its thermal slice (no cooldown) can be stored on that result. */
    onCommitModelThermal: (String) -> Unit = {},
    onStatusChange: (Int, String?, ModelChromeStatus, ParkingModality) -> Unit,
    isCancelRequested: () -> Boolean,
    isSkipCooldownRequested: () -> Boolean = { false },
    onCooldownActive: (Boolean) -> Unit = {},
    previousResult: (BenchmarkCandidate) -> BenchmarkCandidateResult? = { null },
) {
    if (client == null) return

    // One seed for every image model in this suite. A positive setting is used as entered.
    val imageSeed = BenchmarkImageRun.suiteSeed(settings.imageSeed)

    // Thermal status is device-wide, so the Manager watches it for the whole suite; every sample carries it and is logged.
    // activeModelKey is set from a model's Start marker through its End marker. Cooldown samples stay untagged.
    lateinit var onRecordThermal: (BenchmarkThermalPoint) -> Unit
    val activeModelKey = java.util.concurrent.atomic.AtomicReference<String?>(null)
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
    fun tagRun(p: BenchmarkThermalPoint): BenchmarkThermalPoint {
        val status = p.thermalStatus ?: watcher.status
        val key = p.modelKey ?: activeModelKey.get()
        return if (status == p.thermalStatus && key == p.modelKey) p else p.copy(thermalStatus = status, modelKey = key)
    }
    onRecordThermal = { p ->
        val pt = tagRun(p)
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
                tagRun(
                    BenchmarkThermalPoint(
                        timestampMs = snap.timestampMs,
                        tempCelsius = snap.socTempCelsius,
                        batteryTempCelsius = snap.batteryTempCelsius,
                        thermalStatus = watcher.status,
                    ),
                ),
            )
            kotlinx.coroutines.delay(THERMAL_SAMPLE_MS)
        }
    }
    try {
        for ((index, candidate) in candidates.withIndex()) {
            activeModelKey.set(null)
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
                                ),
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
                        ),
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
                        ),
                    )
                    onCooldownActive(false)
                }
                if (outcome == BenchmarkCooldownPolicy.Outcome.CANCELLED) break
            }

            val startSnap = HardwareThermalMonitor.takeSnapshot(context)
            val startTemp = startSnap.socTempCelsius
            activeModelKey.set(candidate.uniqueKey)
            onRecordThermal(
                BenchmarkThermalPoint(
                    timestampMs = System.currentTimeMillis(),
                    tempCelsius = startSnap.socTempCelsius,
                    batteryTempCelsius = startSnap.batteryTempCelsius,
                    eventLabel = "$candidateNumber Start: ${candidate.model.displayName}",
                ),
            )

            // Kept so a Stop before this entry's first turn completes restores its earlier data.
            val prior = previousResult(candidate)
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
                        ttsBenchmarkRequest(candidate, "Hi.", settings.ttsMaxTokens)
                    } else if (task == BenchmarkTask.IMAGE) {
                        imageBenchmarkRequest(candidate, "Hi", settings, imageSeed)
                    } else if (task == BenchmarkTask.STT) {
                        sttBenchmarkRequest(candidate, readClipWav(clips.first()), settings.sttMaxTokens, settings.topK, settings.topP)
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
                    if (primeReq != null) {
                        try {
                            client.streamEvents(primeReq).collect {}
                        } catch (_: Throwable) {}
                    }
                    delay(150)
                }

                // Decode shared images, or the one video, once per candidate at this model's max edge.
                val pictures = images.filter { it.isImage }
                val videoItem = images.firstOrNull { it.isVideo }
                if (pictures.isNotEmpty() && videoItem != null) {
                    throw IllegalStateException("A turn carries a video clip or images, not both.")
                }
                val maxEdge = candidate.model.maxImageEdge.takeIf { it > 0 } ?: ImageFrameLoader.MAX_PATCH_EDGE
                val frames = if (pictures.isEmpty() || task != BenchmarkTask.TEXT) {
                    emptyList()
                } else {
                    withContext(Dispatchers.IO) {
                        pictures.map { img ->
                            try {
                                ImageFrameLoader.load(context, Uri.parse(img.uri), maxEdge)
                            } catch (e: IllegalArgumentException) {
                                throw IllegalStateException("Could not decode test image ${img.name}: ${e.message}", e)
                            }
                        }
                    }
                }
                val videoFrames = if (videoItem == null || task != BenchmarkTask.TEXT) {
                    emptyList()
                } else {
                    withContext(Dispatchers.IO) {
                        val staged = PlaygroundVideo.probe(context, Uri.parse(videoItem.uri))
                        PlaygroundVideo.decodeFrames(context, staged, maxEdge)
                    }
                }

                // Execute each prompt in queue
                for ((turnIdx, rawPrompt) in prompts.withIndex()) {
                    val promptText = when (task) {
                        BenchmarkTask.TTS -> ttsTextForBenchmark(context, candidate, rawPrompt, settings.ttsNorm)
                        BenchmarkTask.TEXT -> BenchmarkVisionInputs.withDocuments(rawPrompt, images)
                        BenchmarkTask.IMAGE -> rawPrompt.trim()
                        BenchmarkTask.STT -> rawPrompt
                    }
                    if (isCancelRequested()) break
                    val turnExpected = expectedAnswers.getOrNull(turnIdx) ?: ""
                    onStatusChange(index, "Generating Turn ${turnIdx + 1} with ${candidate.model.displayName}...", ModelChromeStatus.GENERATING, candidateModality)

                    if (task != BenchmarkTask.TEXT) {
                        result = result.copy(activeTurnStartTime = System.currentTimeMillis(), activeTurnFirstTokenTime = 0L)
                        onUpdateResult(result)
                        val speechThermal = watcher.beginTurn()
                        val turn = try {
                            if (task == BenchmarkTask.IMAGE) {
                                val imageTurn = runImageBenchmarkTurn(
                                    context,
                                    client,
                                    candidate,
                                    promptText,
                                    settings,
                                    imageSeed,
                                    isCancelRequested,
                                ) { startMs, firstMs, status, previewPath ->
                                    result = result.copy(
                                        activeTurnStartTime = startMs,
                                        activeTurnFirstTokenTime = firstMs,
                                        currentStreamingResponse = status,
                                        livePreviewPath = previewPath ?: result.livePreviewPath,
                                    )
                                    onUpdateResult(result)
                                }
                                if (imageTurn == null) {
                                    watcher.endTurn(speechThermal)
                                    break
                                }
                                imageTurn
                            } else if (task == BenchmarkTask.TTS && PlatformTts.isPlatform(candidate.model.id)) {
                                // OS engine, run here in the Manager; opened once per suite, fails clearly if init fails.
                                val engine = platformTts ?: PlatformTts.open(context).also { platformTts = it }
                                runPlatformTtsBenchmarkTurn(context, engine, candidate, promptText)
                            } else if (task == BenchmarkTask.TTS) {
                                runTtsBenchmarkTurn(context, client, candidate, promptText, maxTokens = settings.ttsMaxTokens) { startMs, firstMs ->
                                    result = result.copy(activeTurnStartTime = startMs, activeTurnFirstTokenTime = firstMs)
                                    onUpdateResult(result)
                                }
                            } else if (candidate.model.id == BenchmarkSttInputs.PLATFORM_STT_ID) {
                                // OS recognizer, run here in the Manager on the clip's PCM (API 33 audio-source pipe, no mic).
                                runPlatformSttBenchmarkTurn(context, clips[turnIdx])
                            } else {
                                runSttBenchmarkTurn(client, candidate, clips[turnIdx], maxTokens = settings.sttMaxTokens, topK = settings.topK, topP = settings.topP) { startMs, firstMs, count, text ->
                                    result = result.copy(
                                        activeTurnStartTime = startMs,
                                        activeTurnFirstTokenTime = firstMs,
                                        activeTurnTokenCount = count,
                                        currentStreamingResponse = text,
                                    )
                                    onUpdateResult(result)
                                }
                            }
                        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Record the failed turn so its error shows on the results page and in the matrix.
                            val msg = e.message ?: "Execution failed"
                            watcher.endTurn(speechThermal)
                            completedTurns.add(
                                TurnResult(
                                    prompt = promptText,
                                    expectedAnswer = turnExpected,
                                    response = "",
                                    error = msg,
                                    maxThermalStatus = speechThermal.maxStatus,
                                    minThermalHeadroom = speechThermal.minHeadroom,
                                    maxThermalHeadroom = speechThermal.maxHeadroom,
                                ),
                            )
                            result = result.copy(
                                turns = completedTurns.toList(),
                                currentStreamingResponse = "",
                                activeTurnStartTime = 0L,
                                activeTurnFirstTokenTime = 0L,
                                activeTurnTokenCount = 0,
                                livePreviewPath = null,
                                errorMessage = result.errorMessage ?: msg,
                            )
                            onUpdateResult(result)
                            break
                        }
                        watcher.endTurn(speechThermal)
                        completedTurns.add(turn.copy(maxThermalStatus = speechThermal.maxStatus, minThermalHeadroom = speechThermal.minHeadroom, maxThermalHeadroom = speechThermal.maxHeadroom))
                        totalDuration += turn.durationMs
                        val snap = HardwareThermalMonitor.takeSnapshot(context)
                        onRecordThermal(
                            BenchmarkThermalPoint(
                                timestampMs = System.currentTimeMillis(),
                                tempCelsius = snap.socTempCelsius,
                                batteryTempCelsius = snap.batteryTempCelsius,
                                eventLabel = null,
                            ),
                        )
                        suiteTokens += turn.tokens
                        result = result.copy(
                            turns = completedTurns.toList(),
                            currentStreamingResponse = "",
                            activeTurnStartTime = 0L,
                            activeTurnFirstTokenTime = 0L,
                            activeTurnTokenCount = 0,
                            livePreviewPath = null,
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
                    val contextBeatsNs = ArrayList<Pair<Int, Long>>()
                    var firstTokenTime = 0L
                    var tokenCount = 0
                    var contextBaseline = -1
                    var contextGenerated = 0
                    var thinkingTokensMeasured = 0
                    val rawAccumulated = StringBuilder()
                    var promptTokensCount = 0
                    var prefillDurationMs = 0L
                    var prefillTps = 0.0
                    var peakRssKb = 0L
                    var backend = ""
                    var serverGenMs = -1L
                    var serverGenTokens = -1
                    var runtimeCompletionTokens = 0
                    var runtimeDurationMs = 0L
                    var runtimeTtftMs = 0L

                    val baseReq = InferenceRequest(
                        requestId = UUID.randomUUID().toString(),
                        prompt = promptText,
                        modality = BenchmarkVisionInputs.requestModality(candidate.model.modality, frames.isNotEmpty() || videoFrames.isNotEmpty()),
                        preferredModelId = candidate.model.id,
                        executionMode = ExecutionMode.INTERACTIVE,
                        textParams = TextGenerationParams(
                            temperature = settings.temperature,
                            maxTokens = settings.maxTokens,
                            thoughtTier = candidate.tuning?.thoughtTier ?: BenchmarkThought.wire(settings.thoughtTier),
                            topK = settings.topK,
                            topP = settings.topP,
                            contextLength = candidate.tuning?.contextLength,
                            threadCount = candidate.tuning?.threadCount,
                            moeCacheMib = candidate.tuning?.moeCacheMib,
                            tfFastMode = candidate.tuning?.tfFastMode,
                            tfExpBits = candidate.tuning?.tfExpBits,
                            tfMtpEnabled = candidate.tuning?.tfMtpEnabled,
                            tfPrefillChunk = candidate.tuning?.tfPrefillChunk,
                        ),
                        acceleration = candidate.acceleration,
                    )
                    // Client closes these shared-memory regions after the send.
                    val req = when {
                        videoFrames.isNotEmpty() -> FrameMemoryHelper.attachVideoFrames(baseReq, videoFrames)
                        frames.isNotEmpty() -> FrameMemoryHelper.attachFrames(baseReq, frames.map { it.toFrameInput() })
                        else -> baseReq
                    }

                    var turnError: String? = null
                    var turnComplete = false
                    client.streamEvents(req)
                        .map { it to System.nanoTime() }
                        .flowOn(Dispatchers.Default)
                        // Stop ends the stream mid-turn instead of waiting for the reply to finish.
                        .takeWhile { !isCancelRequested() }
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

                                is InferenceEvent.ContextTokens -> {
                                    if (event.contextTokens > 0) {
                                        if (tokenCount == 0) {
                                            contextBaseline = event.contextTokens
                                        } else {
                                            contextBeatsNs.add(event.contextTokens to atNs)
                                            if (contextBaseline < 0) {
                                                contextBaseline = (event.contextTokens - tokenCount).coerceAtLeast(0)
                                            }
                                            contextGenerated = (event.contextTokens - contextBaseline).coerceAtLeast(0)
                                            val liveTokens = org.bindx.runtime.common.stats.TokenCounts.liveRateTokens(tokenCount, contextGenerated)
                                            if (result.isStillThinking) {
                                                thinkingTokensMeasured = liveTokens
                                            }
                                            result = result.copy(
                                                activeTurnTokenCount = liveTokens,
                                            )
                                            onUpdateResult(result)
                                        }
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
                                    val liveTokens = org.bindx.runtime.common.stats.TokenCounts.liveRateTokens(tokenCount, contextGenerated)
                                    if (parsed.isStillThinking) {
                                        thinkingTokensMeasured = liveTokens
                                    }
                                    result = result.copy(
                                        currentStreamingResponse = parsed.answer,
                                        currentStreamingThinking = parsed.thinking,
                                        isStillThinking = parsed.isStillThinking,
                                        activeTurnStartTime = turnStartTime,
                                        activeTurnFirstTokenTime = firstTokenTime,
                                        activeTurnTokenCount = liveTokens,
                                    )
                                    onUpdateResult(result)
                                }

                                is InferenceEvent.Complete -> {
                                    turnComplete = true
                                    val stats = event.stats
                                    if (stats != null) {
                                        peakRssKb = stats.peakRssKb
                                        backend = stats.backend
                                        if (stats.apiTimings) {
                                            promptTokensCount = stats.promptTokens
                                            prefillDurationMs = stats.prefillMs
                                            serverGenMs = stats.generationMs
                                            serverGenTokens = stats.completionTokens
                                            prefillTps = if (prefillDurationMs > 0L && promptTokensCount > 0) {
                                                (promptTokensCount.toDouble() * 1000.0) / prefillDurationMs
                                            } else {
                                                0.0
                                            }
                                        } else {
                                            runtimeCompletionTokens = stats.completionTokens.takeIf { it > 0 }
                                                ?: event.completionTokens.takeIf { it > 0 }
                                                ?: 0
                                            runtimeDurationMs = stats.durationMs
                                            runtimeTtftMs = stats.ttftMs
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
                                    } else if (event.completionTokens > 0) {
                                        runtimeCompletionTokens = event.completionTokens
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
                    // A turn cut short by Stop has no real metrics: it is dropped, not recorded.
                    if (!turnComplete && turnError == null && isCancelRequested()) break
                    val turnEndTime = System.currentTimeMillis()
                    val turnDuration = turnEndTime - turnStartTime
                    val ttft = if (firstTokenTime > 0) firstTokenTime - turnStartTime else 0L
                    val reportedTokens = when {
                        serverGenTokens >= 0 -> serverGenTokens
                        runtimeCompletionTokens > 0 -> runtimeCompletionTokens
                        else -> tokenCount
                    }
                    val runtimeDecodeMs = if (runtimeDurationMs > 0L) {
                        org.bindx.runtime.common.stats.TurnPhases.decodeMs(runtimeDurationMs, runtimeTtftMs)
                    } else {
                        0L
                    }
                    val decodeDurationMs = when {
                        serverGenMs >= 0L -> serverGenMs
                        runtimeDecodeMs > 0L -> runtimeDecodeMs
                        firstTokenTime > 0L && turnEndTime > firstTokenTime -> turnEndTime - firstTokenTime
                        else -> (turnDuration - ttft).coerceAtLeast(0L)
                    }
                    val tps = if (serverGenMs >= 0L) {
                        val steps = (serverGenTokens - 1).coerceAtLeast(0)
                        if (serverGenMs > 0L && steps > 0) steps * 1000.0 / serverGenMs else 0.0
                    } else {
                        computeDecodeTokPerSec(reportedTokens, decodeDurationMs, turnDuration)
                    }
                    val peakTps = BenchmarkThrottle.peakContextSliceTps(contextBeatsNs)
                        ?: if (reportedTokens <= tokenCount) BenchmarkThrottle.peakSliceTps(tokenTimesNs) else null

                    // Fallback for prefill if engine did not report explicit prefill event
                    if (serverGenMs < 0 && prefillDurationMs == 0L && ttft > 0L) {
                        prefillDurationMs = ttft
                    }
                    if (prefillTps == 0.0 && prefillDurationMs > 0L && promptTokensCount > 0) {
                        prefillTps = (promptTokensCount.toDouble() * 1000.0) / prefillDurationMs
                    }

                    val finalParsed = parseThoughtTags(rawAccumulated.toString(), isStreaming = false)
                    val isEvalTurn = settings.enableAutomatedEval && turnExpected.isNotBlank()
                    val evalPassed = if (isEvalTurn && turnError == null) {
                        finalParsed.answer.contains(turnExpected.trim(), ignoreCase = true)
                    } else {
                        null
                    }

                    val thoughtTokensCount = if (finalParsed.thinking.isNullOrBlank()) {
                        0
                    } else {
                        thinkingTokensMeasured.coerceAtMost(reportedTokens)
                    }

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
                            tokens = reportedTokens,
                            thoughtTokens = thoughtTokensCount,
                            durationMs = turnDuration,
                            evalPassed = evalPassed,
                            peakRssKb = peakRssKb,
                            backend = backend,
                            error = turnError,
                            maxThermalStatus = turnThermal.maxStatus,
                            minThermalHeadroom = turnThermal.minHeadroom,
                            maxThermalHeadroom = turnThermal.maxHeadroom,
                            tpsDropRatio = BenchmarkThrottle.tpsDropRatio(tokenTimesNs),
                            peakTokPerSec = peakTps,
                            generationMs = decodeDurationMs,
                        ),
                    )

                    suiteTokens += reportedTokens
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
                    ),
                )
                activeModelKey.set(null)

                // Stopped before every turn ran: Partial (not finished). Nothing ran: the earlier data stays.
                val stopped = isCancelRequested() && result.errorMessage == null && completedTurns.size < prompts.size
                result = result.copy(
                    isRunning = false,
                    isFinished = !stopped,
                    endTempCelsius = endSnap.socTempCelsius,
                    currentStreamingResponse = "",
                    currentStreamingThinking = null,
                    isStillThinking = false,
                    activeTurnStartTime = 0L,
                    activeTurnFirstTokenTime = 0L,
                    activeTurnTokenCount = 0,
                    livePreviewPath = null,
                )
                val committed = if (stopped && completedTurns.isEmpty() && prior != null) prior else result
                onUpdateResult(committed)
                // A cancelled attempt that kept the previous result also keeps that result's thermal graph.
                if (committed !== prior) onCommitModelThermal(candidate.uniqueKey)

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

internal fun computeDecodeTokPerSec(
    tokenCount: Int,
    decodeDurationMs: Long,
    turnDurationMs: Long,
): Double = when {
    decodeDurationMs > 0L && tokenCount > 1 -> (tokenCount - 1).toDouble() * 1000.0 / decodeDurationMs
    decodeDurationMs > 0L && tokenCount == 1 -> 1000.0 / decodeDurationMs
    turnDurationMs > 0L && tokenCount > 0 -> tokenCount.toDouble() * 1000.0 / turnDurationMs
    else -> 0.0
}

internal fun sendUnloadBroadcast(context: Context) {
    try {
        val intent = Intent("org.bindx.runtime.action.UNLOAD_KEEP_WARM").apply {
            setPackage("org.bindx.runtime")
        }
        context.startService(intent)
    } catch (_: Throwable) {}
}
