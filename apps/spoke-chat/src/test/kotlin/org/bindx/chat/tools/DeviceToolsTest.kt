package org.bindx.chat.tools

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceToolsTest {
    @Test
    fun readReturnsClipboardTextAndCutsALongClip() {
        val port = FakeClipboard(ClipboardRead.Text("hello"))
        val read = SpokeToolRunner.run("read_clipboard", "{}", ToolTurnContext(clipboard = port))
        assertEquals("hello", read.text)
        assertFalse(read.error)
        assertEquals(
            "abcde\nCut to 5 characters.",
            ClipboardTool.read(FakeClipboard(ClipboardRead.Text("abcdef")), 5).text,
        )
    }

    @Test
    fun readReportsAnEmptyClipAndANonTextClip() {
        assertEquals(
            ClipboardTool.EMPTY,
            ClipboardTool.read(FakeClipboard(ClipboardRead.Empty), 100).text,
        )
        assertEquals(
            ClipboardTool.NOT_TEXT,
            ClipboardTool.read(FakeClipboard(ClipboardRead.NotText), 100).text,
        )
        assertTrue(ClipboardTool.read(FakeClipboard(ClipboardRead.Unavailable), 100).error)
    }

    @Test
    fun writePlacesTextAndRefusesABlank() {
        val port = FakeClipboard(ClipboardRead.Empty)
        val wrote = ClipboardTool.write(port, """{"text":"tide table"}""", 100)
        assertEquals("Copied to the clipboard.", wrote.text)
        assertEquals("tide table", port.written)
        val blank = ClipboardTool.write(port, """{"text":""}""", 100)
        assertTrue(blank.error)
        assertEquals(ClipboardTool.NEEDS_TEXT, blank.text)
        val cut = ClipboardTool.write(port, """{"text":"abcdef"}""", 4)
        assertEquals("abcd", port.written)
        assertTrue(cut.text.contains("Cut to 4 characters."))
    }

    @Test
    fun clipboardToolsStayOffUntilTheirSwitchesAreOn() {
        val off = SpokeTools.offered(SpokeToolSettings(master = true), templateSupportsTools = true)
        assertFalse(off.any { it.functionName == "read_clipboard" || it.functionName == "write_clipboard" })
        val on = SpokeToolSettings(master = true, readClipboard = true, writeClipboard = true)
        val names = SpokeTools.offered(on, templateSupportsTools = true).map { it.functionName }
        assertTrue(names.containsAll(listOf("read_clipboard", "write_clipboard")))
        assertNull(SpokeTools.toolboxCategory(SpokeToolId.READ_CLIPBOARD))
        assertEquals("clipboard text", ToolRoundText.summary("read_clipboard", "{}"))
        assertEquals("tide table", ToolRoundText.summary("write_clipboard", """{"text":"tide table"}"""))
        assertEquals("Reading the clipboard", ToolRoundText.stepLine("read_clipboard", "{}"))
    }

    @Test
    fun coarseLocationRoundsAPreciseFix() {
        val zone = ZoneId.of("America/New_York")
        val at = ZonedDateTime.of(2026, 11, 19, 15, 4, 2, 0, zone)
        val fix = LocationFix(40.712345, -74.006789, 12f, at.toInstant().toEpochMilli(), coarse = false)
        val port = FakeLocation(LocationAccess.GRANTED, fix)
        val coarse = LocationTool.run("{}", port, at)
        assertFalse(coarse.error)
        assertTrue(coarse.text.startsWith("Accuracy: coarse\nLatitude: 40.71\nLongitude: -74.01\n"))
        assertTrue(coarse.text.contains("Accuracy radius: 1100 m"))
        assertTrue(coarse.text.contains("2026-11-19 15:04:02 EST"))
        assertFalse(coarse.text.contains("40.712345"))
    }

    @Test
    fun fineLocationKeepsThePreciseFix() {
        val zone = ZoneId.of("America/New_York")
        val at = ZonedDateTime.of(2026, 11, 19, 15, 4, 2, 0, zone)
        val fix = LocationFix(40.712345, -74.006789, 12f, at.toInstant().toEpochMilli(), coarse = false)
        val fine = LocationTool.run("""{"accuracy":"fine"}""", FakeLocation(LocationAccess.GRANTED, fix), at)
        assertTrue(fine.text.startsWith("Accuracy: fine\nLatitude: 40.712345\nLongitude: -74.006789\n"))
        assertTrue(fine.text.contains("Accuracy radius: 12 m"))
        assertFalse(fine.text.contains(LocationTool.NOT_GRANTED))
    }

    @Test
    fun fineCallWithoutPrecisePermissionReturnsTheCoarseFix() {
        val zone = ZoneId.of("UTC")
        val at = ZonedDateTime.of(2026, 11, 19, 12, 0, 0, 0, zone)
        val fix = LocationFix(40.712345, -74.006789, 12f, at.toInstant().toEpochMilli(), coarse = false)
        val ran = LocationTool.run(
            """{"accuracy":"fine"}""",
            FakeLocation(LocationAccess.COARSE_ONLY, fix),
            at,
        )
        assertFalse(ran.error)
        assertTrue(ran.text.startsWith(LocationTool.NOT_GRANTED))
        assertTrue(ran.text.contains("Accuracy: coarse"))
        assertTrue(ran.text.contains("Latitude: 40.71"))
    }

    @Test
    fun deniedLocationDoesNotReadAFix() {
        val port = FakeLocation(LocationAccess.DENIED, null)
        val ran = LocationTool.run("{}", port, ZonedDateTime.parse("2026-11-19T15:04:02Z"))
        assertTrue(ran.error)
        assertEquals(LocationTool.DENIED, ran.text)
        assertEquals(0, port.reads)
        val missing = LocationTool.run(
            """{"accuracy":"street"}""",
            port,
            ZonedDateTime.parse("2026-11-19T15:04:02Z"),
        )
        assertEquals(LocationTool.BAD_ACCURACY, missing.text)
    }

    @Test
    fun locationStaysOffAndAReadTaintsTheTurn() {
        val offered = SpokeTools.offered(SpokeToolSettings(master = true), templateSupportsTools = true)
        assertFalse(offered.any { it.functionName == "get_location" })
        val on = SpokeTools.offered(
            SpokeToolSettings(master = true, location = true),
            templateSupportsTools = true,
        )
        assertTrue(on.any { it.functionName == "get_location" })
        assertNull(SpokeTools.toolboxCategory(SpokeToolId.GET_LOCATION))
        assertEquals("coarse", ToolRoundText.summary("get_location", "{}"))
        assertEquals("fine", ToolRoundText.summary("get_location", """{"accuracy":"fine"}"""))
        assertEquals("Reading precise location", ToolRoundText.stepLine("get_location", """{"accuracy":"fine"}"""))
        assertTrue(ToolApproval.taints("read_clipboard"))
        assertTrue(ToolApproval.taints("get_location"))
        assertFalse(ToolApproval.taints("write_clipboard"))
        assertEquals(ApprovalPolicy.AUTO, SpokeTools.READ_CLIPBOARD.approval)
        assertEquals(ApprovalPolicy.AUTO, SpokeTools.WRITE_CLIPBOARD.approval)
        assertEquals(ApprovalPolicy.AUTO, SpokeTools.GET_LOCATION.approval)
    }
}

private class FakeClipboard(private val clip: ClipboardRead) : ClipboardPort {
    var written: String? = null

    override fun read(): ClipboardRead = clip
    override fun write(text: String): Boolean {
        written = text
        return true
    }
}

private class FakeLocation(
    private val access: LocationAccess,
    private val fix: LocationFix?,
) : LocationPort {
    var reads: Int = 0

    override fun access(fine: Boolean): LocationAccess = access

    override fun current(fine: Boolean, cancelled: () -> Boolean): LocationFix? {
        reads += 1
        return fix
    }
}
