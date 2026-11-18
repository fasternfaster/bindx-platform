package org.bindx.manager.cloud

import org.json.JSONObject

/**
 * llama.cpp `timings` on a chat completion. Read is the tokens evaluated this turn over `prompt_ms`.
 * Generation time is `predicted_ms`. The published generation rate leaves out the first token.
 */
internal object WebApiTimings {
    data class Sample(
        val promptTokens: Int,
        val promptMs: Long,
        val completionTokens: Int,
        val generationMs: Long,
    )

    /** Null when this event has no server timings. */
    fun sample(json: JSONObject): Sample? {
        val timings = json.optJSONObject("timings") ?: return null
        if (!timings.has("prompt_ms") && !timings.has("predicted_ms")) return null
        return Sample(
            promptTokens = timings.optInt("prompt_n", 0).coerceAtLeast(0),
            promptMs = millis(timings, "prompt_ms"),
            completionTokens = timings.optInt("predicted_n", 0).coerceAtLeast(0),
            generationMs = millis(timings, "predicted_ms"),
        )
    }

    private fun millis(timings: JSONObject, key: String): Long {
        if (!timings.has(key)) return 0L
        val value = timings.optDouble(key, 0.0)
        if (value.isNaN() || value <= 0.0) return 0L
        return java.lang.Math.round(value).coerceAtLeast(0L)
    }
}
