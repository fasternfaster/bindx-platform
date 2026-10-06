package org.bindx.runtime.ui.inspector

import org.bindx.runtime.data.db.InferenceAuditLog

data class AppAuditRollup(
    val packageName: String,
    val appName: String,
    val lastUsedTimestamp: Long,
    val sessionCount: Int,
    val messageCount: Int,
    val totalTokens: Long,
    val sessions: List<SessionAuditRollup>,
)

data class SessionAuditRollup(
    val sessionId: String,
    val packageName: String,
    val appName: String,
    val startTimestamp: Long,
    val lastTimestamp: Long,
    val messageCount: Int,
    val promptPreview: String,
    val totalTokens: Long,
    val logs: List<InferenceAuditLog>,
    val sessionTitle: String = promptPreview,
)

/** Level 1 App Sessions list sort (Sprint 9 Task 1 / SPOKE-03.1). */
enum class AppSessionsSort {
    Latest,
    Alphabetic,
    MessageCount,
    TokenCount,
}

sealed class InspectorNav {
    object Apps : InspectorNav()

    data class Sessions(
        val packageName: String,
        val appName: String,
    ) : InspectorNav()

    data class Transcript(
        val packageName: String,
        val appName: String,
        val sessionId: String,
    ) : InspectorNav()
}
