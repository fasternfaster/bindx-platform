package org.bindx.runtime.service

import org.bindx.core.InferenceStats

/**
 * What the daemon forwards for one Web API text turn.
 * Server timings replace the wall-clock read and generation. TTFT stays the daemon's first-token
 * time. Inspector stores the server generation as the row duration.
 */
internal data class WebApiReportedTurn(
    val promptTokens: Int,
    val completionTokens: Int,
    val loadMs: Long,
    val prefillMs: Long,
    val generationMs: Long,
    val apiTimings: Boolean,
    val auditDurationMs: Long,
)

internal fun webApiReportedTurn(
    bridge: InferenceStats?,
    promptTokens: Int,
    completionTokens: Int,
    daemonDurationMs: Long,
    daemonTtftMs: Long,
): WebApiReportedTurn {
    val timed = bridge?.apiTimings == true
    val generationMs = if (timed) {
        bridge.generationMs.coerceAtLeast(0L)
    } else {
        bridge?.generationMs?.takeIf { it > 0L } ?: (daemonDurationMs - daemonTtftMs).coerceAtLeast(0L)
    }
    val prefillMs = if (timed) bridge.prefillMs.coerceAtLeast(0L) else 0L
    val loadMs = 0L
    return WebApiReportedTurn(
        promptTokens = if (timed) bridge.promptTokens.coerceAtLeast(0) else promptTokens,
        completionTokens = if (timed) bridge.completionTokens.coerceAtLeast(0) else completionTokens,
        loadMs = loadMs,
        prefillMs = prefillMs,
        generationMs = generationMs,
        apiTimings = timed,
        auditDurationMs = if (timed) generationMs else daemonDurationMs,
    )
}
