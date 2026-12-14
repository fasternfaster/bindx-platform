package org.bindx.manager.ui.components.playground

import org.json.JSONObject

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
    /** Image generation: saved PNG for the result card. */
    val imagePath: String? = null,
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
    /** Coolest PowerManager.getThermalHeadroom(0) in the turn. Kept so older saves still load. The line shows [maxThermalHeadroom]. */
    val minThermalHeadroom: Float? = null,
    /** Hottest getThermalHeadroom(0) in the turn. 0 is no pressure, 1.0 is the severe-throttling line. Null when not sampled. */
    val maxThermalHeadroom: Float? = null,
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

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("prompt", prompt)
        o.put("expectedAnswer", expectedAnswer)
        o.put("response", response)
        thinkingText?.let { o.put("thinkingText", it) }
        o.put("ttftMs", ttftMs)
        o.put("tokPerSec", tokPerSec)
        o.put("promptTokens", promptTokens)
        o.put("prefillMs", prefillMs)
        o.put("prefillTokPerSec", prefillTokPerSec)
        o.put("tokens", tokens)
        o.put("thoughtTokens", thoughtTokens)
        o.put("durationMs", durationMs)
        evalPassed?.let { o.put("evalPassed", it) }
        if (audioDurationMs > 0L) o.put("audioDurationMs", audioDurationMs)
        if (realTimeFactor > 0.0) o.put("realTimeFactor", realTimeFactor)
        audioPath?.let { o.put("audioPath", it) }
        imagePath?.let { o.put("imagePath", it) }
        wordErrorRate?.let { o.put("wordErrorRate", it) }
        if (peakRssKb > 0L) o.put("peakRssKb", peakRssKb)
        if (backend.isNotEmpty()) o.put("backend", backend)
        error?.let { o.put("error", it) }
        maxThermalStatus?.let { o.put("maxThermalStatus", it) }
        minThermalHeadroom?.takeIf { it.isFinite() }?.let { o.put("minThermalHeadroom", it.toDouble()) }
        maxThermalHeadroom?.takeIf { it.isFinite() }?.let { o.put("maxThermalHeadroom", it.toDouble()) }
        tpsDropRatio?.takeIf { it.isFinite() }?.let { o.put("tpsDropRatio", it) }
        peakTokPerSec?.takeIf { it.isFinite() }?.let { o.put("peakTokPerSec", it) }
        if (generationMs > 0L) o.put("generationMs", generationMs)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): TurnResult = TurnResult(
            prompt = o.optString("prompt", ""),
            expectedAnswer = o.optString("expectedAnswer", ""),
            response = o.optString("response", ""),
            thinkingText = if (o.has("thinkingText")) o.optString("thinkingText") else null,
            ttftMs = o.optLong("ttftMs", 0L),
            tokPerSec = o.optDouble("tokPerSec", 0.0),
            promptTokens = o.optInt("promptTokens", 0),
            prefillMs = o.optLong("prefillMs", 0L),
            prefillTokPerSec = o.optDouble("prefillTokPerSec", 0.0),
            tokens = o.optInt("tokens", 0),
            thoughtTokens = o.optInt("thoughtTokens", 0),
            durationMs = o.optLong("durationMs", 0L),
            evalPassed = if (o.has("evalPassed")) o.optBoolean("evalPassed") else null,
            audioDurationMs = o.optLong("audioDurationMs", 0L),
            realTimeFactor = o.optDouble("realTimeFactor", 0.0),
            audioPath = if (o.has("audioPath")) o.optString("audioPath") else null,
            imagePath = if (o.has("imagePath")) o.optString("imagePath") else null,
            wordErrorRate = if (o.has("wordErrorRate")) o.optDouble("wordErrorRate") else null,
            peakRssKb = o.optLong("peakRssKb", 0L),
            backend = o.optString("backend", ""),
            error = if (o.has("error")) o.optString("error") else null,
            // Absent in older saves: unknown, not "not throttled".
            maxThermalStatus = if (o.has("maxThermalStatus")) o.getInt("maxThermalStatus") else null,
            minThermalHeadroom = if (o.has("minThermalHeadroom")) o.getDouble("minThermalHeadroom").toFloat() else null,
            maxThermalHeadroom = if (o.has("maxThermalHeadroom")) o.getDouble("maxThermalHeadroom").toFloat() else null,
            tpsDropRatio = if (o.has("tpsDropRatio")) o.getDouble("tpsDropRatio") else null,
            peakTokPerSec = if (o.has("peakTokPerSec")) o.getDouble("peakTokPerSec") else null,
            generationMs = o.optLong("generationMs", 0L),
        )
    }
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
    /** This model's thermal samples, from its start marker through its end marker. Cooldown is not included. */
    val thermalPoints: List<BenchmarkThermalPoint> = emptyList(),
    /** Denoising preview while this turn is running. Not saved. Cleared when the turn finishes. */
    val livePreviewPath: String? = null,
) {
    val tempDeltaCelsius: Float get() = (endTempCelsius - startTempCelsius).coerceAtLeast(0.0f)
    val overallTokPerSec: Double
        get() {
            val decodeTurns = turns.filter { it.tokens > 0 && it.generationMs > 0L }
            if (decodeTurns.isNotEmpty()) {
                val totalDecodeMs = decodeTurns.sumOf { it.generationMs }
                val totalDecodeSteps = decodeTurns.sumOf { (it.tokens - 1).coerceAtLeast(1) }
                if (totalDecodeMs > 0L && totalDecodeSteps > 0) {
                    return totalDecodeSteps * 1000.0 / totalDecodeMs
                }
            }
            val measured = turns.map { it.tokPerSec }.filter { it > 0.0 }
            if (measured.isNotEmpty()) return measured.average()
            return if (totalDurationMs > 0 && totalTokens > 0) (totalTokens * 1000.0) / totalDurationMs else 0.0
        }
    val totalAudioMs: Long get() = turns.sumOf { it.audioDurationMs }

    /** Sum of generation time / sum of audio; 0 (n/a) when any audio turn did not report generation time. */
    val overallRealTimeFactor: Double
        get() {
            val audioTurns = turns.filter { it.audioDurationMs > 0 }
            if (audioTurns.isEmpty() || audioTurns.any { it.generationMs <= 0L }) return 0.0
            return BenchmarkSpeech.realTimeFactor(audioTurns.sumOf { it.generationMs }, audioTurns.sumOf { it.audioDurationMs })
        }
    val isSpeech: Boolean get() = task == BenchmarkTask.TTS || task == BenchmarkTask.STT
    val isImage: Boolean get() = task == BenchmarkTask.IMAGE
    val meanWordErrorRate: Double?
        get() = turns.mapNotNull { it.wordErrorRate }.takeIf { it.isNotEmpty() }?.average()

    /** Highest per-turn worker peak RSS, or null when no turn was measured. */
    val peakRssKb: Long?
        get() = turns.maxOfOrNull { it.peakRssKb }?.takeIf { it > 0L }
}
