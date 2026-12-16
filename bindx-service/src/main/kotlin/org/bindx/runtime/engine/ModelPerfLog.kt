package org.bindx.runtime.engine

import android.util.Log
import org.bindx.runtime.common.stats.TurnMetrics
import org.bindx.runtime.data.db.InferenceAuditLog
import org.json.JSONObject

/**
 * Structured model performance logging (load duration + TTFT).
 *
 * Semantics (Lev / INSP-04):
 * - loadDurationMs: cold/warm model load only; shown separately in UI when > 0.
 * - ttftMs: generation-relative — first token after generate starts (excludes load).
 * - genDurationMs: generate-start → complete (excludes load). tok/s = tokens / gen.
 *
 * Logcat-only for now. Future: persist samples in Room for Inspector time-series
 * graphs (`INSP-04`, `ENG-13`, `INSP-02.1`). Do not build full graphs yet.
 *
 * TODO(Room time-series): add `ModelPerfSample` entity
 *   { id, modelId, modality, coldLoad, loadDurationMs, ttftMs, genDurationMs, timestamp, requestId }
 *   and surface load/TTFT charts in Inspector Level 3 / Manager benchmark harness.
 */
object ModelPerfLog {
    const val TAG = "BindXPerf"

    data class Sample(
        val modelId: String,
        val modality: String,
        val coldLoad: Boolean,
        val loadDurationMs: Long,
        val ttftMs: Long,
        val genDurationMs: Long = 0L,
        val requestId: String = "",
        val timestampMs: Long = System.currentTimeMillis(),
    )

    fun logLoad(
        modelId: String,
        modality: String,
        loadDurationMs: Long,
        coldLoad: Boolean,
        requestId: String = "",
    ) {
        Log.i(
            TAG,
            "PERF model_load modelId=$modelId modality=$modality coldLoad=$coldLoad " +
                "load_ms=$loadDurationMs requestId=$requestId",
        )
    }

    fun logTtft(
        modelId: String,
        modality: String,
        ttftMs: Long,
        loadDurationMs: Long,
        coldLoad: Boolean,
        requestId: String = "",
    ) {
        Log.i(
            TAG,
            "PERF ttft modelId=$modelId modality=$modality coldLoad=$coldLoad " +
                "ttft_ms=$ttftMs load_ms=$loadDurationMs requestId=$requestId",
        )
    }

    /** Combined one-liner when both are known (end of turn). Ready for Room insert later. */
    fun logSample(sample: Sample) {
        Log.i(
            TAG,
            "PERF sample modelId=${sample.modelId} modality=${sample.modality} " +
                "coldLoad=${sample.coldLoad} load_ms=${sample.loadDurationMs} " +
                "ttft_ms=${sample.ttftMs} gen_ms=${sample.genDurationMs} " +
                "requestId=${sample.requestId} ts=${sample.timestampMs}",
        )
        // TODO(Room time-series): inferencePerfDao().insert(sample) once ModelPerfSample lands.
    }

    /** JSON bag for InferenceAuditLog.appliedParamsJson (Inspector can show Load/Read/Gen separately). */
    fun appliedParamsJson(
        loadDurationMs: Long,
        ttftMs: Long,
        genDurationMs: Long,
        coldLoad: Boolean,
        splicedBytes: Long = 0L,
        finishReason: String? = null,
        thoughtTier: String? = null,
        thoughtBudget: Int? = null,
        thoughtAppOverride: Boolean = false,
        apiTimings: Boolean = false,
        prefillMs: Long = 0L,
        decodeMs: Long = 0L,
        contextTokens: Int = 0,
        contextCapacity: Int = 0,
        imageCount: Int = 0,
        imageTokens: Int = 0,
        imagePreprocessMs: Long = 0L,
        imageEncodeMs: Long = 0L,
        audioCount: Int = 0,
        audioMs: Long = 0L,
        audioTokens: Int = 0,
        audioEncodeMs: Long = 0L,
        peakRssMb: Long = 0L,
    ): String = "{" +
        "\"loadDurationMs\":$loadDurationMs," +
        "\"ttftMs\":$ttftMs," +
        "\"genDurationMs\":$genDurationMs," +
        "\"coldLoad\":$coldLoad," +
        "\"splicedBytes\":$splicedBytes" +
        (if (prefillMs > 0L) ",\"prefillMs\":$prefillMs" else "") +
        (if (decodeMs > 0L) ",\"decodeMs\":$decodeMs" else "") +
        (if (contextTokens > 0) ",\"contextTokens\":$contextTokens" else "") +
        (if (contextCapacity > 0) ",\"contextCapacity\":$contextCapacity" else "") +
        (if (imageCount > 0) ",\"imageCount\":$imageCount" else "") +
        (if (imageTokens > 0) ",\"imageTokens\":$imageTokens" else "") +
        (if (imagePreprocessMs > 0L) ",\"imagePreprocessMs\":$imagePreprocessMs" else "") +
        (if (imageEncodeMs > 0L) ",\"imageEncodeMs\":$imageEncodeMs" else "") +
        (if (audioCount > 0) ",\"audioCount\":$audioCount" else "") +
        (if (audioMs > 0L) ",\"audioMs\":$audioMs" else "") +
        (if (audioTokens > 0) ",\"audioTokens\":$audioTokens" else "") +
        (if (audioEncodeMs > 0L) ",\"audioEncodeMs\":$audioEncodeMs" else "") +
        (if (peakRssMb > 0L) ",\"peakRssMb\":$peakRssMb" else "") +
        (if (apiTimings) ",\"apiTimings\":true" else "") +
        (finishReason?.let { ",\"finishReason\":\"$it\"" } ?: "") +
        (thoughtTier?.let { ",\"thoughtTier\":\"$it\"" } ?: "") +
        (thoughtBudget?.let { ",\"thoughtBudget\":$it" } ?: "") +
        (if (thoughtAppOverride) ",\"thoughtAppOverride\":true" else "") +
        "}"

