package org.bindx.runtime.ui.dashboard.tabs

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.ui.inspector.ConversationInspectorTreeCard

@Composable
fun InspectorTabContent(
    auditLogs: List<InferenceAuditLog>,
    authorizedApps: List<AuthorizedApp>,
    auditEnabledPackages: Set<String>,
    auditControlsReady: Boolean,
    onAuditEnabledChange: (packageName: String, enabled: Boolean) -> Unit,
    onAuditAllChange: (packageNames: List<String>, enabled: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // fillMaxSize host so Level 3 Transcript can pin header + turn dock while only turns scroll.
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(vertical = 16.dp),
    ) {
        ConversationInspectorTreeCard(
            auditLogs = auditLogs,
            authorizedApps = authorizedApps,
            auditEnabledPackages = auditEnabledPackages,
            auditControlsReady = auditControlsReady,
            onAuditEnabledChange = onAuditEnabledChange,
            onAuditAllChange = onAuditAllChange,
        )
    }
}
