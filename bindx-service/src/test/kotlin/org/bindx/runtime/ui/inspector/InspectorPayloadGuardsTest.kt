package org.bindx.runtime.ui.inspector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InspectorPayloadGuardsTest {

    private val bigPayload = "iVBORw0KGgo" + "A".repeat(660_000) + "=="

    @Test
    fun redactsInlineImageAuditRowToShortPlaceholder() {
        val row = "![car with a rocket engine](data:image/png;base64,$bigPayload)\n\n"
        val safe = redactInlineDataPayloads(row)
        assertTrue(safe.length < 200)
        assertTrue(safe.startsWith("![car with a rocket engine](data:image/png;base64,…[≈"))
        assertTrue(safe.contains("base64 omitted]"))
        assertTrue(safe.trimEnd().endsWith(")"))
        assertTrue(hasInlineDataPayload(row))
    }

    @Test
    fun keepsTextAroundPayloadAndSmallPayloads() {
        val tiny = "data:image/png;base64,AAAA"
        val text = "before $tiny middle ![x](data:image/jpeg;base64,$bigPayload) after"
        val safe = redactInlineDataPayloads(text)
        assertTrue(safe.startsWith("before $tiny middle ![x](data:image/jpeg;base64,…[≈"))
        assertTrue(safe.endsWith(") after"))
        assertFalse(hasInlineDataPayload("plain text, no payloads"))
        assertEquals("plain", redactInlineDataPayloads("plain"))
    }

    @Test
    fun treatsMimeWrappedLinesAsPayloadButStopsAtProse() {
        val line = "Q".repeat(76)
        val wrapped = (1..20).joinToString("\n") { line }
        val text = "data:audio/wav;base64,$wrapped\n\nHello world"
        val safe = redactInlineDataPayloads(text)
        assertTrue(safe.endsWith("omitted]\n\nHello world"))
    }

    @Test
    fun capsVeryLongPlainText() {
        val long = "word ".repeat(20_000)
        val capped = capInspectorText(long, 1_000)
        assertTrue(capped.length < 1_100)
        assertTrue(capped.endsWith("more chars not shown in Inspector]"))
        assertEquals("short", inspectorSafeText("short"))
    }

    @Test
    fun transcriptCopyNeverCarriesBase64() {
        val log = org.bindx.runtime.data.db.InferenceAuditLog(
            id = 1,
            requestId = "r1",
            sessionId = "s1",
            packageName = "org.bindx.chat",
            appName = "Spoke",
            modality = "TEXT_TO_IMAGE",
            promptText = "a tree",
            responseText = "![a tree](data:image/png;base64,$bigPayload)\n\n",
            promptTokens = 1,
            completionTokens = 4,
            routeUsed = "Local SD",
            durationMs = 1000,
        )
        for (raw in listOf(false, true)) {
            val transcript = formatInspectorTranscript(listOf(log), rawTokens = raw)
            assertTrue(transcript.length < 1_000)
            assertFalse(transcript.contains("AAAAAAAAAAAAAAAA"))
        }
    }
}
