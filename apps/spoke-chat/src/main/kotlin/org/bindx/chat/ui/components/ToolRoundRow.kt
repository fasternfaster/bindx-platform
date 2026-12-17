package org.bindx.chat.ui.components

import org.bindx.chat.ui.theme.LocalSpokeColors

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.bindx.chat.tools.MemoryUndo
import org.bindx.chat.tools.ToolApproval
import org.bindx.chat.tools.ToolRound
import org.bindx.chat.tools.ToolRoundText
import org.bindx.chat.ui.LocalBackdropActive
import org.bindx.chat.ui.backdropIconShadow
import org.bindx.chat.ui.backdropSubtleColor
import org.bindx.chat.ui.backdropTextShadow
import org.bindx.runtime.common.stats.TurnPhases
import org.bindx.runtime.common.ui.InfoTooltipDialog
import org.bindx.runtime.common.ui.markdown.DefaultSearchSectionHighlight
import org.bindx.runtime.common.ui.markdown.SearchHighlight

internal fun webLeftBadgeInfoText(
    isCloudTurn: Boolean,
    webToolLabels: List<String>,
): String {
    val base = if (webToolLabels.isNotEmpty()) {
        "This reply ran a tool that accessed the network off your device (${webToolLabels.joinToString(", ")})."
    } else {
        "This reply ran a web or remote MCP tool that accessed the network off your device."
    }
    return if (isCloudTurn) {
        "$base\n\nThe ☁️ icon on the model name means the model itself runs via Web API; this Web badge specifically marks that a network tool was called during the turn."
    } else {
        base
    }
}

