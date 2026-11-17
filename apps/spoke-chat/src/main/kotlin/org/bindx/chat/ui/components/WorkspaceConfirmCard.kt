package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.WorkspaceProposal
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

/** Shown above the composer until the user allows or declines one workspace write. */
@Composable
internal fun WorkspaceConfirmCard(
    proposal: WorkspaceProposal,
    onAllow: () -> Unit,
    onDecline: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics { contentDescription = "Confirm workspace change" },
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF1E1E1E),
        border = BorderStroke(0.5.dp, Color(0xFF546E7A)),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(proposal.title, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(proposal.detail, color = Color(0xFFB0BEC5), fontSize = 12.sp)
            Text(
                text = proposal.preview,
                color = Color(0xFFDDDDDD),
                fontSize = 12.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .heightIn(max = 160.dp)
                    .verticalScrollWithIndicator(rememberScrollState()),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDecline) {
                    Text("Decline", color = Color(0xFF9E9E9E))
                }
                TextButton(onClick = onAllow) {
                    Text("Allow", color = Color(0xFF64B5F6))
                }
            }
        }
    }
}
