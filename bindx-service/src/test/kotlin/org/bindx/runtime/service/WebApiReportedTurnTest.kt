package org.bindx.runtime.service

import org.bindx.core.InferenceStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebApiReportedTurnTest {
    @Test
    fun serverTimingsReplaceTheWallClock() {
        val bridge = InferenceStats(
            promptTokens = 10,
            completionTokens = 35,
            durationMs = 400L,
            loadMs = 50L,
            ttftMs = 80L,
            prefillMs = 31L,
            generationMs = 661L,
            apiTimings = true,
        )
        val reported = webApiReportedTurn(
            bridge = bridge,
            promptTokens = 3,
            completionTokens = 2,
            daemonDurationMs = 800L,
            daemonTtftMs = 100L,
        )
        assertTrue(reported.apiTimings)
        assertEquals(10, reported.promptTokens)
        assertEquals(35, reported.completionTokens)
        assertEquals(31L, reported.prefillMs)
        assertEquals(661L, reported.generationMs)
        assertEquals(0L, reported.loadMs)
        assertEquals(661L, reported.auditDurationMs)
    }

    @Test
    fun aServerWithoutTimingsKeepsTheDaemonClock() {
        val bridge = InferenceStats(
            promptTokens = 11,
            completionTokens = 4,
            durationMs = 500L,
            ttftMs = 40L,
            generationMs = 0L,
        )
        val reported = webApiReportedTurn(
            bridge = bridge,
            promptTokens = 11,
            completionTokens = 4,
            daemonDurationMs = 500L,
            daemonTtftMs = 40L,
        )
        assertFalse(reported.apiTimings)
        assertEquals(0L, reported.prefillMs)
        assertEquals(0L, reported.loadMs)
        assertEquals(460L, reported.generationMs)
        assertEquals(500L, reported.auditDurationMs)
    }
}
