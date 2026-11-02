package org.bindx.manager.ui.components.playground

import org.bindx.manager.ui.model.PlaygroundModel

/** Converts benchmark results to/from their saved form and resolves saved candidate keys ("model", "model::voice", either + "|accel=GPU"). */
object BenchmarkResultCodec {
    private const val VOICE_SEP = "::"

    fun parseKey(key: String): Pair<String, String?> {
        val at = key.indexOf(VOICE_SEP)
        return if (at < 0) key to null else key.substring(0, at) to key.substring(at + VOICE_SEP.length).ifBlank { null }
    }

    fun resolveCandidate(
        key: String,
        availableModels: List<PlaygroundModel>,
        saved: SavedCandidateResultData?,
        task: BenchmarkTask? = null,
        /** Every key in the same saved benchmark: a migrated AUTO entry never takes another entry's key. */
        taken: Set<String> = emptySet(),
    ): BenchmarkCandidate {
        val c = resolveRaw(key, availableModels, saved)
        val t = task ?: saved?.task?.let(BenchmarkTask::fromName) ?: return c
        return BenchmarkAcceleration.migrate(c, t, saved?.turns?.map { it.backend }.orEmpty(), taken)
    }

    /** All entry keys of [cfg] (run list and saved results). */
    fun keysOf(cfg: SavedBenchmarkConfig?): Set<String> = cfg?.let { (it.candidateKeys + it.savedResults.map { r -> r.candidateKey }).toSet() }.orEmpty()

    private fun resolveRaw(
        key: String,
        availableModels: List<PlaygroundModel>,
        saved: SavedCandidateResultData?,
    ): BenchmarkCandidate {
        val (baseKey, accel) = BenchmarkAcceleration.splitKey(key)
        val (modelId, voice) = parseKey(baseKey)
        val available = availableModels.firstOrNull { it.id == modelId }
        if (available != null) return BenchmarkCandidate(available, voice, isModelAvailable = true, acceleration = accel)
        val label = saved?.displayLabel
            ?.let { l -> if (accel != null) l.removeSuffix(" \u00B7 $accel") else l }
            ?.let { l -> if (voice != null) l.removeSuffix(" ($voice)") else l } ?: modelId
        return BenchmarkCandidate(
            model = PlaygroundModel(
                id = modelId,
                displayName = label,
                format = saved?.modelFormat ?: "",
                modality = saved?.modality ?: "",
            ),
            voiceId = voice,
            isModelAvailable = false,
            acceleration = accel,
        )
    }

    fun toSaved(t: TurnResult) = SavedTurnResultData(
        prompt = t.prompt,
        expectedAnswer = t.expectedAnswer,
        response = t.response,
        thinkingText = t.thinkingText,
        ttftMs = t.ttftMs,
        tokPerSec = t.tokPerSec,
        promptTokens = t.promptTokens,
        prefillMs = t.prefillMs,
        prefillTokPerSec = t.prefillTokPerSec,
        tokens = t.tokens,
        thoughtTokens = t.thoughtTokens,
        durationMs = t.durationMs,
        evalPassed = t.evalPassed,
        audioDurationMs = t.audioDurationMs,
        realTimeFactor = t.realTimeFactor,
        audioPath = t.audioPath,
        wordErrorRate = t.wordErrorRate,
        peakRssKb = t.peakRssKb,
        backend = t.backend,
        error = t.error,
        maxThermalStatus = t.maxThermalStatus,
        minThermalHeadroom = t.minThermalHeadroom,
        tpsDropRatio = t.tpsDropRatio,
        peakTokPerSec = t.peakTokPerSec,
        generationMs = t.generationMs,
    )

    fun toTurn(t: SavedTurnResultData) = TurnResult(
        prompt = t.prompt,
        expectedAnswer = t.expectedAnswer,
        response = t.response,
        thinkingText = t.thinkingText,
        ttftMs = t.ttftMs,
        tokPerSec = t.tokPerSec,
        promptTokens = t.promptTokens,
        prefillMs = t.prefillMs,
        prefillTokPerSec = t.prefillTokPerSec,
        tokens = t.tokens,
        thoughtTokens = t.thoughtTokens,
        durationMs = t.durationMs,
        evalPassed = t.evalPassed,
        audioDurationMs = t.audioDurationMs,
        // Saves from before generation-only RTF hold an end-to-end value; without generationMs it is not reused.
        realTimeFactor = if (t.generationMs > 0L) t.realTimeFactor else 0.0,
        audioPath = t.audioPath,
        wordErrorRate = t.wordErrorRate,
        peakRssKb = t.peakRssKb,
        backend = t.backend,
        error = t.error,
        maxThermalStatus = t.maxThermalStatus,
        minThermalHeadroom = t.minThermalHeadroom,
        tpsDropRatio = t.tpsDropRatio,
        peakTokPerSec = t.peakTokPerSec,
        generationMs = t.generationMs,
    )

    fun toSaved(candidate: BenchmarkCandidate, r: BenchmarkCandidateResult?, task: BenchmarkTask = r?.task ?: BenchmarkTask.TEXT) = SavedCandidateResultData(
        candidateKey = candidate.uniqueKey,
        displayLabel = candidate.displayLabel,
        modelFormat = candidate.model.format,
        modality = candidate.model.modality,
        task = (r?.task ?: task).name,
        turns = r?.turns?.map(::toSaved) ?: emptyList(),
        totalTokens = r?.totalTokens ?: 0,
        totalDurationMs = r?.totalDurationMs ?: 0L,
        startTempCelsius = r?.startTempCelsius ?: 0.0f,
        endTempCelsius = r?.endTempCelsius ?: 0.0f,
        isFinished = r?.isFinished ?: false,
        errorMessage = r?.errorMessage,
        skippedReason = r?.skippedReason,
    )

    fun toResult(candidate: BenchmarkCandidate, s: SavedCandidateResultData) = BenchmarkCandidateResult(
        candidate = candidate,
        task = BenchmarkTask.fromName(s.task),
        turns = s.turns.map(::toTurn),
        totalTokens = s.totalTokens,
        totalThoughtTokens = s.turns.sumOf { it.thoughtTokens },
        totalDurationMs = s.totalDurationMs,
        startTempCelsius = s.startTempCelsius,
        endTempCelsius = s.endTempCelsius,
        isFinished = s.isFinished,
        errorMessage = s.errorMessage,
        skippedReason = s.skippedReason,
    )
}
