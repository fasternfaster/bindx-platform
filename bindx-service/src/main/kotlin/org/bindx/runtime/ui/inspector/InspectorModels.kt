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

sealed class InspectorNav {
    object Apps : InspectorNav()

    data class Sessions(
        val packageName: String,
        val appName: String,
    ) : InspectorNav()

    data class Transcript(
        val sessionId: String,
        val packageName: String,
        val appName: String,
    ) : InspectorNav()
}
