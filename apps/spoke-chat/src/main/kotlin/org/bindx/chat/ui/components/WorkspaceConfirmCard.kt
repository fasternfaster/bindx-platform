package org.bindx.chat.ui.components

import org.bindx.chat.ui.theme.LocalSpokeColors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.ApprovalPrompt
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

/** Inline card at the bottom of the chat. The transcript stays scrollable behind it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolApprovalCard(
    prompt: ApprovalPrompt,
    onAllow: () -> Unit,
    onAllowForChat: () -> Unit,
    onAllowAlways: (() -> Unit)? = null,
    onDeny: (String) -> Unit,
) {
    var feedback by remember(prompt) { mutableStateOf("") }
    val title = when (prompt) {
        is ApprovalPrompt.File -> prompt.proposal.title
        is ApprovalPrompt.Network -> prompt.title
        is ApprovalPrompt.PhoneData -> prompt.title
    }
    val trustLabel = when (prompt) {
        is ApprovalPrompt.File -> "Allow file for this chat"
        is ApprovalPrompt.Network -> "Trust ${prompt.host} for this chat"
        is ApprovalPrompt.PhoneData -> null
    }
    val allowLabel = when (prompt) {
        is ApprovalPrompt.Network -> "Send"
        is ApprovalPrompt.PhoneData -> "Allow once"
        is ApprovalPrompt.File -> "Approve"
    }
    val spoke = LocalSpokeColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics { contentDescription = "Confirm $title" },
        shape = RoundedCornerShape(12.dp),
        color = spoke.surfaceCardElevated,
        border = BorderStroke(0.5.dp, spoke.borderStrong),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(title, color = spoke.textPrimary, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            when (prompt) {
                is ApprovalPrompt.File -> FileBody(prompt)
                is ApprovalPrompt.Network -> NetworkBody(prompt)
                is ApprovalPrompt.PhoneData -> PhoneDataBody(prompt)
            }
            BasicTextField(
                value = feedback,
                onValueChange = { feedback = it },
                textStyle = TextStyle(color = spoke.textPrimary, fontSize = 13.sp),
                cursorBrush = SolidColor(spoke.textPrimary),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .semantics { contentDescription = "Optional note" },
                decorationBox = { inner ->
                    Surface(
                        color = spoke.surfaceChip,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(0.5.dp, spoke.borderSubtle),
                    ) {
                        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                            if (feedback.isEmpty()) {
                                Text("Optional note", color = spoke.textMuted, fontSize = 13.sp)
                            }
                            inner()
                        }
                    }
                },
            )
            if (prompt is ApprovalPrompt.PhoneData) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(onClick = { onDeny(feedback) }) {
                        Text("Deny", color = spoke.textMuted)
                    }
                    TextButton(onClick = onAllow) {
                        Text("Allow once", color = spoke.accentBlue)
                    }
                    TextButton(onClick = onAllowForChat) {
                        Text("This chat", color = spoke.accentBlue)
                    }
                    if (onAllowAlways != null) {
                        TextButton(onClick = onAllowAlways) {
                            Text("Always", color = spoke.accentCyan)
                        }
                    }
                }
            } else {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onDeny(feedback) }) {
                        Text("Deny", color = spoke.textMuted)
                    }
                    if (trustLabel != null) {
                        TextButton(onClick = onAllowForChat, modifier = Modifier.weight(1f)) {
                            Text(trustLabel, color = spoke.accentBlue, fontSize = 13.sp)
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
                TextButton(onClick = onAllow) {
                    Text(allowLabel, color = spoke.accentBlue)
                }
            }
        }
    }
}

@Composable
private fun PhoneDataBody(prompt: ApprovalPrompt.PhoneData) {
    val spoke = LocalSpokeColors.current
    Text(prompt.summary, color = spoke.textPrimary, fontSize = 13.sp)
    Text(prompt.detail, color = spoke.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun FileBody(prompt: ApprovalPrompt.File) {
    val spoke = LocalSpokeColors.current
    val proposal = prompt.proposal
    Text(proposal.path, color = spoke.textPrimary, fontSize = 13.sp)
    Text(proposal.detail, color = spoke.textSecondary, fontSize = 12.sp)
    ScrollText(proposal.preview)
}

@Composable
private fun NetworkBody(prompt: ApprovalPrompt.Network) {
    val spoke = LocalSpokeColors.current
    Text("${prompt.method} ${prompt.host}", color = spoke.textPrimary, fontSize = 13.sp)
    ScrollText(highlightQuery(prompt.url, prompt.highlightQuery))
    if (prompt.headersPreview.isNotBlank()) {
        Text("Headers", color = spoke.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        ScrollText(prompt.headersPreview)
    }
    if (prompt.bodyPreview.isNotBlank()) {
        Text("Body", color = spoke.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        ScrollText(prompt.bodyPreview)
    }
}

@Composable
private fun ScrollText(text: String) {
    ScrollText(AnnotatedString(text))
}

@Composable
private fun ScrollText(text: AnnotatedString) {
    Text(
        text = text,
        color = Color(0xFFDDDDDD),
        fontSize = 12.sp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .heightIn(max = 160.dp)
            .verticalScrollWithIndicator(rememberScrollState()),
    )
}

private fun highlightQuery(url: String, highlight: Boolean): AnnotatedString {
    if (!highlight) return AnnotatedString(url)
    val query = url.indexOf('?')
    val amp = url.indexOf('&')
    val at = when {
        query >= 0 && amp >= 0 -> minOf(query, amp)
        query >= 0 -> query
        else -> amp
    }
    if (at < 0) return AnnotatedString(url)
    return buildAnnotatedString {
        append(url.substring(0, at))
        withStyle(SpanStyle(background = Color(0xFF5D4037), color = Color(0xFFFFCC80))) {
            append(url.substring(at))
        }
    }
}
