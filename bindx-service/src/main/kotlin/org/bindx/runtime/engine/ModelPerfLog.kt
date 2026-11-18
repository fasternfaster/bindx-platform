package org.bindx.runtime.engine

import android.util.Log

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

    /** JSON bag for InferenceAuditLog.appliedParamsJson (Inspector can show Load separately). */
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
    ): String = "{" +
        "\"loadDurationMs\":$loadDurationMs," +
        "\"ttftMs\":$ttftMs," +
        "\"genDurationMs\":$genDurationMs," +
        "\"coldLoad\":$coldLoad," +
        "\"splicedBytes\":$splicedBytes" +
        (if (apiTimings) ",\"apiTimings\":true" else "") +
        (finishReason?.let { ",\"finishReason\":\"$it\"" } ?: "") +
        (thoughtTier?.let { ",\"thoughtTier\":\"$it\"" } ?: "") +
        (thoughtBudget?.let { ",\"thoughtBudget\":$it" } ?: "") +
        (if (thoughtAppOverride) ",\"thoughtAppOverride\":true" else "") +
        "}"
}
