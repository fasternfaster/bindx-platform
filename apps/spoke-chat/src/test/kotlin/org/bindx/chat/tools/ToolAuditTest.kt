package org.bindx.chat.tools

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolAuditTest {
    @Test
    fun aClockRowNamesTheToolAndKeepsTheResult() {
        val row = ToolAudit.row("clock", "{}", ToolRun("Date: 2026-11-16.", error = false), durationMs = 12L)
        assertEquals("clock\n{}", row.prompt)
        assertEquals("Date: 2026-11-16.", row.responseText)
        assertEquals("Tool / clock", row.routeUsed)
        assertEquals(12L, row.durationMs)
    }

    @Test
    fun anErrorRowKeepsTheErrorText() {
        val row = ToolAudit.row("calculator", "{\"expression\":\"1/0\"}", ToolRun("Division by zero.", error = true), 4L)
        assertEquals("calculator\n{\"expression\":\"1/0\"}", row.prompt)
        assertEquals("Division by zero.", row.responseText)
        assertEquals("Tool / calculator", row.routeUsed)
    }

    @Test
    fun secretHeadersAreRedactedAndOrdinaryHeadersStay() {
        val arguments = """{"method":"GET","url":"https://example.com/a","headers":{"Authorization":"Bearer secret","Accept":"text/plain","X-Api-Key":"k","Cookie":"sid=1"}}"""
        val stored = ToolAudit.redactArguments(arguments)
        val headers = JSONObject(stored).getJSONObject("headers")
        assertEquals(ToolAudit.REDACTED, headers.getString("Authorization"))
        assertEquals(ToolAudit.REDACTED, headers.getString("X-Api-Key"))
        assertEquals(ToolAudit.REDACTED, headers.getString("Cookie"))
        assertEquals("text/plain", headers.getString("Accept"))
        assertEquals("https://example.com/a", JSONObject(stored).getString("url"))
        assertFalse(stored.contains("Bearer secret"))
        assertFalse(stored.contains("sid=1"))
        val plain = """{"url":"https://example.com"}"""
        assertEquals(plain, ToolAudit.redactArguments(plain))
    }

    @Test
    fun similarSecretHeaderNamesAreRedacted() {
        assertTrue(ToolAudit.isSecretHeader("Proxy-Authorization"))
        assertTrue(ToolAudit.isSecretHeader("Set-Cookie"))
        assertTrue(ToolAudit.isSecretHeader("X-Auth-Token"))
        assertFalse(ToolAudit.isSecretHeader("Accept"))
        assertFalse(ToolAudit.isSecretHeader("Content-Type"))
    }
}
