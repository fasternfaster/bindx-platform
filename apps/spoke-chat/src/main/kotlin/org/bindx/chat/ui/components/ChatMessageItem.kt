package org.bindx.chat.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.bindx.chat.audio.SpeechTextSanitizer
import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.data.DisplayMessage
import org.bindx.chat.data.InlineQuoteCodec
import org.bindx.chat.data.MessageNode
import org.bindx.chat.data.QuoteTextSegment
import org.bindx.chat.data.SearchHitFocus
import org.bindx.chat.data.SearchMatchKind
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.ToolRoundText
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.ui.LocalBackdropActive
import org.bindx.chat.ui.backdropFaintAlpha
import org.bindx.chat.ui.backdropIconShadow
import org.bindx.chat.ui.backdropSubtleColor
import org.bindx.chat.ui.backdropTextShadow
import org.bindx.chat.ui.statuschrome.ParkingModality
import org.bindx.chat.ui.components.mermaid.LocalMermaidErrorSink
import org.bindx.chat.ui.theme.LocalSpokeColors
import org.bindx.runtime.common.stats.LiveTokenRateWindow
import org.bindx.runtime.common.stats.TurnPhases
import org.bindx.runtime.common.ui.markdown.SearchHighlight
import org.bindx.runtime.common.ui.selection.ConversationalClipboardManager

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ChatMessageItem(
    item: DisplayMessage,
    onEditPrompt: (String, String) -> Unit, // (nodeId, originalText)
    onSelectBranch: (String?, Int) -> Unit, // (parentId, index)
    onSpeakToggle: (String, String) -> Unit, // (nodeId, text)
    onSpeakRestart: (String, String) -> Unit, // (nodeId, text)
    onRetry: (String) -> Unit, // (nodeId)
    onRequestModality: (String) -> Unit,
    onAdjustMaxTokens: (() -> Unit)? = null,
    onDisableThinking: (() -> Unit)? = null,
    onDismissThinkingWarning: (() -> Unit)? = null,
    onSuppressThinkingWarning: (() -> Unit)? = null,
    onUndoMemory: (String) -> Unit = {},
    memoryUndoTick: Int = 0,
    showMetrics: Boolean = false,
    verboseTranscript: Boolean = false,
    expandThinking: Boolean = false,
    ttsPlaybackState: TtsPlaybackState = TtsPlaybackState.IDLE,
    ttsPlayingNodeId: String? = null,
    activeTtsSpeed: Float = 1.0f,
    onOpenSpeedModal: ((String, String) -> Unit)? = null,
    extraToolTitles: Map<String, String> = emptyMap(),
    onMermaidError: (nodeId: String, error: String) -> Unit = { _, _ -> },
    searchFocus: SearchHitFocus? = null,
    modifier: Modifier = Modifier,
) {
    val node = item.node
    // Only a reply seen streaming in this session is auto-repaired; reloaded history is left alone.
    var sawGenerating by remember(node.id) { mutableStateOf(node.isGenerating) }
    if (node.isGenerating) sawGenerating = true
    val latestOnMermaidError by rememberUpdatedState(onMermaidError)
    // Errors can arrive while the reply is still streaming; hold the first one until generation finishes.
    var pendingMermaidError by remember(node.id) { mutableStateOf<String?>(null) }
    val mermaidSink: (String) -> Unit = remember(node.id) {
        { error -> if (sawGenerating && pendingMermaidError == null) pendingMermaidError = error }
    }
    val pendingError = pendingMermaidError
    LaunchedEffect(pendingError, node.isGenerating) {
        if (pendingError != null && !node.isGenerating) {
            latestOnMermaidError(node.id, pendingError)
        }
    }
    val isUser = node.sender == "USER"
    val context = LocalContext.current
    val spoke = LocalSpokeColors.current
    val backdropActive = LocalBackdropActive.current
    val itemBringIntoView = remember(node.id) { BringIntoViewRequester() }
    var innerScrolledNonce by remember(node.id) { mutableStateOf<Long?>(null) }

    LaunchedEffect(searchFocus?.nonce) {
        val focus = searchFocus ?: return@LaunchedEffect
        delay(120L)
        if (innerScrolledNonce != focus.nonce) {
            itemBringIntoView.bringIntoView()
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .bringIntoViewRequester(itemBringIntoView)
            .padding(vertical = 4.dp),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        if (isUser) {
            // USER MESSAGE BUBBLE
            val isUserHighlighted = searchFocus?.matchKind == SearchMatchKind.MESSAGE_TEXT &&
                searchFocus.query.isNotBlank()
            val userBubbleColor by animateColorAsState(
                targetValue = if (isUserHighlighted) spoke.userBubbleHighlight else spoke.userBubble,
                label = "userBubbleHighlightBg",
            )
            val userHighlightBorder by animateColorAsState(
                targetValue = if (isUserHighlighted) Color(0x88FFB74D) else Color.Transparent,
                label = "userBubbleHighlightBorder",
            )
            Surface(
                shape = RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomStart = 18.dp,
                    bottomEnd = 4.dp,
                ),
                color = userBubbleColor,
                border = if (isUserHighlighted) BorderStroke(1.dp, userHighlightBorder) else null,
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
                                    if (att.mimeType.startsWith("video/") && !att.uriString.isNullOrBlank()) {
                                        org.bindx.runtime.common.ui.chat.VideoAttachmentCard(
                                            uriString = att.uriString!!,
                                            name = att.name,
                                            progress = node.videoProgress,
                                        )
                                    } else if (isImage && isAvailable) {
                                        ImagePreviewCard(
                                            alt = "",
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
                                                .background(spoke.surfaceQuote, RoundedCornerShape(8.dp))
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                        ) {
                                            Icon(
                                                if (att.mimeType.startsWith("image/")) Icons.Default.Image else Icons.Default.Description,
                                                contentDescription = null,
                                                tint = spoke.accentCyan,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(att.name, color = spoke.userBubbleText, fontSize = 11.sp, maxLines = 1)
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
                    val renderedUserText = remember(taggedUserText, isUserHighlighted, searchFocus?.query) {
                        if (isUserHighlighted && searchFocus != null) {
                            SearchHighlight.highlight(taggedUserText, searchFocus.query)
                        } else {
                            taggedUserText
                        }
                    }
                    val userTextBringIntoView = remember(node.id, searchFocus?.nonce) { BringIntoViewRequester() }
                    var userTextLayout by remember(node.id, searchFocus?.nonce) { mutableStateOf<TextLayoutResult?>(null) }
                    if (isUserHighlighted && searchFocus != null) {
                        LaunchedEffect(searchFocus.nonce, searchFocus.query) {
                            withFrameNanos {}
                            delay(40L)
                            val layout = userTextLayout
                            val idx = layout?.let { SearchHighlight.firstMatchIndex(it.layoutInput.text.text, searchFocus.query) } ?: -1
                            if (layout != null && idx >= 0 && idx < layout.layoutInput.text.length) {
                                val box = layout.getBoundingBox(idx)
                                userTextBringIntoView.bringIntoView(
                                    Rect(
                                        left = 0f,
                                        top = (box.top - 140f).coerceAtLeast(0f),
                                        right = box.right.coerceAtLeast(1f),
                                        bottom = box.bottom + 140f,
                                    ),
                                )
                            } else {
                                userTextBringIntoView.bringIntoView()
                            }
                            innerScrolledNonce = searchFocus.nonce
                        }
                    }
                    if (node.quotes.isEmpty()) {
                        Text(
                            text = renderedUserText,
                            color = spoke.userBubbleText,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            onTextLayout = { if (isUserHighlighted) userTextLayout = it },
                            modifier = if (isUserHighlighted) Modifier.bringIntoViewRequester(userTextBringIntoView) else Modifier,
                        )
                    } else {
                        val segments = remember(node.id, node.text, node.quotes) {
                            InlineQuoteCodec.parseSegments(node.text, node.quotes)
                        }
                        val expandedQuotes = remember(node.id) { mutableStateMapOf<String, Boolean>() }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            for ((segIndex, seg) in segments.withIndex()) {
                                when (seg) {
                                    is QuoteTextSegment.Text -> {
                                        val cleanSeg = seg.value.trim()
                                        if (cleanSeg.isNotEmpty()) {
                                            val taggedSeg = remember(node.id, segIndex, cleanSeg) {
                                                ConversationalClipboardManager.tagBubbleText(
                                                    bubbleId = "user_${node.id}",
                                                    speakerLabel = "User",
                                                    text = cleanSeg,
                                                )
                                            }
                                            val renderedSeg = remember(taggedSeg, isUserHighlighted, searchFocus?.query) {
                                                if (isUserHighlighted && searchFocus != null) {
                                                    SearchHighlight.highlight(taggedSeg, searchFocus.query)
                                                } else {
                                                    taggedSeg
                                                }
                                            }
                                            Text(
                                                text = renderedSeg,
                                                color = spoke.userBubbleText,
                                                fontSize = 14.sp,
                                                lineHeight = 20.sp,
                                            )
                                        }
                                    }

                                    is QuoteTextSegment.Quote -> {
                                        val isExpanded = expandedQuotes[seg.quote.id] == true
                                        DisableSelection {
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = spoke.surfaceQuote,
                                                border = BorderStroke(1.dp, spoke.accentBlue.copy(alpha = 0.45f)),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .clickable { expandedQuotes[seg.quote.id] = !isExpanded },
                                            ) {
                                                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.FormatQuote,
                                                            contentDescription = null,
                                                            tint = spoke.accentCyan,
                                                            modifier = Modifier.size(13.dp),
                                                        )
                                                        Text(
                                                            text = seg.quote.preview(28),
                                                            color = spoke.userBubbleSecondaryText,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Medium,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.weight(1f, fill = false),
                                                        )
                                                        Icon(
                                                            imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                                            contentDescription = if (isExpanded) "Collapse quote" else "Expand quote",
                                                            tint = spoke.accentCyan,
                                                            modifier = Modifier.size(14.dp),
                                                        )
                                                    }
                                                    if (isExpanded) {
                                                        Text(
                                                            text = seg.quote.text,
                                                            color = spoke.userBubbleText,
                                                            fontSize = 12.sp,
                                                            lineHeight = 17.sp,
                                                            modifier = Modifier.padding(top = 4.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Read: ticks from the end of a real load (or from Send) until generation starts, then the engine's
            // own tokens, time and rate replace it. Performance metrics off hides it, like the reply's line.
            val finishedRead = TurnPhases.readFinishedLabel(node.promptTokens, node.prefillMs)
            val readTicking = showMetrics && node.bubbleTurnLive && node.bubbleWaitStartedAtMs > 0L && finishedRead == null
            var readNowMs by remember(node.id, node.bubbleWaitStartedAtMs, node.bubbleReadStartedAtMs, node.bubbleGenerateStartedAtMs) {
                mutableStateOf(System.currentTimeMillis())
            }
            LaunchedEffect(readTicking, node.bubbleWaitStartedAtMs, node.bubbleReadStartedAtMs, node.bubbleGenerateStartedAtMs) {
                if (!readTicking) return@LaunchedEffect
                while (true) {
                    readNowMs = System.currentTimeMillis()
                    delay(100)
                }
            }
            val prefillLine = userTurnMetricsLine(showMetrics, finishedRead) {
                if (readTicking) TurnPhases.readLabel(node.bubbleTimerMarks(), readNowMs) else null
            }
            if (prefillLine != null) {
                Text(
                    text = prefillLine,
                    fontSize = 11.sp,
                    color = backdropSubtleColor(backdropActive, spoke.textMuted, Color(0xFFCFD8DC)),
                    style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
                    modifier = Modifier.padding(top = 2.dp, end = 4.dp),
                )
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

                    if (ttsPlayingNodeId == node.id && ttsPlaybackState != TtsPlaybackState.IDLE) {
                        IconButton(
                            onClick = { onSpeakToggle(node.id, node.text) },
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(
                                Icons.Default.Stop,
                                contentDescription = "Stop speaking selection",
                                tint = Color(0xFF29B6F6),
                                modifier = Modifier
                                    .size(14.dp)
                                    .backdropIconShadow(backdropActive),
                            )
                        }
                    }

                    IconButton(
                        onClick = { onEditPrompt(node.id, node.text) },
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Edit Prompt to Branch",
                            tint = backdropSubtleColor(backdropActive, spoke.iconMuted, Color(0xFFE0E0E0)),
                            modifier = Modifier
                                .size(14.dp)
                                .backdropIconShadow(backdropActive),
                        )
                    }
                }
            }
        } else {
            // ASSISTANT MESSAGE
            val waitStartedAtMs = node.bubbleWaitStartedAtMs
            val readStartedAtMs = node.bubbleReadStartedAtMs
            val generateStartedAtMs = node.bubbleGenerateStartedAtMs
            val timerRunning = node.isGenerating && waitStartedAtMs > 0L
            val workLive = node.isGenerating && node.workStartedAtMs > 0L
            val clockRunning = timerRunning || workLive
            val latestTokens = rememberUpdatedState(node.bubbleTokensSent)
            val rateWindow = remember(node.id, waitStartedAtMs, readStartedAtMs, generateStartedAtMs) {
                LiveTokenRateWindow()
            }
            var liveTps by remember(node.id, waitStartedAtMs, readStartedAtMs, generateStartedAtMs) {
                mutableStateOf<Float?>(null)
            }
            var sample by remember(node.id, waitStartedAtMs, readStartedAtMs, generateStartedAtMs) {
                mutableStateOf(
                    TurnPhases.nextSample(null, System.currentTimeMillis(), latestTokens.value),
                )
            }
            LaunchedEffect(clockRunning, waitStartedAtMs, readStartedAtMs, generateStartedAtMs, node.workStartedAtMs) {
                if (!clockRunning) return@LaunchedEffect
                var previous = sample
                while (true) {
                    val nowMs = System.currentTimeMillis()
                    val tokens = latestTokens.value
                    previous = TurnPhases.nextSample(previous, nowMs, tokens)
                    sample = previous
                    if (generateStartedAtMs > 0L) {
                        rateWindow.record(nowMs, tokens)
                        liveTps = rateWindow.currentRateTps()
                    }
                    delay(100)
                }
            }
            val timerLabel = if (timerRunning) {
                TurnPhases.assistantLabel(
                    node.bubbleTimerMarks(),
                    sample.nowMs,
                    sample.tokensSent,
                    liveTokensPerSec = liveTps,
                )
            } else {
                null
            }
            val rawRoute = node.route ?: "Assistant"
            val cleanRoute = rawRoute
                .substringBefore(" | Gen:") // IMG-01.2.1: progress belongs in bubble, not model title
                .replace("(Local CPU)", "• CPU")
                .replace("(Local NPU)", "• NPU")
                .replace("(Local)", "")
                .replace("Local ", "")
                .trim()
            val isAnchor = node.route == "Context Memory Anchor"
            var anchorExpanded by remember(node.id) { mutableStateOf(false) }
            LaunchedEffect(searchFocus?.nonce) {
                if (searchFocus != null && isAnchor) anchorExpanded = true
            }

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
                // Header: modality icon + route. A web tool adds the amber chip on this reply.
                val bubbleModality = resolveAssistantBubbleModality(node)
                val leftThePhone = node.usedWeb || node.toolRounds.any { SpokeTools.leavesPhone(it.name) }
                DisableSelection {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .padding(bottom = 4.dp)
                            .then(if (isAnchor) Modifier.fillMaxWidth() else Modifier),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = spoke.assistantAvatarBg,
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
                            color = backdropSubtleColor(backdropActive, spoke.textMuted, Color(0xFFCFD8DC)),
                            style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = isAnchor),
                        )
                        if (leftThePhone) {
                            Spacer(modifier = Modifier.width(6.dp))
                            val isCloudTurn = node.isCloudTurn || cleanRoute.contains("☁")
                            val webToolLabels = node.toolRounds
                                .filter { SpokeTools.leavesPhone(it.name) }
                                .map { ToolRoundText.title(it.name, extraToolTitles) }
                                .distinct()
                            WebLeftChip(
                                isCloudTurn = isCloudTurn,
                                webToolLabels = webToolLabels,
                            )
                        }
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
                    }
                }

                val hasWork = node.toolRounds.isNotEmpty() ||
                    node.workStartedAtMs > 0L ||
                    node.workDurationMs > 0L ||
                    !node.liveToolName.isNullOrBlank()
                val collapseWork = !verboseTranscript && hasWork
                var workOpen by remember(node.id) { mutableStateOf(false) }
                var heldProgress by remember(node.id) { mutableStateOf(HeldProgress()) }
                val liveTool = !node.liveToolName.isNullOrBlank()
                val disclosureAnswer = if (answerHidesThinking(node.text)) node.text else ""
                val stillThinking = node.isGenerating && disclosureAnswer.isBlank() && !liveTool
                var disclosure by remember(node.id, expandThinking) {
                    mutableStateOf(initialThinkingDisclosure(expandThinking))
                }
                LaunchedEffect(searchFocus?.nonce) {
                    val kind = searchFocus?.matchKind ?: return@LaunchedEffect
                    if (kind == SearchMatchKind.FINAL_THINKING ||
                        kind == SearchMatchKind.TOOL_ROUND_THINKING ||
                        kind == SearchMatchKind.TOOL_ROUND_PREFACE ||
                        kind == SearchMatchKind.TOOL_ROUND_DETAIL
                    ) {
                        workOpen = true
                    }
                    if (kind == SearchMatchKind.FINAL_THINKING) {
                        disclosure = ThinkingDisclosure(expanded = true)
                    }
                }
                val isFinalThinkingMatch = searchFocus?.matchKind == SearchMatchKind.FINAL_THINKING &&
                    searchFocus.query.isNotBlank()
                val showFinalThought = !node.thinkingText.isNullOrBlank()
                val showThoughtsOutside = collapseWork && expandThinking
                val showThoughtsInTrail = !collapseWork || (workOpen && !expandThinking)

                if (showThoughtsOutside) {
                    node.toolRounds.forEachIndexed { index, round ->
                        if (round.thinking.isNotBlank()) {
                            val isRoundThinkingMatch = searchFocus?.matchKind == SearchMatchKind.TOOL_ROUND_THINKING &&
                                searchFocus.query.isNotBlank() &&
                                (searchFocus.toolRoundId == round.id || searchFocus.toolRoundIndex == index)
                            key("round_think_${node.id}_$index") {
                                RoundThought(
                                    thinkingText = round.thinking,
                                    bubbleId = "think_${node.id}_$index",
                                    durationMs = round.genMs,
                                    expandByDefault = true,
                                    nowMs = sample.nowMs,
                                    forceExpandNonce = if (isRoundThinkingMatch) searchFocus?.nonce else null,
                                    highlightQuery = if (isRoundThinkingMatch) searchFocus?.query else null,
                                    highlightNonce = if (isRoundThinkingMatch) searchFocus?.nonce ?: 0L else 0L,
                                    onHighlightScrolled = { innerScrolledNonce = it },
                                )
                            }
                        }
                    }
                    if (showFinalThought) {
                        ThoughtBlock(
                            thinkingText = node.thinkingText!!,
                            bubbleId = "think_${node.id}_live",
                            stillThinking = stillThinking,
                            durationMs = node.thinkingMs,
                            expanded = disclosure.expanded,
                            nowMs = sample.nowMs,
                            onToggle = { disclosure = disclosure.toggle() },
                            highlightQuery = if (isFinalThinkingMatch) searchFocus?.query else null,
                            highlightNonce = if (isFinalThinkingMatch) searchFocus?.nonce ?: 0L else 0L,
                            onHighlightScrolled = { innerScrolledNonce = it },
                        )
                    }
                }

                if (collapseWork) {
                    val liveWork = node.isGenerating && node.workStartedAtMs > 0L
                    val workMs = if (liveWork) {
                        (sample.nowMs - node.workStartedAtMs).coerceAtLeast(0L)
                    } else {
                        node.workDurationMs
                    }
                    FaintChevronRow(
                        label = if (liveWork) "Working" else "Worked",
                        contentDescription = if (workOpen) "Hide working steps" else "Show working steps",
                        onClick = { workOpen = !workOpen },
                        trailing = if (workMs > 0L) TurnPhases.seconds(workMs) else null,
                        expanded = workOpen,
                    )
                    if (liveWork && !workOpen) {
                        val preface = if (liveTool && answerHidesThinking(node.text)) node.text else null
                        val entries = progressEntries(
                            rounds = node.toolRounds,
                            liveThinking = node.thinkingText,
                            thinkingMs = node.thinkingMs,
                            stillThinking = stillThinking,
                            liveToolName = node.liveToolName,
                            liveToolArguments = node.liveToolArguments,
                            livePreface = preface,
                            includeThinking = !expandThinking,
                            extraToolTitles = extraToolTitles,
                        )
                        val nextProgress = advanceProgress(heldProgress, entries, sample.nowMs)
                        SideEffect {
                            if (nextProgress != heldProgress) heldProgress = nextProgress
                        }
                        nextProgress.lines.forEach { line ->
                            Text(
                                text = line,
                                color = backdropSubtleColor(backdropActive, LocalSpokeColors.current.textSecondary, Color(0xFFE0E0E0)),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
                                modifier = Modifier.padding(start = 20.dp, top = 2.dp),
                            )
                        }
                    }
                }
                if (node.isGenerating && org.bindx.chat.tools.CanvasStreamExtractor.isCanvasDraftTool(node.liveToolName)) {
                    LiveCanvasDraftCard(
                        toolName = node.liveToolName!!,
                        rawArguments = node.liveToolArguments.orEmpty(),
                    )
                }

                if (!collapseWork || workOpen) {
                    node.toolRounds.forEachIndexed { index, round ->
                        val isRoundMatch = searchFocus != null &&
                            searchFocus.query.isNotBlank() &&
                            (searchFocus.toolRoundId == round.id || searchFocus.toolRoundIndex == index)
                        val isRoundThinkingMatch = isRoundMatch && searchFocus?.matchKind == SearchMatchKind.TOOL_ROUND_THINKING
                        val isPrefaceMatch = isRoundMatch && searchFocus?.matchKind == SearchMatchKind.TOOL_ROUND_PREFACE
                        val isDetailMatch = isRoundMatch && searchFocus?.matchKind == SearchMatchKind.TOOL_ROUND_DETAIL
                        key("round_${node.id}_${index}_$memoryUndoTick") {
                            if (showThoughtsInTrail && round.thinking.isNotBlank()) {
                                RoundThought(
                                    thinkingText = round.thinking,
                                    bubbleId = "think_${node.id}_$index",
                                    durationMs = round.genMs,
                                    expandByDefault = expandThinking,
                                    nowMs = sample.nowMs,
                                    forceExpandNonce = if (isRoundThinkingMatch) searchFocus?.nonce else null,
                                    highlightQuery = if (isRoundThinkingMatch) searchFocus?.query else null,
                                    highlightNonce = if (isRoundThinkingMatch) searchFocus?.nonce ?: 0L else 0L,
                                    onHighlightScrolled = { innerScrolledNonce = it },
                                )
                            }
                            ToolRoundBlock(
                                round = round,
                                showRead = index > 0,
                                showMetrics = showMetrics,
                                extraToolTitles = extraToolTitles,
                                onUndoMemory = { onUndoMemory(round.id) },
                                forceExpandNonce = if (isDetailMatch) searchFocus?.nonce else null,
                                highlightQuery = if (isPrefaceMatch || isDetailMatch) searchFocus?.query else null,
                                highlightNonce = if (isPrefaceMatch || isDetailMatch) searchFocus?.nonce ?: 0L else 0L,
                                highlightPreface = isPrefaceMatch,
                                highlightDetail = isDetailMatch,
                                onHighlightScrolled = { innerScrolledNonce = it },
                            )
                        }
                    }
                    if (showFinalThought && showThoughtsInTrail) {
                        ThoughtBlock(
                            thinkingText = node.thinkingText!!,
                            bubbleId = "think_${node.id}_live",
                            stillThinking = stillThinking,
                            durationMs = node.thinkingMs,
                            expanded = disclosure.expanded,
                            nowMs = sample.nowMs,
                            onToggle = { disclosure = disclosure.toggle() },
                            highlightQuery = if (isFinalThinkingMatch) searchFocus?.query else null,
                            highlightNonce = if (isFinalThinkingMatch) searchFocus?.nonce ?: 0L else 0L,
                            onHighlightScrolled = { innerScrolledNonce = it },
                        )
                    }
                }

                val memoryCards = remember(node.toolRounds, memoryUndoTick) {
                    promotedMemoryWrittenCards(node.toolRounds)
                }
                if (memoryCards.isNotEmpty()) {
                    DisableSelection {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp),
                        ) {
                            for (card in memoryCards) {
                                key("mem_${node.id}_${card.roundId}_$memoryUndoTick") {
                                    MemoryWrittenCard(
                                        model = card,
                                        onUndo = { onUndoMemory(card.roundId) },
                                    )
                                }
                            }
                        }
                    }
                }

                val webSearchSources = remember(node.toolRounds) {
                    parseWebSearchSources(node.toolRounds)
                }
                val webSearchQueries = remember(node.toolRounds) {
                    parseWebSearchQueries(node.toolRounds)
                }
                if (webSearchSources.isNotEmpty()) {
                    key("web_search_${node.id}") {
                        WebSearchBubble(
                            sources = webSearchSources,
                            queries = webSearchQueries,
                        )
                    }
                }

                // Main Answer Content
                if (node.text.isNotBlank()) {
                    val bubbleShape = RoundedCornerShape(
                        topStart = 4.dp,
                        topEnd = 16.dp,
                        bottomStart = 16.dp,
                        bottomEnd = 16.dp,
                    )
                    val isAnswerHighlighted = searchFocus?.matchKind == SearchMatchKind.MESSAGE_TEXT &&
                        searchFocus.query.isNotBlank()
                    val bubbleColor by animateColorAsState(
                        targetValue = when {
                            node.isError -> spoke.accentRedContainer
                            isAnswerHighlighted -> spoke.accentAmberContainer
                            else -> spoke.surfaceCard
                        },
                        label = "answerBubbleHighlightBg",
                    )
                    val answerHighlightBorder by animateColorAsState(
                        targetValue = if (isAnswerHighlighted) Color(0x88FFB74D) else Color.Transparent,
                        label = "answerBubbleHighlightBorder",
                    )
                    val bubbleContentColor = if (node.isError) spoke.accentRed else spoke.textPrimary
                    val openInCanvasNode = LocalOpenInCanvasNodeAction.current
                    CompositionLocalProvider(
                        LocalContentColor provides bubbleContentColor,
                        LocalOpenInCanvasAction provides openInCanvasNode?.let { fn -> { html -> fn(html, node.id) } },
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(bubbleColor, bubbleShape)
                                .then(
                                    when {
                                        node.isError -> Modifier.border(1.dp, spoke.accentRed.copy(alpha = 0.5f), bubbleShape)
                                        isAnswerHighlighted -> Modifier.border(1.dp, answerHighlightBorder, bubbleShape)
                                        !spoke.isDark -> Modifier.border(1.dp, spoke.borderSubtle, bubbleShape)
                                        else -> Modifier
                                    },
                                )
                                .padding(14.dp),
                        ) {
                            val cleanModelName = cleanRoute.ifBlank { "Assistant" }
                            val answerBody = when {
                                isAnchor -> hideRepeatedDisclosureHeading(node.text.trim(), "Context Memory Anchor")
                                !node.thinkingText.isNullOrBlank() -> hideRepeatedDisclosureHeading(node.text.trim(), "Thinking Process")
                                else -> node.text.trim()
                            }
                            CompositionLocalProvider(LocalMermaidErrorSink provides mermaidSink) {
                                MarkdownText(
                                    markdown = answerBody,
                                    baseTextColor = if (node.isError) spoke.accentRed else spoke.textPrimary,
                                    fontSize = 14.sp,
                                    bubbleId = "ai_${node.id}",
                                    speakerLabel = cleanModelName,
                                    latencyMs = node.latencyMs,
                                    showMetrics = showMetrics,
                                    imageSettingsJson = node.imageSettingsJson,
                                    highlightQuery = if (isAnswerHighlighted) searchFocus?.query else null,
                                    highlightNonce = if (isAnswerHighlighted) searchFocus?.nonce ?: 0L else 0L,
                                    onHighlightScrolled = { innerScrolledNonce = it },
                                )
                            }
                        }
                    }

                    // A reply that stopped at the max-token cap is cut off. Say so whether or not metrics are on.
                    if (!node.isGenerating && !node.isError && node.finishReason == ConversationEngine.FINISH_LENGTH) {
                        DisableSelection {
                            Column(modifier = Modifier.padding(top = 4.dp, start = 2.dp)) {
                                Text(
                                    text = TurnPhases.LENGTH_NOTICE,
                                    fontSize = 11.sp,
                                    color = spoke.accentAmber,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (onAdjustMaxTokens != null) {
                                    TextButton(
                                        onClick = onAdjustMaxTokens,
                                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                                    ) {
                                        Text(
                                            text = "Adjust in Tuning",
                                            fontSize = 11.sp,
                                            color = spoke.accentBlue,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // If the template claimed thinking support and thinking was enabled, yet the model emitted no reasoning,
                    // surface a hint with a deep link to disable thinking in Hub Model Tuning, plus dismiss/suppress actions.
                    if (!node.isGenerating && !node.isError && node.thinkingExpectedButEmpty) {
                        DisableSelection {
                            Column(modifier = Modifier.padding(top = 4.dp, start = 2.dp)) {
                                Text(
                                    text = "Thinking was enabled, but this model produced no reasoning.",
                                    fontSize = 11.sp,
                                    color = spoke.accentAmber,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (onDisableThinking != null || onDismissThinkingWarning != null || onSuppressThinkingWarning != null) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        if (onDisableThinking != null) {
                                            TextButton(
                                                onClick = onDisableThinking,
                                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                                            ) {
                                                Text(
                                                    text = "Disable in Tuning",
                                                    fontSize = 11.sp,
                                                    color = spoke.accentBlue,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                        }
                                        if (onDismissThinkingWarning != null) {
                                            TextButton(
                                                onClick = onDismissThinkingWarning,
                                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                                            ) {
                                                Text(
                                                    text = "Dismiss",
                                                    fontSize = 11.sp,
                                                    color = spoke.textSecondary,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                            }
                                        }
                                        if (onSuppressThinkingWarning != null) {
                                            TextButton(
                                                onClick = onSuppressThinkingWarning,
                                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                                            ) {
                                                Text(
                                                    text = "Don't warn again",
                                                    fontSize = 11.sp,
                                                    color = spoke.textSecondary,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                }
                val promotedImages = remember(
                    node.toolRounds,
                    collapseWork,
                    workOpen,
                    node.text,
                    node.generatedImageUri,
                    extraToolTitles,
                ) {
                    promotedGeneratedImages(
                        rounds = node.toolRounds,
                        collapseWork = collapseWork,
                        workOpen = workOpen,
                        answerText = node.text,
                        nodeGeneratedImageUri = node.generatedImageUri,
                        extraToolTitles = extraToolTitles,
                    )
                }
                if (promotedImages.isNotEmpty()) {
                    DisableSelection {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = if (node.text.isNotBlank()) 6.dp else 0.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (img in promotedImages) {
                                key("promoted_img_${node.id}_${img.roundId}_${img.uri}") {
                                    ImagePreviewCard(
                                        alt = img.caption,
                                        url = img.uri,
                                        latencyMs = node.latencyMs,
                                        showMetrics = showMetrics,
                                    )
                                }
                            }
                        }
                    }
                }
                val chatCanvasRevisions = LocalCanvasRevisions.current
                val fullscreenHtmlHost = org.bindx.runtime.common.ui.html.LocalFullscreenHtmlPreviewHost.current
                val nodeCanvasVersions = remember(node.canvasVersions, chatCanvasRevisions, node.id) {
                    node.canvasVersions.ifEmpty {
                        chatCanvasRevisions.filter { it.messageId == node.id }.map { it.version }
                    }
                }
                if (nodeCanvasVersions.isNotEmpty() && chatCanvasRevisions.isNotEmpty()) {
                    val latestCanvasVersion = chatCanvasRevisions.last().version
                    val nodeLatestVersion = nodeCanvasVersions.max()
                    DisableSelection {
                        if (nodeLatestVersion == latestCanvasVersion) {
                            CanvasPreviewCard(
                                revisions = chatCanvasRevisions,
                                initialVersion = nodeLatestVersion,
                                initialAutoPreview = node.canvasSmokeClean,
                                onOpenFullscreen = { revs, idx -> fullscreenHtmlHost?.openCanvas(revs, idx) },
                                previewId = "canvas_promoted_${node.id}_v$nodeLatestVersion",
                            )
                        } else {
                            CanvasVersionChip(
                                version = nodeLatestVersion,
                                revisions = chatCanvasRevisions,
                                onOpenFullscreen = { revs, idx -> fullscreenHtmlHost?.openCanvas(revs, idx) },
                            )
                        }
                    }
                }
                val continuationRead = if (showMetrics && node.toolRounds.isNotEmpty()) {
                    TurnPhases.readFinishedLabel(node.promptTokens, node.prefillMs)
                } else {
                    null
                }
                if (continuationRead != null) {
                    DisableSelection {
                        Text(
                            text = continuationRead,
                            fontSize = 11.sp,
                            color = backdropSubtleColor(backdropActive, spoke.textMuted, Color(0xFFCFD8DC)),
                            style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
                            modifier = Modifier.padding(top = 4.dp, start = 2.dp),
                        )
                    }
                }
                // Optional Performance Metrics Pill for text responses (images display metrics directly on card)
                val isImageNode = node.text.contains("data:image/") || node.generatedImageUri != null
                if (node.text.isNotBlank() && showMetrics && !node.isGenerating && node.latencyMs > 0L && !isImageNode) {
                    DisableSelection {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 4.dp, start = 2.dp),
                        ) {
                            val metricsText = TurnPhases.finishedLabel(
                                node.loadDurationMs,
                                node.latencyMs,
                                node.tokensPerSec,
                                node.finishReason,
                                lead = if (node.apiTimings) "TTFT" else "Load",
                            )
                            Text(
                                text = metricsText,
                                fontSize = 11.sp,
                                color = backdropSubtleColor(backdropActive, spoke.textMuted, Color(0xFFCFD8DC)),
                                fontWeight = FontWeight.Normal,
                                style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
                            )
                        }
                    }
                }
                val workedLabel = if (!collapseWork && !node.isGenerating && node.workDurationMs > 0L) {
                    "Worked: ${TurnPhases.seconds(node.workDurationMs)}"
                } else {
                    null
                }
                val workingLabel = if (!collapseWork && node.isGenerating && node.workStartedAtMs > 0L) {
                    "Working: ${TurnPhases.seconds((sample.nowMs - node.workStartedAtMs).coerceAtLeast(0L))}"
                } else {
                    null
                }
                val liveClock = listOfNotNull(timerLabel, workingLabel).joinToString(" • ").ifBlank { null }
                // Live Load / Gen line. Same type style as the finished metrics.
                // The finished line stays hidden while this turn is generating.
                val showEmptyLoadingRow = node.isGenerating && node.text.isBlank() && node.thinkingText.isNullOrBlank()
                val emptyRowLabel = if (showEmptyLoadingRow) {
                    listOfNotNull(node.bubbleStatusLabel?.takeIf { it.isNotBlank() }, liveClock)
                        .joinToString(" • ")
                        .ifBlank { null }
                } else {
                    liveClock
                }
                if (showEmptyLoadingRow || emptyRowLabel != null) {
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
                            }
                            if (emptyRowLabel != null) {
                                if (showEmptyLoadingRow) Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = emptyRowLabel,
                                    fontSize = 11.sp,
                                    color = backdropSubtleColor(backdropActive, spoke.textMuted, Color(0xFFCFD8DC)),
                                    fontWeight = FontWeight.Normal,
                                    maxLines = 1,
                                    style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
                                )
                            }
                        }
                    }
                }
                if (workedLabel != null) {
                    DisableSelection {
                        Text(
                            text = workedLabel,
                            fontSize = 11.sp,
                            color = backdropSubtleColor(backdropActive, spoke.textMuted, Color(0xFFCFD8DC)),
                            style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
                            modifier = Modifier.padding(top = 4.dp, start = 2.dp),
                        )
                    }
                }

                // Copy, branch, and retry wait until the turn finishes.
                // Speaker and restart show as soon as the reply has speakable text, including mid-generation.
                val speakableText = remember(
                    node.isGenerating,
                    if (node.isGenerating) "" else node.text,
                    if (node.isGenerating) null else node.thinkingText,
                    disclosure.expanded,
                ) {
                    if (node.isGenerating) "" else computeSpeakableText(node, disclosure.expanded)
                }
                val hasSpeakableText = if (node.isGenerating) {
                    node.text.isNotBlank() &&
                        (speakableTranscriptText(node.text.take(256)).isNotBlank() ||
                            (node.text.length > 256 && speakableTranscriptText(node.text).isNotBlank()))
                } else {
                    speakableText.isNotBlank()
                }
                val showFinishedActions = !isAnchor && !node.isGenerating && node.text.isNotBlank()
                val showLiveSpeak = liveReplySpeakVisible(isAnchor, node.isGenerating, node.text) && hasSpeakableText
                if (showFinishedActions || showLiveSpeak) {
                    val copyResponse = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("AI Response", MarkdownCopyFormatter.toPlainText(node.text))
                        clipboard.setPrimaryClip(clip)
                        Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                    }
                    val copyFormattedResponse = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("AI Response (Markdown)", MarkdownCopyFormatter.toFormattedMarkdown(node.text))
                        clipboard.setPrimaryClip(clip)
                        Toast.makeText(context, "Copied formatted Markdown", Toast.LENGTH_SHORT).show()
                    }
                    val isThisPlayback = ttsPlayingNodeId == node.id
                    val isPlayingThis = isThisPlayback && ttsPlaybackState == TtsPlaybackState.PLAYING
                    val isPausedThis = isThisPlayback && ttsPlaybackState == TtsPlaybackState.PAUSED
                    val isLoadingThis = isThisPlayback && ttsPlaybackState == TtsPlaybackState.LOADING
                    val playbackActive = isThisPlayback && ttsPlaybackState != TtsPlaybackState.IDLE
                    val speakTint = if (playbackActive) {
                        spoke.accentBlue
                    } else {
                        backdropSubtleColor(backdropActive, spoke.iconMuted, Color(0xFFE0E0E0))
                    }
                    DisableSelection {
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (showFinishedActions) {
                                IconButton(
                                    onClick = copyResponse,
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        Icons.Default.ContentCopy,
                                        contentDescription = "Copy",
                                        tint = backdropSubtleColor(backdropActive, spoke.iconMuted, Color(0xFFE0E0E0)),
                                        modifier = Modifier
                                            .size(15.dp)
                                            .backdropIconShadow(backdropActive),
                                    )
                                }
                            }

                            if (hasSpeakableText) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .combinedClickable(
                                            onClick = {
                                                val spoken = if (node.isGenerating) computeSpeakableText(node, disclosure.expanded) else speakableText
                                                onSpeakToggle(node.id, spoken)
                                            },
                                            onLongClick = {
                                                val spoken = if (node.isGenerating) computeSpeakableText(node, disclosure.expanded) else speakableText
                                                onSpeakRestart(node.id, spoken)
                                            },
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
                                            modifier = Modifier
                                                .size(16.dp)
                                                .backdropIconShadow(backdropActive),
                                        )

                                        isPausedThis -> Icon(
                                            Icons.Default.PlayArrow,
                                            contentDescription = "Resume playback",
                                            tint = speakTint,
                                            modifier = Modifier
                                                .size(16.dp)
                                                .backdropIconShadow(backdropActive),
                                        )

                                        else -> Icon(
                                            Icons.AutoMirrored.Filled.VolumeUp,
                                            contentDescription = "Read aloud",
                                            tint = speakTint,
                                            modifier = Modifier
                                                .size(16.dp)
                                                .backdropIconShadow(backdropActive),
                                        )
                                    }
                                }
                                if (playbackActive) {
                                    Box(
                                        modifier = Modifier
                                            .height(28.dp)
                                            .clickable {
                                                val spoken = if (node.isGenerating) computeSpeakableText(node, disclosure.expanded) else speakableText
                                                onOpenSpeedModal?.invoke(node.id, spoken)
                                            }
                                            .padding(horizontal = 4.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = org.bindx.runtime.common.ui.TtsRuleOptions.formatSpeedLabel(activeTtsSpeed),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = speakTint,
                                            modifier = Modifier.backdropIconShadow(backdropActive),
                                        )
                                    }
                                }
                                if (speakRestartVisible(showLiveSpeak, playbackActive)) {
                                    IconButton(
                                        onClick = {
                                            val spoken = if (node.isGenerating) computeSpeakableText(node, disclosure.expanded) else speakableText
                                            onSpeakRestart(node.id, spoken)
                                        },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Replay,
                                            contentDescription = "Restart from beginning",
                                            tint = speakTint,
                                            modifier = Modifier
                                                .size(16.dp)
                                                .backdropIconShadow(backdropActive),
                                        )
                                    }
                                }
                            }

                            if (showFinishedActions && item.branchTotal > 1) {
                                BranchSwitcher(
                                    branchIndex = item.branchIndex,
                                    branchTotal = item.branchTotal,
                                    parentId = item.parentId,
                                    onSelectBranch = onSelectBranch,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                            }

                            if (showFinishedActions) {
                                IconButton(
                                    onClick = { onRetry(node.id) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Refresh,
                                        contentDescription = "Retry",
                                        tint = backdropSubtleColor(backdropActive, spoke.iconMuted, Color(0xFFE0E0E0)),
                                        modifier = Modifier
                                            .size(16.dp)
                                            .backdropIconShadow(backdropActive),
                                    )
                                }
                                val reportAppVersion = remember(context) {
                                    runCatching {
                                        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
                                    }.getOrDefault("1.0")
                                }
                                org.bindx.runtime.common.ui.report.AiContentReportOverflowButton(
                                    appId = "org.bindx.chat",
                                    appVersion = reportAppVersion,
                                    modelId = cleanRoute.ifBlank { "Assistant" },
                                    modality = if (node.generatedImageUri != null) "IMAGE_GEN" else "TEXT_LLM",
                                    responseSnippet = node.text,
                                    iconTint = backdropSubtleColor(backdropActive, spoke.iconMuted, Color(0xFFE0E0E0)),
                                    buttonSize = 28.dp,
                                    iconSize = 16.dp,
                                    extraItems = { dismiss ->
                                        DropdownMenuItem(
                                            text = { Text("Copy") },
                                            leadingIcon = {
                                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                            },
                                            onClick = {
                                                dismiss()
                                                copyResponse()
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Copy formatted") },
                                            leadingIcon = {
                                                Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                                            },
                                            onClick = {
                                                dismiss()
                                                copyFormattedResponse()
                                            },
                                        )
                                        if (hasSpeakableText) {
                                            val speakLabel = when {
                                                isPlayingThis -> "Pause playback"
                                                isPausedThis -> "Resume playback"
                                                else -> "Read aloud"
                                            }
                                            val speakIcon = when {
                                                isPlayingThis -> Icons.Default.Pause
                                                isPausedThis -> Icons.Default.PlayArrow
                                                else -> Icons.AutoMirrored.Filled.VolumeUp
                                            }
                                            DropdownMenuItem(
                                                text = { Text(speakLabel) },
                                                leadingIcon = {
                                                    Icon(speakIcon, contentDescription = null, modifier = Modifier.size(18.dp))
                                                },
                                                onClick = {
                                                    dismiss()
                                                    onSpeakToggle(node.id, speakableText)
                                                },
                                            )
                                            if (speakRestartVisible(showLiveSpeak, playbackActive)) {
                                                DropdownMenuItem(
                                                    text = { Text("Restart playback") },
                                                    leadingIcon = {
                                                        Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    },
                                                    onClick = {
                                                        dismiss()
                                                        onSpeakRestart(node.id, speakableText)
                                                    },
                                                )
                                            }
                                            if (playbackActive) {
                                                DropdownMenuItem(
                                                    text = {
                                                        Text("Playback speed (${org.bindx.runtime.common.ui.TtsRuleOptions.formatSpeedLabel(activeTtsSpeed)})")
                                                    },
                                                    leadingIcon = {
                                                        Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    },
                                                    onClick = {
                                                        dismiss()
                                                        onOpenSpeedModal?.invoke(node.id, speakableText)
                                                    },
                                                )
                                            }
                                        }
                                        DropdownMenuItem(
                                            text = { Text("Retry") },
                                            leadingIcon = {
                                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                            },
                                            onClick = {
                                                dismiss()
                                                onRetry(node.id)
                                            },
                                        )
                                        HorizontalDivider()
                                    },
                                )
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

private val LEADING_THINKING_PREFIX = Regex("""^(?i)\s*(?:thinking(?:\s+process)?|thoughts?)\s*[:\-–—.]*\s*""")

private fun computeSpeakableText(node: MessageNode, thinkingExpanded: Boolean): String {
    val answerSource = if (node.thinkingText.isNullOrBlank()) {
        node.text
    } else {
        hideRepeatedDisclosureHeading(node.text, "Thinking Process")
    }
    val answer = speakableTranscriptText(answerSource)
    return if (thinkingExpanded && !node.thinkingText.isNullOrBlank()) {
        val thinkingBody = hideRepeatedDisclosureHeading(node.thinkingText!!, "Thinking Process")
        val thinking = speakableTranscriptText(thinkingBody)
        val cleanThinking = thinking.replace(LEADING_THINKING_PREFIX, "").trim()
        if (cleanThinking.isNotBlank()) "Thinking process. $cleanThinking. Answer. $answer" else answer
    } else {
        answer
    }
}

/**
 * Speaker row on a reply that is still generating, once the answer itself has speakable text.
 * A finished reply uses the full action bar instead.
 */
internal fun liveReplySpeakVisible(isAnchor: Boolean, isGenerating: Boolean, rawAnswer: String): Boolean {
    if (isAnchor || !isGenerating || rawAnswer.isBlank()) return false
    if (rawAnswer.length > 256 && speakableTranscriptText(rawAnswer.take(256)).isNotBlank()) return true
    return speakableTranscriptText(rawAnswer).isNotBlank()
}

/** Restart sits beside the speaker on a live reply, and on a finished reply while that bubble is playing. */
internal fun speakRestartVisible(liveReply: Boolean, playbackActive: Boolean): Boolean = liveReply || playbackActive

/** A finished tool-pass thought. It starts open when Expand thinking is on. */
@Composable
private fun RoundThought(
    thinkingText: String,
    bubbleId: String,
    durationMs: Long,
    expandByDefault: Boolean,
    nowMs: Long,
    forceExpandNonce: Long? = null,
    highlightQuery: String? = null,
    highlightNonce: Long = 0L,
    onHighlightScrolled: ((Long) -> Unit)? = null,
) {
    var expanded by remember(bubbleId, expandByDefault) { mutableStateOf(expandByDefault) }
    LaunchedEffect(forceExpandNonce) {
        if (forceExpandNonce != null) expanded = true
    }
    ThoughtBlock(
        thinkingText = thinkingText,
        bubbleId = bubbleId,
        stillThinking = false,
        durationMs = durationMs,
        expanded = expanded,
        nowMs = nowMs,
        onToggle = { expanded = !expanded },
        highlightQuery = highlightQuery,
        highlightNonce = highlightNonce,
        onHighlightScrolled = onHighlightScrolled,
    )
}

/**
 * Open thought shows the full text. A closed one shows the latest finished sentence,
 * or "Thinking" and the seconds once that pass has finished. A sentence still
 * being written stays off the header.
 */
@Composable
private fun ThoughtBlock(
    thinkingText: String,
    bubbleId: String,
    stillThinking: Boolean,
    durationMs: Long,
    expanded: Boolean,
    nowMs: Long,
    onToggle: () -> Unit,
    highlightQuery: String? = null,
    highlightNonce: Long = 0L,
    onHighlightScrolled: ((Long) -> Unit)? = null,
) {
    if (expanded) {
        val headerLabel = if (stillThinking) "Thinking" else thinkingHeader(thinkingText, stillThinking = false, durationMs = durationMs)
        ThinkingBubble(
            thinkingText = thinkingText,
            initiallyExpanded = true,
            isStillThinking = stillThinking,
            bubbleId = bubbleId,
            speakerLabel = "Thinking",
            expanded = true,
            onToggleExpand = onToggle,
            headerLabel = headerLabel,
            highlightQuery = highlightQuery,
            highlightNonce = highlightNonce,
            highlighted = !highlightQuery.isNullOrBlank(),
            onHighlightScrolled = onHighlightScrolled,
        )
    } else {
        val header = thinkingHeader(thinkingText, stillThinking, durationMs)
        var heldHeader by remember(bubbleId) { mutableStateOf("" to 0L) }
        val nextHeader = advanceThinkingHeader(heldHeader.first, heldHeader.second, header, nowMs)
        SideEffect {
            if (nextHeader != heldHeader) heldHeader = nextHeader
        }
        CollapsedThoughtRow(
            label = nextHeader.first,
            stillThinking = stillThinking,
            onClick = onToggle,
        )
    }
}

@Composable
private fun CollapsedThoughtRow(
    label: String,
    stillThinking: Boolean,
    onClick: () -> Unit,
) {
    val spoke = LocalSpokeColors.current
    val backdropActive = LocalBackdropActive.current
    val thoughtTint = if (spoke.isDark) Color(0xFFB388FF) else spoke.accentPurple
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.ExpandMore,
            contentDescription = "Show thinking",
            tint = thoughtTint,
            modifier = Modifier
                .size(16.dp)
                .backdropIconShadow(backdropActive),
        )
        if (stillThinking) {
            Spacer(modifier = Modifier.width(6.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                strokeWidth = 1.5.dp,
                color = thoughtTint,
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            color = backdropSubtleColor(
                backdropActive,
                if (spoke.isDark) Color(0xFFD1C4E9) else spoke.accentPurple,
                Color(0xFFEDE7F6),
            ),
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun FaintChevronRow(
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    trailing: String? = null,
    expanded: Boolean = false,
) {
    val spoke = LocalSpokeColors.current
    val backdropActive = LocalBackdropActive.current
    val contentAlpha = backdropFaintAlpha(backdropActive, if (spoke.isDark) 0.45f else 0.88f, 0.90f)
    val baseColor = if (spoke.isDark) spoke.textMuted else spoke.textSecondary
    val contentColor = backdropSubtleColor(backdropActive, baseColor, Color(0xFFCFD8DC)).copy(alpha = contentAlpha)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = contentDescription,
            tint = contentColor,
            modifier = Modifier
                .size(14.dp)
                .backdropIconShadow(backdropActive),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            color = contentColor,
            style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
        )
        if (trailing != null) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = trailing,
                fontSize = 11.sp,
                color = contentColor,
                style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
            )
        }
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
    val spoke = LocalSpokeColors.current
    val backdropActive = LocalBackdropActive.current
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
                tint = if (branchIndex > 1) {
                    backdropSubtleColor(backdropActive, spoke.iconSecondary, Color(0xFFE0E0E0))
                } else {
                    backdropSubtleColor(backdropActive, spoke.iconMuted.copy(alpha = 0.45f), Color(0xFF90A4AE))
                },
                modifier = Modifier
                    .size(16.dp)
                    .backdropIconShadow(backdropActive),
            )
        }

        Text(
            text = "$branchIndex/$branchTotal",
            fontSize = 11.sp,
            color = backdropSubtleColor(backdropActive, spoke.textMuted, Color(0xFFE0E0E0)),
            style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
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
                tint = if (branchIndex < branchTotal) {
                    backdropSubtleColor(backdropActive, spoke.iconSecondary, Color(0xFFE0E0E0))
                } else {
                    backdropSubtleColor(backdropActive, spoke.iconMuted.copy(alpha = 0.45f), Color(0xFF90A4AE))
                },
                modifier = Modifier
                    .size(16.dp)
                    .backdropIconShadow(backdropActive),
            )
        }
    }
}

/** Modality icon for an assistant bubble heading (SPOKE-07.1 chrome alignment). */

/** The prompt turn's Read line: the finished prefill, else the live tick. Null when metrics are off. */
internal fun userTurnMetricsLine(showMetrics: Boolean, finishedRead: String?, liveRead: () -> String?): String? {
    if (!showMetrics) return null
    return finishedRead ?: liveRead()
}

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
