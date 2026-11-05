package org.bindx.runtime.service

import org.junit.Assert.assertTrue
import org.junit.Test

class ContextTurnLineTest {
    private fun line(
        context: Int,
        auditPresent: Boolean = true,
        hasKey: Boolean = true,
    ) = contextTurnLine(
        requestId = "r1",
        sessionId = "s1",
        modelId = "m1",
        modality = "VISION",
        auditPresent = auditPresent,
        auditHasContext = hasKey,
        contextTokens = context,
        nCtx = 16384,
        promptTokens = 900,
        completionTokens = 40,
        prefillMs = 7000,
    )

    @Test
    fun engineTotalIsReportedAsEngineSource() {
        val text = line(940)
        assertTrue(text, text.contains("source=engine contextTokens=940 nCtx=16384"))
    }

    @Test
    fun zeroTellsWhyNothingWasPublished() {
        assertTrue(line(0, auditPresent = false, hasKey = false).contains("source=none_no_audit"))
        assertTrue(line(0, hasKey = false).contains("source=none_audit_missing_key"))
        assertTrue(line(0).contains("source=none_engine_reported_0"))
    }
}
