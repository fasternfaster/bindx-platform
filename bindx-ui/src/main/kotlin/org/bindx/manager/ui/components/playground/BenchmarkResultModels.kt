package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip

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
