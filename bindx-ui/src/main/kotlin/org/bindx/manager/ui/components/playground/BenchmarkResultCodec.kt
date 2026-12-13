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
        val (withoutTune, tuning) = BenchmarkTuningSweep.splitKey(key)
        val (baseKey, accel) = BenchmarkAcceleration.splitKey(withoutTune)
        val (modelId, voice) = parseKey(baseKey)
        val available = availableModels.firstOrNull { it.id == modelId }
        if (available != null) {
            return BenchmarkCandidate(
                model = available,
                voiceId = voice,
                isModelAvailable = true,
                acceleration = accel,
                tuning = tuning,
            )
        }
        val tuneSuffix = tuning?.takeUnless { it.isDefault }?.let { " \u00B7 ${it.shortLabel()}" }.orEmpty()
        val label = saved?.displayLabel
            ?.let { l -> if (tuneSuffix.isNotEmpty()) l.removeSuffix(tuneSuffix) else l }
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
            tuning = tuning,
        )
    }

    /** The live turn is the saved turn. Saving does not drop a reported RTF. */
    fun toSaved(t: TurnResult): TurnResult = t

    /**
     * Live view of a saved turn. Saves from before generation-only RTF hold an end-to-end value;
     * without generationMs it is not reused. The saved object keeps that value so a rewrite of the file still has it.
     */
    fun toTurn(t: TurnResult): TurnResult {
        val rtf = if (t.generationMs > 0L) t.realTimeFactor else 0.0
        return if (rtf == t.realTimeFactor) t else t.copy(realTimeFactor = rtf)
    }

    fun toSaved(candidate: BenchmarkCandidate, r: BenchmarkCandidateResult?, task: BenchmarkTask = r?.task ?: BenchmarkTask.TEXT) = SavedCandidateResultData(
        candidateKey = candidate.uniqueKey,
        displayLabel = candidate.displayLabel,
        modelFormat = candidate.model.format,
        modality = candidate.model.modality,
        task = (r?.task ?: task).name,
        turns = r?.turns?.toList() ?: emptyList(),
        totalTokens = r?.totalTokens ?: 0,
        totalDurationMs = r?.totalDurationMs ?: 0L,
        startTempCelsius = r?.startTempCelsius ?: 0.0f,
        endTempCelsius = r?.endTempCelsius ?: 0.0f,
        isFinished = r?.isFinished ?: false,
        errorMessage = r?.errorMessage,
        skippedReason = r?.skippedReason,
        thermalPoints = r?.thermalPoints ?: emptyList(),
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
        thermalPoints = s.thermalPoints,
    )
}