    /**
     * Reconstructs [TurnMetrics] (same phase breakdown used by Spoke Chat and BindX Manager)
     * from an [InferenceAuditLog] row so Inspector computes Read and Gen tok/s separately.
     */
    fun parseTurnMetrics(log: InferenceAuditLog): TurnMetrics {
        val obj = try {
            log.appliedParamsJson?.let { JSONObject(it) }
        } catch (_: Exception) {
            null
        }
        val loadMs = obj?.optLong("loadDurationMs", 0L) ?: 0L
        val ttftMs = obj?.optLong("ttftMs", 0L) ?: 0L
        val apiTimings = obj?.optBoolean("apiTimings", false) == true
        val prefillMs = obj?.optLong("prefillMs", 0L) ?: 0L
        val storedDecodeMs = obj?.optLong("decodeMs", 0L) ?: 0L
        val totalMs = log.durationMs.coerceAtLeast(0L)

        // Separate Read (prefill) from Gen (decode).
        // Legacy rows without prefillMs/decodeMs fall back to (totalMs - ttftMs) when ttftMs < totalMs.
        val effectiveReadMs = when {
            prefillMs > 0L -> prefillMs
            !apiTimings && ttftMs > 0L && ttftMs < totalMs -> ttftMs
            else -> 0L
        }
        val effectiveGenMs = when {
            storedDecodeMs > 0L -> storedDecodeMs
            apiTimings -> (obj?.optLong("genDurationMs", 0L) ?: 0L).takeIf { it > 0L } ?: totalMs
            effectiveReadMs > 0L && totalMs > effectiveReadMs -> totalMs - effectiveReadMs
            else -> totalMs
        }

        return TurnMetrics(
            loadMs = loadMs,
            promptTokens = log.promptTokens,
            readMs = effectiveReadMs,
            enginePrefillMs = prefillMs,
            imageCount = obj?.optInt("imageCount", 0) ?: 0,
            imageTokens = obj?.optInt("imageTokens", 0) ?: 0,
            imagePreprocessMs = obj?.optLong("imagePreprocessMs", 0L) ?: 0L,
            imageEncodeMs = obj?.optLong("imageEncodeMs", 0L) ?: 0L,
            audioCount = obj?.optInt("audioCount", 0) ?: 0,
            audioMs = obj?.optLong("audioMs", 0L) ?: 0L,
            audioTokens = obj?.optInt("audioTokens", 0) ?: 0,
            audioEncodeMs = obj?.optLong("audioEncodeMs", 0L) ?: 0L,
            ttftMs = ttftMs,
            genTokens = log.completionTokens,
            genMs = effectiveGenMs,
            totalMs = totalMs,
            contextTokens = obj?.optInt("contextTokens", 0) ?: 0,
            contextCapacity = obj?.optInt("contextCapacity", 0) ?: 0,
            finishReason = obj?.optString("finishReason").orEmpty(),
            peakRssMb = obj?.optLong("peakRssMb", 0L) ?: 0L,
            apiTimings = apiTimings,
        )
    }
}
