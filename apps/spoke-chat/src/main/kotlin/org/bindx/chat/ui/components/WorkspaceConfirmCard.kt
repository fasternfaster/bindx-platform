package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
@Composable
internal fun ToolApprovalCard(
    prompt: ApprovalPrompt,
    onAllow: () -> Unit,
    onAllowForChat: () -> Unit,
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
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics { contentDescription = "Confirm $title" },
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF1E1E1E),
        border = BorderStroke(0.5.dp, Color(0xFF546E7A)),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            when (prompt) {
                is ApprovalPrompt.File -> FileBody(prompt)
                is ApprovalPrompt.Network -> NetworkBody(prompt)
                is ApprovalPrompt.PhoneData -> PhoneDataBody(prompt)
            }
            BasicTextField(
                value = feedback,
                onValueChange = { feedback = it },
                textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                cursorBrush = SolidColor(Color.White),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .semantics { contentDescription = "Optional note" },
                decorationBox = { inner ->
                    Surface(
                        color = Color(0xFF121212),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(0.5.dp, Color(0xFF37474F)),
                    ) {
                        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                            if (feedback.isEmpty()) {
                                Text("Optional note", color = Color(0xFF78909C), fontSize = 13.sp)
                            }
                            inner()
                        }
                    }
                },
            )
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onDeny(feedback) }) {
                    Text("Deny", color = Color(0xFF9E9E9E))
                }
                if (trustLabel != null) {
                    TextButton(onClick = onAllowForChat, modifier = Modifier.weight(1f)) {
                        Text(trustLabel, color = Color(0xFF90CAF9), fontSize = 13.sp)
                    }
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
            TextButton(onClick = onAllow) {
                Text(allowLabel, color = Color(0xFF64B5F6))
            }
        }
    }
}

@Composable
private fun PhoneDataBody(prompt: ApprovalPrompt.PhoneData) {
    Text(prompt.summary, color = Color(0xFFECEFF1), fontSize = 13.sp)
    Text(prompt.detail, color = Color(0xFFB0BEC5), fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun FileBody(prompt: ApprovalPrompt.File) {
    val proposal = prompt.proposal
    Text(proposal.path, color = Color(0xFFECEFF1), fontSize = 13.sp)
    Text(proposal.detail, color = Color(0xFFB0BEC5), fontSize = 12.sp)
    ScrollText(proposal.preview)
}

@Composable
private fun NetworkBody(prompt: ApprovalPrompt.Network) {
    Text("${prompt.method} ${prompt.host}", color = Color(0xFFECEFF1), fontSize = 13.sp)
    ScrollText(highlightQuery(prompt.url, prompt.highlightQuery))
    if (prompt.headersPreview.isNotBlank()) {
        Text("Headers", color = Color(0xFFB0BEC5), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        ScrollText(prompt.headersPreview)
    }
    if (prompt.bodyPreview.isNotBlank()) {
        Text("Body", color = Color(0xFFB0BEC5), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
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
