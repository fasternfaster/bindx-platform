package org.bindx.chat.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasSmokeVerifierTest {
    @Test
    fun offlineHtmlNeedsNoExternalPermission() {
        val html = "<!doctype html><html><body><canvas id='stage'></canvas><script>console.log(1)</script></body></html>"
        val access = CanvasSmokePolicy.evaluate(
            html = html,
            autoAllowWeb = false,
            trustedHosts = emptySet(),
            deniedHosts = emptySet(),
        )
        assertEquals(CanvasSmokeAccess.RunOffline, access)
    }

    @Test
    fun externalCdnAsksPermissionWhenAutoWebIsOff() {
        val html = """<script src="https://cdn.jsdelivr.net/npm/three@0.160.0/build/three.min.js"></script>"""
        val access = CanvasSmokePolicy.evaluate(
            html = html,
            autoAllowWeb = false,
            trustedHosts = emptySet(),
            deniedHosts = emptySet(),
        )
        assertEquals(CanvasSmokeAccess.AskPermission(listOf("cdn.jsdelivr.net")), access)
    }

    @Test
    fun externalCdnRunsImmediatelyWhenAutoWebOrTrustedHostMatches() {
        val html = """<script src="https://cdn.jsdelivr.net/npm/three@0.160.0/build/three.min.js"></script>"""
        val auto = CanvasSmokePolicy.evaluate(
            html = html,
            autoAllowWeb = true,
            trustedHosts = emptySet(),
            deniedHosts = emptySet(),
        )
        assertEquals(CanvasSmokeAccess.RunWithWeb(listOf("cdn.jsdelivr.net")), auto)

        val trusted = CanvasSmokePolicy.evaluate(
            html = html,
            autoAllowWeb = false,
            trustedHosts = setOf("cdn.jsdelivr.net"),
            deniedHosts = emptySet(),
        )
        assertEquals(CanvasSmokeAccess.RunWithWeb(listOf("cdn.jsdelivr.net")), trusted)
    }

    @Test
    fun deniedHostSkipsRePromptWithNeutralMessage() {
        val html = """<script src="https://cdn.jsdelivr.net/npm/three@0.160.0/build/three.min.js"></script>"""
        val access = CanvasSmokePolicy.evaluate(
            html = html,
            autoAllowWeb = false,
            trustedHosts = emptySet(),
            deniedHosts = setOf("cdn.jsdelivr.net"),
        )
        assertEquals(CanvasSmokeAccess.SkipExternal(listOf("cdn.jsdelivr.net")), access)

        val skipped = CanvasSmokePolicy.formatSkippedExternal(listOf("cdn.jsdelivr.net"))
        assertFalse(skipped.hasErrors)
        assertTrue(skipped.summary.contains("cdn.jsdelivr.net"))
        assertTrue(skipped.summary.contains("require user permission"))
        assertFalse(skipped.summary.contains("FAILED"))
    }

    @Test
    fun runtimeErrorsDeduplicateAndCapCleanly() {
        val ok = CanvasSmokePolicy.formatRuntimeCheck(emptyList())
        assertFalse(ok.hasErrors)
        assertEquals("Check: OK (0 errors).", ok.summary)

        val errs = CanvasSmokePolicy.formatRuntimeCheck(
            listOf(
                "Error: a is not defined (inline:1:1)",
                "Error: a is not defined (inline:1:1)",
                "Error: b is not defined (inline:2:1)",
                "Error: c is not defined (inline:3:1)",
                "Error: d is not defined (inline:4:1)",
                "Error: e is not defined (inline:5:1)",
            ),
        )
        assertTrue(errs.hasErrors)
        assertTrue(errs.summary.startsWith("Check FAILED (5 errors):"))
        assertTrue(errs.summary.contains("(+1 more)"))
    }
}
