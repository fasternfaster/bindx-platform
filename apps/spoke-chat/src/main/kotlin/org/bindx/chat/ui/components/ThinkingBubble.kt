package org.bindx.chat.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.ui.theme.LocalSpokeColors

@Composable
fun ThinkingBubble(
    thinkingText: String,
    initiallyExpanded: Boolean = true,
    isStillThinking: Boolean = false,
    modifier: Modifier = Modifier,
    bubbleId: String? = null,
    speakerLabel: String? = null,
    expanded: Boolean? = null,
    onToggleExpand: (() -> Unit)? = null,
    headerLabel: String = "Thinking",
    highlightQuery: String? = null,
    highlightNonce: Long = 0L,
    highlighted: Boolean = false,
    onHighlightScrolled: ((Long) -> Unit)? = null,
) {
    val spoke = LocalSpokeColors.current
    var localExpanded by remember { mutableStateOf(initiallyExpanded) }
    val isExpanded = expanded ?: localExpanded
    val toggle = onToggleExpand ?: { localExpanded = !localExpanded }
    val containerColor by animateColorAsState(
        targetValue = if (highlighted) {
            spoke.accentAmberContainer
        } else if (spoke.isDark) {
            Color(0xFF1E1C24)
        } else {
            spoke.accentPurpleContainer.copy(alpha = 0.55f)
        },
        label = "thinkingHighlightBg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (highlighted) {
            Color(0x88FFB74D)
        } else if (spoke.isDark) {
            Color(0xFF38334C)
        } else {
            spoke.accentPurple.copy(alpha = 0.35f)
        },
        label = "thinkingHighlightBorder",
    )

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { toggle() },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Psychology,
                        contentDescription = "Thinking",
                        tint = spoke.accentPurple,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = headerLabel,
                        color = if (spoke.isDark) Color(0xFFD1C4E9) else spoke.accentPurple,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isStillThinking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.5.dp,
                                color = spoke.accentPurple,
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Icon(
                            if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                            contentDescription = if (isExpanded) "Collapse" else "Expand",
                            tint = spoke.iconMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                val thinkingTextColor = if (spoke.isDark) spoke.textSecondary else spoke.textPrimary.copy(alpha = 0.88f)
                Column {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 6.dp),
                        color = if (spoke.isDark) Color(0xFF38334C) else spoke.accentPurple.copy(alpha = 0.25f),
                        thickness = 0.5.dp,
                    )
                    if (isStillThinking) {
                        val lines = remember(thinkingText) {
                            liveThinkingLines(thinkingText)
                        }
                        val liveListState = rememberLazyListState()
                        var followBottom by remember { mutableStateOf(true) }
                        val nestedScroll = remember(liveListState) {
                            object : NestedScrollConnection {
                                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                                    if (source == NestedScrollSource.UserInput && available.y > 0f) {
                                        followBottom = false
                                    }
                                    return Offset.Zero
                                }

                                override fun onPostScroll(
                                    consumed: Offset,
                                    available: Offset,
                                    source: NestedScrollSource,
                                ): Offset {
                                    if (source == NestedScrollSource.UserInput && !liveListState.canScrollForward) {
                                        followBottom = true
                                    }
                                    return Offset.Zero
                                }
                            }
                        }
                        LaunchedEffect(followBottom, lines.size, lines.lastOrNull()?.length) {
                            if (followBottom && lines.isNotEmpty()) {
                                liveListState.scrollToItem(lines.lastIndex, 10_000)
                            }
                        }
                        LazyColumn(
                            state = liveListState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 200.dp)
                                .nestedScroll(nestedScroll)
                                .padding(top = 2.dp),
                        ) {
                            itemsIndexed(lines, key = { index, _ -> index }) { _, line ->
                                if (line.isEmpty()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                } else {
                                    Text(
                                        text = line,
                                        color = thinkingTextColor,
                                        fontSize = 12.sp,
                                        fontStyle = FontStyle.Italic,
                                        lineHeight = 17.sp,
                                    )
                                }
                            }
                        }
                    } else {
                        val shownThinking = hideRepeatedDisclosureHeading(thinkingText.trim(), "Thinking Process")
                        MarkdownText(
                            markdown = shownThinking,
                            baseTextColor = thinkingTextColor,
                            fontSize = 12.sp,
                            fontStyle = FontStyle.Italic,
                            bubbleId = bubbleId,
                            speakerLabel = speakerLabel,
                            highlightQuery = highlightQuery,
                            highlightNonce = highlightNonce,
                            onHighlightScrolled = onHighlightScrolled,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

internal fun liveThinkingLines(raw: String): List<String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return emptyList()
    return trimmed.split('\n')
}