/** Amber mark on a reply that called a tool which leaves the phone. */
@Composable
internal fun WebLeftChip(
    isCloudTurn: Boolean = false,
    webToolLabels: List<String> = emptyList(),
) {
    val spoke = LocalSpokeColors.current
    var showInfo by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = spoke.accentAmberContainer,
        border = BorderStroke(0.5.dp, spoke.accentAmber),
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .clickable(role = Role.Button) { showInfo = true }
            .semantics { contentDescription = "This reply left the phone. Tap for details." },
    ) {
        Text(
            text = "Web",
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = spoke.accentAmber,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
    if (showInfo) {
        InfoTooltipDialog(
            title = "Web tool used",
            infoText = webLeftBadgeInfoText(isCloudTurn, webToolLabels),
            onDismiss = { showInfo = false },
        )
    }
}

/** Collapsed tool row above the answer. Expanded state stays on this bubble. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ToolRoundBlock(
    round: ToolRound,
    showRead: Boolean = false,
    showMetrics: Boolean = false,
    extraToolTitles: Map<String, String> = emptyMap(),
    onUndoMemory: (() -> Unit)? = null,
    forceExpandNonce: Long? = null,
    highlightQuery: String? = null,
    highlightNonce: Long = 0L,
    highlightPreface: Boolean = false,
    highlightDetail: Boolean = false,
    onHighlightScrolled: ((Long) -> Unit)? = null,
) {
    val spoke = LocalSpokeColors.current
    val activeQuery = highlightQuery?.trim()?.takeIf { it.isNotEmpty() }
    if (round.preface.isNotBlank()) {
        val prefaceHighlighted = highlightPreface && activeQuery != null
        val prefaceShape = RoundedCornerShape(
            topStart = 4.dp,
            topEnd = 16.dp,
            bottomStart = 16.dp,
            bottomEnd = 16.dp,
        )
        val prefaceBg by animateColorAsState(
            targetValue = if (prefaceHighlighted) spoke.accentAmberContainer else spoke.surfaceCard,
            label = "toolPrefaceHighlightBg",
        )
        val prefaceBring = remember(round.id, highlightNonce) { BringIntoViewRequester() }
        var prefaceLayout by remember(round.id, highlightNonce) { mutableStateOf<TextLayoutResult?>(null) }
        if (prefaceHighlighted && highlightNonce != 0L) {
            LaunchedEffect(highlightNonce, activeQuery) {
                withFrameNanos {}
                delay(40L)
                bringMatchIntoView(prefaceBring, prefaceLayout, activeQuery)
                onHighlightScrolled?.invoke(highlightNonce)
            }
        }
        val prefaceText = remember(round.preface, activeQuery, prefaceHighlighted) {
            if (prefaceHighlighted && activeQuery != null) {
                SearchHighlight.highlight(AnnotatedString(round.preface), activeQuery)
            } else {
                AnnotatedString(round.preface)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp)
                .then(if (prefaceHighlighted) Modifier.bringIntoViewRequester(prefaceBring) else Modifier)
                .background(prefaceBg, prefaceShape)
                .then(
                    if (!spoke.isDark) {
                        Modifier.border(1.dp, spoke.borderSubtle, prefaceShape)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                text = prefaceText,
                color = spoke.textPrimary,
                fontSize = 14.sp,
                onTextLayout = { if (prefaceHighlighted) prefaceLayout = it },
            )
        }
    }
    var expanded by remember(round.id) { mutableStateOf(false) }
    LaunchedEffect(forceExpandNonce) {
        if (forceExpandNonce != null) expanded = true
    }
    val detailHighlighted = highlightDetail && activeQuery != null
    val detailBg by animateColorAsState(
        targetValue = if (detailHighlighted) DefaultSearchSectionHighlight else Color.Transparent,
        label = "toolDetailHighlightBg",
    )
    val detailBring = remember(round.id, highlightNonce) { BringIntoViewRequester() }
    var detailLayout by remember(round.id, highlightNonce) { mutableStateOf<TextLayoutResult?>(null) }
    val matchTarget = remember(round.result, round.arguments, round.name, activeQuery, detailHighlighted) {
        if (!detailHighlighted || activeQuery == null) {
            ToolDetailMatchTarget.NONE
        } else {
            when {
                round.arguments.contains(activeQuery, ignoreCase = true) -> ToolDetailMatchTarget.ARGUMENTS
                round.result.contains(activeQuery, ignoreCase = true) -> ToolDetailMatchTarget.RESULT
                else -> ToolDetailMatchTarget.HEADER
            }
        }
    }
    if (detailHighlighted && highlightNonce != 0L) {
        LaunchedEffect(highlightNonce, expanded, activeQuery) {
            if (!expanded) return@LaunchedEffect
            withFrameNanos {}
            delay(40L)
            bringMatchIntoView(detailBring, detailLayout, activeQuery)
            onHighlightScrolled?.invoke(highlightNonce)
        }
    }

    val mark = ToolRoundText.statusMark(round.name, round.result, round.error)
    val denied = ToolApproval.isDenial(round.result)
    val chip = MemoryUndo.chip(round.memoryUndo)
    val titleText = ToolRoundText.title(round.name, extraToolTitles)
    val summaryText = ToolRoundText.summary(round.name, round.arguments, extraToolTitles)
    val backdropActive = LocalBackdropActive.current
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (matchTarget == ToolDetailMatchTarget.HEADER) {
                        Modifier.bringIntoViewRequester(detailBring)
                    } else {
                        Modifier
                    },
                )
                .clickable { expanded = !expanded }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Hide tool result" else "Show tool result",
                tint = backdropSubtleColor(backdropActive, spoke.iconMuted, Color(0xFFCFD8DC)),
                modifier = Modifier
                    .width(16.dp)
                    .backdropIconShadow(backdropActive),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (detailHighlighted && activeQuery != null) {
                    SearchHighlight.highlight(AnnotatedString(titleText), activeQuery)
                } else {
                    AnnotatedString(titleText)
                },
                color = backdropSubtleColor(backdropActive, spoke.textSecondary, Color(0xFFE0E0E0)),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (detailHighlighted && activeQuery != null) {
                    SearchHighlight.highlight(AnnotatedString(summaryText), activeQuery)
                } else {
                    AnnotatedString(summaryText)
                },
                color = backdropSubtleColor(backdropActive, spoke.textMuted, Color(0xFFCFD8DC)),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
                modifier = Modifier.weight(1f),
            )
            val totalMs = round.totalDurationMs()
            val trailingLabel = if (!denied && !round.error && mark == "Done" && totalMs > 0L) {
                TurnPhases.seconds(totalMs)
            } else {
                mark
            }
            if (trailingLabel != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = trailingLabel,
                    color = when {
                        denied -> spoke.accentAmber
                        round.error -> spoke.accentRed
                        else -> spoke.accentGreen
                    },
                    fontSize = 12.sp,
                )
            }
        }
        if (chip != null) {
            Row(
                modifier = Modifier.padding(start = 22.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = chip.lead, color = spoke.textSecondary, fontSize = 12.sp)
                Text(
                    text = chip.action,
                    color = if (chip.canUndo) spoke.accentBlue else spoke.textMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = if (chip.canUndo && onUndoMemory != null) {
                        Modifier
                            .clickable { onUndoMemory() }
                            .semantics { contentDescription = "Undo ${chip.lead}" }
                    } else {
                        Modifier
                    },
                )
            }
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 22.dp, top = 4.dp)
                    .background(detailBg, RoundedCornerShape(8.dp))
                    .then(if (detailHighlighted) Modifier.padding(6.dp) else Modifier),
            ) {
                if (round.arguments.isNotBlank()) {
                    if (round.name == org.bindx.chat.tools.SpokeTools.CANVAS_EDIT.functionName) {
                        val extracted = remember(round.name, round.arguments) {
                            org.bindx.chat.tools.CanvasStreamExtractor.extractCodePreview(round.name, round.arguments)
                        }
                        val palette = org.bindx.runtime.common.ui.markdown.CodeBlockPalette.forDark(
                            org.bindx.runtime.common.ui.markdown.LocalCodeBlockDarkTheme.current,
                        )
                        val cardShape = RoundedCornerShape(10.dp)
                        val headerShape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(palette.cardBg, cardShape)
                                .border(1.dp, palette.border, cardShape),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(palette.headerBg, headerShape)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "DIFF · index.html",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.titleText,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                )
                            }
                            CanvasDiffBody(diffText = extracted, version = 2)
                        }
                    } else if (round.name == org.bindx.chat.tools.SpokeTools.CANVAS_WRITE.functionName) {
                        val extracted = remember(round.name, round.arguments) {
                            org.bindx.chat.tools.CanvasStreamExtractor.extractCodePreview(round.name, round.arguments)
                        }
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        CodeBlockCard(
                            language = "html",
                            code = extracted,
                            onCopy = {
                                val clipboard = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("html", extracted))
                                android.widget.Toast.makeText(ctx, "HTML copied", android.widget.Toast.LENGTH_SHORT).show()
                            },
                        )
                    } else {
                        val argsText = remember(round.arguments, activeQuery, detailHighlighted) {
                            if (detailHighlighted && activeQuery != null) {
                                SearchHighlight.highlight(AnnotatedString(round.arguments), activeQuery)
                            } else {
                                AnnotatedString(round.arguments)
                            }
                        }
                        Text(
                            text = argsText,
                            color = spoke.textSecondary,
                            fontSize = 12.sp,
                            onTextLayout = { if (matchTarget == ToolDetailMatchTarget.ARGUMENTS) detailLayout = it },
                            modifier = if (matchTarget == ToolDetailMatchTarget.ARGUMENTS) {
                                Modifier.bringIntoViewRequester(detailBring)
                            } else {
                                Modifier
                            },
                        )
                    }
                }
                if (round.name == org.bindx.chat.tools.SpokeTools.CANVAS_READ.functionName &&
                    !round.error &&
                    round.result.contains("|")
                ) {
                    val (header, code) = remember(round.result) {
                        org.bindx.chat.tools.CanvasStreamExtractor.extractReadPreview(round.result)
                    }
                    if (!header.isNullOrBlank()) {
                        Text(
                            text = header,
                            color = spoke.textSecondary,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
                        )
                    }
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    CodeBlockCard(
                        language = "html",
                        code = code,
                        onCopy = {
                            val clipboard = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("html", code))
                            android.widget.Toast.makeText(ctx, "HTML copied", android.widget.Toast.LENGTH_SHORT).show()
                        },
                    )
                } else {
                    val displayResult = if (
                        round.name == org.bindx.chat.tools.SpokeTools.CANVAS_EDIT.functionName && !round.error
                    ) {
                        round.result.lineSequence().firstOrNull().orEmpty()
                    } else {
                        round.result
                    }
                    val resultText = remember(displayResult, activeQuery, detailHighlighted) {
                        if (detailHighlighted && activeQuery != null) {
                            SearchHighlight.highlight(AnnotatedString(displayResult), activeQuery)
                        } else {
                            AnnotatedString(displayResult)
                        }
                    }
                    Text(
                        text = resultText,
                        color = if (round.error) spoke.accentRed else spoke.textPrimary,
                        fontSize = 13.sp,
                        onTextLayout = { if (matchTarget == ToolDetailMatchTarget.RESULT) detailLayout = it },
                        modifier = Modifier
                            .padding(top = if (round.arguments.isNotBlank()) 4.dp else 0.dp)
                            .then(
                                if (matchTarget == ToolDetailMatchTarget.RESULT) {
                                    Modifier.bringIntoViewRequester(detailBring)
                                } else {
                                    Modifier
                                },
                            ),
                    )
                }
            }
        }
        if (round.debugImageUri.isNotBlank() || round.imageUri.isNotBlank()) {
            Column(
                modifier = Modifier.padding(start = 22.dp, top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (round.debugImageUri.isNotBlank()) {
                    ImagePreviewCard(
                        alt = "Click target",
                        url = round.debugImageUri,
                    )
                }
                if (round.imageUri.isNotBlank()) {
                    ImagePreviewCard(
                        alt = ToolRoundText.summary(round.name, round.arguments, extraToolTitles),
                        url = round.imageUri,
                    )
                }
            }
        }
        if (showMetrics && showRead) {
            TurnPhases.readFinishedLabel(round.promptTokens, round.prefillMs)?.let { line ->
                Text(
                    text = line,
                    fontSize = 11.sp,
                    color = backdropSubtleColor(
                        backdropActive,
                        if (spoke.isDark) Color(0xFF78909C) else spoke.textSecondary,
                        Color(0xFFCFD8DC),
                    ),
                    style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
                    modifier = Modifier.padding(start = 22.dp, top = 2.dp),
                )
            }
        }
        if (showMetrics && (round.genMs > 0L || round.loadMs > 0L || round.toolDurationMs > 0L)) {
            val modelPart = if (round.genMs > 0L || round.loadMs > 0L) {
                TurnPhases.finishedLabel(
                    round.loadMs,
                    round.loadMs + round.genMs,
                    round.tokensPerSec,
                    lead = if (round.apiTimings) "TTFT" else "Load",
                )
            } else {
                null
            }
            val toolPart = if (round.toolDurationMs > 0L) {
                "Tool: ${TurnPhases.seconds(round.toolDurationMs)}"
            } else {
                null
            }
            val metricsLine = listOfNotNull(modelPart, toolPart).joinToString(" • ")
            if (metricsLine.isNotEmpty()) {
                Text(
                    text = metricsLine,
                    fontSize = 11.sp,
                    color = backdropSubtleColor(
                        backdropActive,
                        if (spoke.isDark) Color(0xFF78909C) else spoke.textSecondary,
                        Color(0xFFCFD8DC),
                    ),
                    style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
                    modifier = Modifier.padding(start = 22.dp, top = 2.dp),
                )
            }
        }
    }
}

private enum class ToolDetailMatchTarget {
    NONE,
    HEADER,
    ARGUMENTS,
    RESULT,
}

@OptIn(ExperimentalFoundationApi::class)
private suspend fun bringMatchIntoView(
    requester: BringIntoViewRequester,
    layout: TextLayoutResult?,
    query: String?,
) {
    val activeQuery = query?.trim()?.takeIf { it.isNotEmpty() }
    val matchRect = if (layout != null && activeQuery != null) {
        val idx = SearchHighlight.firstMatchIndex(layout.layoutInput.text.text, activeQuery)
        if (idx >= 0 && idx < layout.layoutInput.text.length) {
            val box = layout.getBoundingBox(idx)
            Rect(
                left = 0f,
                top = (box.top - 140f).coerceAtLeast(0f),
                right = box.right.coerceAtLeast(1f),
                bottom = box.bottom + 140f,
            )
        } else {
            null
        }
    } else {
        null
    }
    if (matchRect != null) {
        requester.bringIntoView(matchRect)
    } else {
        requester.bringIntoView()
    }
}
