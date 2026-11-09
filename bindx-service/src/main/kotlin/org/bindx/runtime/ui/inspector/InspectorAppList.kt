package org.bindx.runtime.ui.inspector

import org.bindx.runtime.data.db.AuthorizedApp

/** One Level 1 row: an authorized app, an app that already has audit history, or both. */
data class InspectorAppEntry(
    val packageName: String,
    val appName: String,
    val auditEnabled: Boolean,
    val rollup: AppAuditRollup?,
)

/**
 * Authorized apps stay on the list when they have no audit rows.
 * A package that only has history (revoked, or recorded before it left `authorized_apps`) stays too.
 */
fun inspectorAppEntries(
    authorized: List<AuthorizedApp>,
    rollups: List<AppAuditRollup>,
    enabledPackages: Set<String>,
): List<InspectorAppEntry> {
    val rollupByPackage = rollups.associateBy { it.packageName }
    val byPackage = LinkedHashMap<String, InspectorAppEntry>()
    for (app in authorized.sortedBy { it.isBlocked }) {
        if (app.packageName in byPackage) continue
        byPackage[app.packageName] = InspectorAppEntry(
            packageName = app.packageName,
            appName = app.appName.ifBlank { app.packageName },
            auditEnabled = app.packageName in enabledPackages,
            rollup = rollupByPackage[app.packageName],
        )
    }
    for (rollup in rollups) {
        if (rollup.packageName in byPackage) continue
        byPackage[rollup.packageName] = InspectorAppEntry(
            packageName = rollup.packageName,
            appName = rollup.appName.ifBlank { rollup.packageName },
            auditEnabled = rollup.packageName in enabledPackages,
            rollup = rollup,
        )
    }
    return byPackage.values.toList()
}

/** Select all is on only when the list is non-empty and every app is monitored. */
fun inspectorAuditAllSelected(entries: List<InspectorAppEntry>): Boolean =
    entries.isNotEmpty() && entries.all { it.auditEnabled }

internal fun sortAppRollups(
    rollups: List<AppAuditRollup>,
    sort: AppSessionsSort,
): List<AppAuditRollup> = when (sort) {
    AppSessionsSort.Latest -> rollups.sortedByDescending { it.lastUsedTimestamp }
    AppSessionsSort.Alphabetic -> rollups.sortedBy { it.appName.lowercase() }
    AppSessionsSort.MessageCount -> rollups.sortedByDescending { it.messageCount }
    AppSessionsSort.TokenCount -> rollups.sortedByDescending { it.totalTokens }
}

fun sortInspectorApps(
    entries: List<InspectorAppEntry>,
    sort: AppSessionsSort,
): List<InspectorAppEntry> = when (sort) {
    AppSessionsSort.Latest -> entries.sortedByDescending { it.rollup?.lastUsedTimestamp ?: 0L }
    AppSessionsSort.Alphabetic -> entries.sortedBy { it.appName.lowercase() }
    AppSessionsSort.MessageCount -> entries.sortedByDescending { it.rollup?.messageCount ?: 0 }
    AppSessionsSort.TokenCount -> entries.sortedByDescending { it.rollup?.totalTokens ?: 0L }
}
