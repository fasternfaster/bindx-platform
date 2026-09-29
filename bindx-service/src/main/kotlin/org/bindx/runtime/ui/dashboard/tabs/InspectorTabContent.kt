package org.bindx.runtime.ui.dashboard.tabs

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.ui.inspector.ConversationInspectorTreeCard

@Composable
fun InspectorTabContent(
    auditLogs: List<InferenceAuditLog>,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 16.dp),
    ) {
        item {
            ConversationInspectorTreeCard(
                auditLogs = auditLogs,
                defaultExpanded = true,
            )
        }
    }
}
