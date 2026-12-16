package org.bindx.runtime.ui.inspector

import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.engine.ModelPerfLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InspectorTurnMetricsTest {

    @Test
    fun `parseTurnMetrics separates Read (prefill) from Gen (decode) and computes true gen tok-s`() {
        // Total duration = 12,000ms (10,000ms prefill + 2,000ms decode for 100 output tokens)
        // Old bug: 100 / 12s = 8.3 t/s. Fixed: Read = 400.0 t/s, Gen = 50.0 t/s!
        val appliedJson = ModelPerfLog.appliedParamsJson(
            loadDurationMs = 1500L,
            ttftMs = 10_050L,
            genDurationMs = 12_000L,
            coldLoad = true,
            prefillMs = 10_000L,
            decodeMs = 2_000L,
            contextTokens = 4100,
            contextCapacity = 8192,
            finishReason = "STOP",
            peakRssMb = 1850L,
        )
        val log = InferenceAuditLog(
            requestId = "req-1",
            sessionId = "sess-1",
            packageName = "webapi:hermes",
            appName = "Hermes",
            modality = "TEXT_LLM",
            promptText = "hello",
            responseText = "world",
            promptTokens = 4000,
            completionTokens = 100,
            routeUsed = "LOCAL_CPU",
            durationMs = 12_000L,
            appliedParamsJson = appliedJson,
        )

        val metrics = ModelPerfLog.parseTurnMetrics(log)
        assertEquals(1500L, metrics.loadMs)
        assertEquals(10_000L, metrics.readMs)
        assertEquals(2_000L, metrics.genMs)
        assertEquals(400.0f, metrics.readTokensPerSec, 0.1f)
        assertEquals(50.0f, metrics.genTokensPerSec, 0.1f)
        assertEquals(4100, metrics.contextTokens)
        assertEquals(8192, metrics.contextCapacity)
        assertEquals(1850L, metrics.peakRssMb)

        val lines = metrics.lines()
        assertTrue(lines.any { it.contains("Load:") })
        assertTrue(lines.any { it.contains("Read") })
        assertTrue(lines.any { it.contains("Gen:") && it.contains("50.0") })
        assertTrue(lines.any { it.contains("Context: 4100 / 8192 tok") })
    }

    @Test
    fun `legacy audit rows without prefillMs fall back to ttftMs for Read-Gen split`() {
        val legacyJson = ModelPerfLog.appliedParamsJson(
            loadDurationMs = 0L,
            ttftMs = 4_000L,
            genDurationMs = 5_000L,
            coldLoad = false,
        )
        val log = InferenceAuditLog(
            requestId = "req-legacy",
            sessionId = "sess-1",
            packageName = "org.bindx.chat",
            appName = "Spoke Chat",
            modality = "TEXT_LLM",
            promptText = "hi",
            responseText = "there",
            promptTokens = 800,
            completionTokens = 40,
            routeUsed = "LOCAL_CPU",
            durationMs = 5_000L,
            appliedParamsJson = legacyJson,
        )

        val metrics = ModelPerfLog.parseTurnMetrics(log)
        assertEquals(4_000L, metrics.readMs)
        assertEquals(1_000L, metrics.genMs)
        assertEquals(40.0f, metrics.genTokensPerSec, 0.1f)
    }
}
