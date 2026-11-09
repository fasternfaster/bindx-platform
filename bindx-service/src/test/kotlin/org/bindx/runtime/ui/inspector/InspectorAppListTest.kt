package org.bindx.runtime.ui.inspector

import org.bindx.runtime.data.db.AuthorizedApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InspectorAppListTest {
    @Test
    fun authorizedAppWithNoLogsStaysListedAndOff() {
        val entries = inspectorAppEntries(
            authorized = listOf(app("org.bindx.chat", "Spoke Chat")),
            rollups = emptyList(),
            enabledPackages = emptySet(),
        )
        assertEquals(1, entries.size)
        assertEquals("Spoke Chat", entries[0].appName)
        assertEquals(0, entries[0].rollup?.sessionCount ?: 0)
        assertFalse(entries[0].auditEnabled)
        assertFalse(inspectorAuditAllSelected(entries))
    }

    @Test
    fun selectAllIsOnOnlyWhenEveryListedAppIsMonitored() {
        val apps = listOf(
            app("org.bindx.chat", "Spoke Chat"),
            app("org.bindx.notes", "Smart Notes"),
        )
        val none = inspectorAppEntries(apps, emptyList(), emptySet())
        val one = inspectorAppEntries(apps, emptyList(), setOf("org.bindx.chat"))
        val all = inspectorAppEntries(apps, emptyList(), setOf("org.bindx.chat", "org.bindx.notes"))
        assertFalse(inspectorAuditAllSelected(none))
        assertFalse(inspectorAuditAllSelected(one))
        assertTrue(inspectorAuditAllSelected(all))
        assertTrue(inspectorAuditAllSelected(emptyList()).not())
    }

    @Test
    fun historyOnlyPackageStaysListed() {
        val entries = inspectorAppEntries(
            authorized = emptyList(),
            rollups = listOf(rollup("org.example.old", "Old App", lastUsed = 20L)),
            enabledPackages = setOf("org.example.old"),
        )
        assertEquals("org.example.old", entries.single().packageName)
        assertTrue(entries.single().auditEnabled)
        assertEquals(20L, entries.single().rollup?.lastUsedTimestamp)
    }

    @Test
    fun duplicateCertificatesCollapseToOneRow() {
        val entries = inspectorAppEntries(
            authorized = listOf(
                app("org.bindx.chat", "Blocked", blocked = true),
                app("org.bindx.chat", "Spoke Chat", cert = "live"),
            ),
            rollups = emptyList(),
            enabledPackages = emptySet(),
        )
        assertEquals(1, entries.size)
        assertEquals("Spoke Chat", entries.single().appName)
    }

    @Test
    fun latestSortPutsAppsWithNoSessionsLast() {
        val entries = inspectorAppEntries(
            authorized = listOf(
                app("org.bindx.chat", "Spoke Chat"),
                app("org.bindx.notes", "Notes"),
            ),
            rollups = listOf(rollup("org.bindx.notes", "Notes", lastUsed = 500L)),
            enabledPackages = emptySet(),
        )
        val sorted = sortInspectorApps(entries, AppSessionsSort.Latest)
        assertEquals("org.bindx.notes", sorted.first().packageName)
        assertEquals("org.bindx.chat", sorted.last().packageName)
    }

    private fun app(
        packageName: String,
        name: String,
        cert: String = "cert",
        blocked: Boolean = false,
    ) = AuthorizedApp(
        packageName = packageName,
        certHash = cert,
        appName = name,
        allowedModalities = "TEXT_LLM",
        isBlocked = blocked,
    )

    private fun rollup(packageName: String, name: String, lastUsed: Long) = AppAuditRollup(
        packageName = packageName,
        appName = name,
        lastUsedTimestamp = lastUsed,
        sessionCount = 1,
        messageCount = 1,
        totalTokens = 4,
        sessions = emptyList(),
    )
}
