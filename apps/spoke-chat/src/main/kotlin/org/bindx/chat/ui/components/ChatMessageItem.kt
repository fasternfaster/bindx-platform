package org.bindx.chat.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.bindx.chat.audio.SpeechTextSanitizer
import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.data.DisplayMessage
import org.bindx.chat.data.MessageNode
import org.bindx.chat.ui.selection.ConversationalClipboardManager
import org.bindx.chat.ui.statuschrome.ParkingModality

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatMessageItem(
    item: DisplayMessage,
    onEditPrompt: (String, String) -> Unit, // (nodeId, originalText)
    onSelectBranch: (String?, Int) -> Unit, // (parentId, index)
    onSpeakToggle: (String, String) -> Unit, // (nodeId, text)
    onSpeakRestart: (String, String) -> Unit, // (nodeId, text)
    onRetry: (String) -> Unit, // (nodeId)
    onRequestModality: (String) -> Unit,
    showMetrics: Boolean = false,
    ttsPlaybackState: TtsPlaybackState = TtsPlaybackState.IDLE,
    ttsPlayingNodeId: String? = null,
    modifier: Modifier = Modifier,
) {
    val node = item.node
    val isUser = node.sender == "USER"
    val context = LocalContext.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        if (isUser) {
            // USER MESSAGE BUBBLE
            Surface(
                shape = RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomStart = 18.dp,
                    bottomEnd = 4.dp,
                ),
                color = Color(0xFF1E3A5F),
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    // Attachments preview inside bubble
                    if (node.attachments.isNotEmpty()) {
                        DisableSelection {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(bottom = 6.dp),
                            ) {
                                for (att in node.attachments) {
                                    val isImage = att.mimeType.startsWith("image/") && !att.uriString.isNullOrBlank()
                                    val isAvailable = if (isImage) {
                                        val uri = android.net.Uri.parse(att.uriString)
                                        if (uri.scheme == "file") {
                                            uri.path?.let { java.io.File(it).exists() } ?: false
                                        } else {
                                            true
                                        }
                                    } else {
                                        false
                                    }
                                    if (isImage && isAvailable) {
                                        ImagePreviewCard(
                                            alt = att.name,
                                            url = att.uriString!!,
                                            detailLines = ImagePanelDetails.linesForUpload(
                                                att.sourceKind,
                                                att.sourceLabel,
                                                att.name,
                                            ),
                                        )
                                    } else {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .background(Color(0xFF122238), RoundedCornerShape(8.dp))
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                        ) {
                                            Icon(
                                                if (att.mimeType.startsWith("image/")) Icons.Default.Image else Icons.Default.Description,
                                                contentDescription = null,
                                                tint = Color(0xFF80D8FF),
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(att.name, color = Color.White, fontSize = 11.sp, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val taggedUserText = remember(node.id, node.text) {
                        ConversationalClipboardManager.tagBubbleText(
                            bubbleId = "user_${node.id}",
                            speakerLabel = "User",
                            text = node.text,
                        )
                    }
                    Text(
                        text = taggedUserText,
                        color = Color.White,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                }
            }

            // User Message Toolbar: Branch Navigator `< 1/2 >` and Edit Button `[✏️]`
            DisableSelection {
                Row(
                    modifier = Modifier.padding(top = 2.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BranchSwitcher(
                        branchIndex = item.branchIndex,
                        branchTotal = item.branchTotal,
                        parentId = item.parentId,
                        onSelectBranch = onSelectBranch,
                        modifier = Modifier.padding(end = 6.dp),
                    )

                    IconButton(
                        onClick = { onEditPrompt(node.id, node.text) },
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Edit Prompt to Branch",
                            tint = Color(0xFF9E9E9E),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        } else {
            // ASSISTANT MESSAGE
            val waitStartedAtMs = node.bubbleWaitStartedAtMs
            val generateStartedAtMs = node.bubbleGenerateStartedAtMs
            val hadLoad = node.bubbleHadLoad
            val timerRunning = node.isGenerating && waitStartedAtMs > 0L
            val latestTokens = rememberUpdatedState(node.bubbleTokensSent)
            var sample by remember(node.id, waitStartedAtMs, generateStartedAtMs) {
                mutableStateOf(
                    BubbleTurnTimer.nextSample(null, System.currentTimeMillis(), latestTokens.value),
                )
            }
            LaunchedEffect(timerRunning, waitStartedAtMs, generateStartedAtMs) {
                if (!timerRunning) return@LaunchedEffect
                var previous = sample
                while (true) {
                    previous = BubbleTurnTimer.nextSample(
                        previous,
                        System.currentTimeMillis(),
                        latestTokens.value,
                    )
                    sample = previous
                    delay(100)
                }
            }
            val timerLabel = if (timerRunning) {
                BubbleTurnTimer.label(
                    BubbleTimerMarks(waitStartedAtMs, generateStartedAtMs, hadLoad),
                    sample.nowMs,
                    sample.tokensSent,
                )
            } else {
                null
            }
            val rawRoute = node.route ?: "Assistant"
            val cleanRoute = rawRoute
                .substringBefore(" | Gen:") // ENG-05.2.1: progress belongs in bubble, not model title
                .replace("(Local CPU)", "• CPU")
                .replace("(Local NPU)", "• NPU")
                .replace("(Local)", "")
                .replace("Local ", "")
                .trim()
            val isAnchor = node.route == "Context Memory Anchor"
            var anchorExpanded by remember(node.id) { mutableStateOf(false) }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 24.dp),
            ) {
                if (isAnchor && !anchorExpanded) {
                    FaintChevronRow(
                        label = "Context compressed",
                        contentDescription = "Show context summary",
                        onClick = { anchorExpanded = true },
                    )
                    return@Column
                }
                // Header: modality icon + route (no privacy badge)
                val bubbleModality = resolveAssistantBubbleModality(node)
                DisableSelection {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .padding(bottom = 4.dp)
                            .then(if (item.branchTotal > 1) Modifier.fillMaxWidth() else Modifier),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFF1A1F26),
                            modifier = Modifier.size(20.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(id = bubbleModality.iconRes),
                                    contentDescription = bubbleModality.displayName,
                                    tint = bubbleModality.tint,
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = cleanRoute,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF90A4AE),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = item.branchTotal > 1 || isAnchor),
                        )
                        if (isAnchor) {
                            Text(
                                text = "Hide",
                                fontSize = 11.sp,
                                color = Color(0xFF90A4AE),
                                modifier = Modifier
                                    .padding(start = 8.dp)
                                    .clickable { anchorExpanded = false },
                            )
                        }
                        BranchSwitcher(
                            branchIndex = item.branchIndex,
                            branchTotal = item.branchTotal,
                            parentId = item.parentId,
                            onSelectBranch = onSelectBranch,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }

                // Thinking stays open while it is running, then collapses to the faint row.
                val stillThinking = node.isGenerating && node.text.isBlank()
                var disclosure by remember(node.id) {
                    mutableStateOf(initialThinkingDisclosure(node.isGenerating, node.text))
                }
                val framed = disclosure.onFrame(node.isGenerating, node.text)
                if (framed != disclosure) disclosure = framed
                val thinkingOpen = stillThinking || disclosure.expanded
                if (!node.thinkingText.isNullOrBlank()) {
                    if (thinkingOpen) {
                        ThinkingBubble(
                            thinkingText = node.thinkingText!!,
                            initiallyExpanded = true,
                            isStillThinking = stillThinking,
                            bubbleId = "think_${node.id}",
                            speakerLabel = "Thinking Process",
                            expanded = true,
                            onToggleExpand = {
                                if (!stillThinking) disclosure = disclosure.toggle()
                            },
                        )
                    } else {
                        FaintChevronRow(
                            label = "Thinking Process",
                            contentDescription = "Show thinking",
                            onClick = { disclosure = disclosure.toggle() },
                        )
                    }
                }

                // Main Answer Content
                if (node.text.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(
                            topStart = 4.dp,
                            topEnd = 16.dp,
                            bottomStart = 16.dp,
                            bottomEnd = 16.dp,
                        ),
                        color = if (node.isError) Color(0xFF2D1B1B) else Color(0xFF212121),
                        contentColor = if (node.isError) Color(0xFFFF8A80) else MaterialTheme.colorScheme.onSurface,
                        border = if (node.isError) BorderStroke(1.dp, Color(0xFFEF5350).copy(alpha = 0.5f)) else null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            val cleanModelName = cleanRoute.ifBlank { "Assistant" }
                            val answerBody = when {
                                isAnchor -> hideRepeatedDisclosureHeading(node.text.trim(), "Context Memory Anchor")
                                !node.thinkingText.isNullOrBlank() -> hideRepeatedDisclosureHeading(node.text.trim(), "Thinking Process")
                                else -> node.text.trim()
                            }
                            MarkdownText(
                                markdown = answerBody,
                                baseTextColor = if (node.isError) Color(0xFFFF8A80) else MaterialTheme.colorScheme.onSurface,
                                fontSize = 14.sp,
                                bubbleId = "ai_${node.id}",
                                speakerLabel = cleanModelName,
                                latencyMs = node.latencyMs,
                                showMetrics = showMetrics,
                                imageSettingsJson = node.imageSettingsJson,
                            )
                        }
                    }

                    // Optional Performance Metrics Pill for text responses (images display metrics directly on card)
                    val isImageNode = node.text.contains("data:image/") || node.generatedImageUri != null
                    if (showMetrics && !node.isGenerating && node.latencyMs > 0L && !isImageNode) {
                        DisableSelection {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 4.dp, start = 2.dp),
                            ) {
                                val loadMs = node.loadDurationMs
                                val genMs = if (loadMs > 0L) (node.latencyMs - loadMs).coerceAtLeast(0L) else node.latencyMs
                                val tpsStr = if (node.tokensPerSec > 0f) " • ⚡ %.1f t/s".format(node.tokensPerSec) else ""
                                val metricsText = if (loadMs > 0L) {
                                    "Load: %.2fs • Gen: %.2fs%s".format(loadMs / 1000.0, genMs / 1000.0, tpsStr)
                                } else {
                                    "⏱️ %.2fs%s".format(genMs / 1000.0, tpsStr)
                                }
                                Text(
                                    text = metricsText,
                                    fontSize = 11.sp,
                                    color = Color(0xFF78909C),
                                    fontWeight = FontWeight.Normal,
                                )
                            }
                        }
                    }
                }
                // Live Load / Gen line. Same type style as the finished metrics.
                // The finished line stays hidden while this turn is generating.
                val showEmptyLoadingRow = node.isGenerating && node.text.isBlank() && node.thinkingText.isNullOrBlank()
                if (showEmptyLoadingRow || timerLabel != null) {
                    val isImage = cleanRoute.contains("image", ignoreCase = true) ||
                        cleanRoute.contains("diffusion", ignoreCase = true) ||
                        cleanRoute.contains("sdm", ignoreCase = true)
                    DisableSelection {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = if (showEmptyLoadingRow) {
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp)
                            } else {
                                Modifier.padding(top = 4.dp, start = 2.dp)
                            },
                        ) {
                            if (showEmptyLoadingRow) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = if (isImage) Color(0xFFFFB74D) else Color(0xFF29B6F6),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                EngagingStatusText(
                                    isImage = isImage,
                                    fontSize = 12.sp,
                                    color = Color(0xFFB0BEC5),
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (timerLabel != null) {
                                if (showEmptyLoadingRow) Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = timerLabel,
                                    fontSize = 11.sp,
                                    color = Color(0xFF78909C),
                                    fontWeight = FontWeight.Normal,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                // Action Bar below AI response (Copy, Speak/Replay when speakable text, Retry)
                if (!isAnchor && !node.isGenerating && node.text.isNotBlank()) {
                    val speakableText = remember(node.text, node.thinkingText, disclosure.expanded) {
                        val answerSource = if (node.thinkingText.isNullOrBlank()) {
                            node.text
                        } else {
                            hideRepeatedDisclosureHeading(node.text, "Thinking Process")
                        }
                        val answer = speakableTranscriptText(answerSource)
                        if (disclosure.expanded && !node.thinkingText.isNullOrBlank()) {
                            val thinkingBody = hideRepeatedDisclosureHeading(node.thinkingText!!, "Thinking Process")
                            val thinking = speakableTranscriptText(thinkingBody)
                            val cleanThinking = thinking.replace(Regex("""^(?i)\s*(?:thinking(?:\s+process)?|thoughts?)\s*[:\-–—.]*\s*"""), "").trim()
                            if (cleanThinking.isNotBlank()) "Thinking process. $cleanThinking. Answer. $answer" else answer
                        } else {
                            answer
                        }
                    }
                    val hasSpeakableText = speakableText.isNotBlank()
                    DisableSelection {
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            IconButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = ClipData.newPlainText("AI Response", node.text)
                                    clipboard.setPrimaryClip(clip)
                                    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy", tint = Color(0xFF9E9E9E), modifier = Modifier.size(15.dp))
                            }

                            if (hasSpeakableText) {
                                val isThisPlayback = ttsPlayingNodeId == node.id
                                val isPlayingThis = isThisPlayback && ttsPlaybackState == TtsPlaybackState.PLAYING
                                val isPausedThis = isThisPlayback && ttsPlaybackState == TtsPlaybackState.PAUSED
                                val isLoadingThis = isThisPlayback && ttsPlaybackState == TtsPlaybackState.LOADING
                                val speakTint = if (isThisPlayback && ttsPlaybackState != TtsPlaybackState.IDLE) {
                                    Color(0xFF29B6F6)
                                } else {
                                    Color(0xFF9E9E9E)
                                }
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .combinedClickable(
                                            onClick = { onSpeakToggle(node.id, speakableText) },
                                            onLongClick = { onSpeakRestart(node.id, speakableText) },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    when {
                                        isLoadingThis -> CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = speakTint,
                                        )

                                        isPlayingThis -> Icon(
                                            Icons.Default.Pause,
                                            contentDescription = "Pause playback",
                                            tint = speakTint,
                                            modifier = Modifier.size(16.dp),
                                        )

                                        isPausedThis -> Icon(
                                            Icons.Default.PlayArrow,
                                            contentDescription = "Resume playback",
                                            tint = speakTint,
                                            modifier = Modifier.size(16.dp),
                                        )

                                        else -> Icon(
                                            Icons.Default.VolumeUp,
                                            contentDescription = "Read aloud",
                                            tint = speakTint,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { onSpeakRestart(node.id, speakableText) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Replay,
                                        contentDescription = "Restart from beginning",
                                        tint = speakTint,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }

                            if (item.branchTotal > 1) {
                                BranchSwitcher(
                                    branchIndex = item.branchIndex,
                                    branchTotal = item.branchTotal,
                                    parentId = item.parentId,
                                    onSelectBranch = onSelectBranch,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                            }

                            IconButton(
                                onClick = { onRetry(node.id) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = "Retry", tint = Color(0xFF9E9E9E), modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Strip non-prose and formatting; leftover prose is speakable. */
internal fun speakableTranscriptText(raw: String): String = SpeechTextSanitizer.sanitizeForSpeech(raw)

@Composable
private fun FaintChevronRow(
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp)
            .alpha(0.45f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.ExpandMore,
            contentDescription = contentDescription,
            tint = Color(0xFF90A4AE),
            modifier = Modifier.size(14.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            color = Color(0xFF90A4AE),
        )
    }
}

@Composable
private fun BranchSwitcher(
    branchIndex: Int,
    branchTotal: Int,
    parentId: String?,
    onSelectBranch: (String?, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (branchTotal <= 1) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier,
    ) {
        IconButton(
            onClick = {
                if (branchIndex > 1) {
                    onSelectBranch(parentId, branchIndex - 2)
                }
            },
            enabled = branchIndex > 1,
            modifier = Modifier.size(24.dp),
        ) {
            Icon(
                Icons.Default.ChevronLeft,
                contentDescription = "Previous Branch",
                tint = if (branchIndex > 1) Color(0xFFB0BEC5) else Color(0xFF555555),
                modifier = Modifier.size(16.dp),
            )
        }

        Text(
            text = "$branchIndex/$branchTotal",
            fontSize = 11.sp,
            color = Color(0xFF9E9E9E),
        )

        IconButton(
            onClick = {
                if (branchIndex < branchTotal) {
                    onSelectBranch(parentId, branchIndex)
                }
            },
            enabled = branchIndex < branchTotal,
            modifier = Modifier.size(24.dp),
        ) {
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = "Next Branch",
                tint = if (branchIndex < branchTotal) Color(0xFFB0BEC5) else Color(0xFF555555),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}


/** Modality icon for an assistant bubble heading (ENG-02.8 chrome alignment). */
internal fun resolveAssistantBubbleModality(node: MessageNode): ParkingModality {
    if (node.generatedImageUri != null) return ParkingModality.IMAGE
    val body = node.text
    if (body.contains("data:image/") ||
        (body.contains("![") && (body.contains("](content:") || body.contains("](file:") || body.contains("](http")))
    ) {
        return ParkingModality.IMAGE
    }
    val route = node.route.orEmpty()
    ParkingModality.fromHubCode(route)?.let { return it }
    val lower = route.lowercase()
    return when {
        "image" in lower || "diffusion" in lower || "sdm" in lower || "stable diffusion" in lower ->
            ParkingModality.IMAGE
        "vision" in lower || "multimodal" in lower || "mmproj" in lower ->
            ParkingModality.VISION
        "whisper" in lower || lower.contains("(stt") ->
            ParkingModality.STT
        "tts" in lower || "piper" in lower || "vits" in lower ->
            ParkingModality.TTS
        else -> ParkingModality.TEXT
    }
}
