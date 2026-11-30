package org.bindx.runtime.common.ui.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiContentReportPayloadTest {
    @Test
    fun `toJsonString escapes special characters and clamps fields`() {
        val longNote = "x".repeat(600)
        val payload = AiContentReportPayload(
            appId = "org.bindx.chat",
            appVersion = "1.0.0",
            modelId = "gemma-4-\"test\"\\v1",
            modality = "TEXT_LLM",
            category = AiReportCategory.OFFENSIVE,
            note = "line1\nline2\t$longNote",
            snippet = "hello \"world\"",
        )

        val json = payload.toJsonString()
        assertTrue(json.contains("\"modelId\":\"gemma-4-\\\"test\\\"\\\\v1\""))
        assertTrue(json.contains("\"category\":\"offensive\""))
        assertTrue(json.contains("\"snippet\":\"hello \\\"world\\\"\""))
        assertTrue(json.contains("\\nline2\\t"))
        assertFalse(json.contains("x".repeat(501)))
    }

    @Test
    fun `toJsonString omits snippet when empty`() {
        val payload = AiContentReportPayload(
            appId = "org.bindx.manager",
            appVersion = "1.0.0",
            modelId = "sdxs-512",
            modality = "IMAGE_GEN",
            category = AiReportCategory.INACCURATE,
        )

        val json = payload.toJsonString()
        assertEquals(
            "{\"appId\":\"org.bindx.manager\",\"appVersion\":\"1.0.0\",\"modelId\":\"sdxs-512\",\"modality\":\"IMAGE_GEN\",\"category\":\"inaccurate\",\"note\":\"\",\"snippet\":\"\"}",
            json,
        )
    }

    @Test
    fun `isAcceptedReportResponse requires 2xx JSON with ok true`() {
        assertTrue(
            AiContentReportClient.isAcceptedReportResponse(
                201,
                "application/json; charset=utf-8",
                """{"ok": true}""",
            ),
        )
        assertFalse(
            AiContentReportClient.isAcceptedReportResponse(
                200,
                "text/html; charset=utf-8",
                "<html><body>Not Found</body></html>",
            ),
        )
        assertFalse(
            AiContentReportClient.isAcceptedReportResponse(
                200,
                "application/json",
                """{"ok":false}""",
            ),
        )
        assertFalse(
            AiContentReportClient.isAcceptedReportResponse(
                404,
                "application/json",
                """{"ok":true}""",
            ),
        )
    }
}
