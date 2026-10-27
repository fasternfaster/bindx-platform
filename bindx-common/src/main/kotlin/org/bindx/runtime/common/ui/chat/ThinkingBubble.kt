package org.bindx.runtime.common.ui.chat

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.bindx.runtime.common.ui.markdown.CommonMarkdownRenderer

@Composable
fun EngagingStatusText(
    isImage: Boolean = false,
    fontSize: TextUnit = 12.sp,
    color: Color = Color.Gray,
    fontWeight: FontWeight = FontWeight.Normal,
    modifier: Modifier = Modifier,
) {
    val phrases = remember(isImage) {
        if (isImage) {
            listOf(
                "Imagining...",
                "Visualizing...",
                "Composing scene...",
                "Painting canvas...",
                "Refining details...",
                "Adding finishing touches...",
            )
        } else {
            listOf(
                "Thinking...",
                "Reasoning...",
                "Synthesizing...",
                "Formulating response...",
                "Reflecting...",
                "Drafting...",
                "Refining...",
            )
        }
    }
    var phraseIndex by remember { mutableIntStateOf(0) }
    LaunchedEffect(phrases) {
        while (true) {
            delay(1800)
            phraseIndex = (phraseIndex + 1) % phrases.size
        }
    }
    AnimatedContent(
        targetState = phrases[phraseIndex],
        transitionSpec = {
            fadeIn(animationSpec = tween(400)) togetherWith fadeOut(animationSpec = tween(400))
        },
        label = "engaging_status",
        modifier = modifier,
    ) { text ->
        Text(
            text = text,
            fontSize = fontSize,
            color = color,
            fontWeight = fontWeight,
        )
    }
}

fun hideRepeatedDisclosureHeading(body: String, heading: String): String {
    if (body.isBlank() || heading.isBlank()) return body
    val text = body.replace("\r\n", "\n").replace('\r', '\n')
    val breakAt = text.indexOf('\n')
    val first = if (breakAt < 0) text else text.substring(0, breakAt)
    val rest = if (breakAt < 0) "" else text.substring(breakAt + 1)
    val start = first.trim()
    var i = 0
    while (i < start.length && !start[i].isLetterOrDigit()) i++
    val core = start.substring(i)
    if (!core.startsWith(heading, ignoreCase = true)) return body
    var rem = core.substring(heading.length).trim()
    while (rem.startsWith(':') || rem.startsWith('-') || rem.startsWith('*') || rem.startsWith('—')) {
        rem = rem.substring(1).trim()
    }
    return if (rem.isEmpty()) {
        rest.trimStart('\n')
    } else if (rest.isEmpty()) {
        rem
    } else {
        "$rem\n$rest"
    }
}

@Composable
fun ThinkingBubble(
    thinkingText: String,
    initiallyExpanded: Boolean = true,
    isStillThinking: Boolean = false,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    onToggleExpand: (() -> Unit)? = null,
) {
    var userToggled by remember { mutableStateOf(false) }
    var localExpanded by remember { mutableStateOf(initiallyExpanded) }

    LaunchedEffect(isStillThinking) {
        if (!isStillThinking && !userToggled) {
            localExpanded = false
        }
    }

    val isExpanded = expanded ?: localExpanded
    val toggle = onToggleExpand ?: {
        userToggled = true
        localExpanded = !localExpanded
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF1E1C24),
        border = BorderStroke(1.dp, Color(0xFF38334C)),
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
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Psychology,
                            contentDescription = "Thinking",
                            tint = Color(0xFFB388FF),
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        if (isStillThinking) {
                            EngagingStatusText(
                                isImage = false,
                                fontSize = 12.sp,
                                color = Color(0xFFD1C4E9),
                                fontWeight = FontWeight.SemiBold,
                            )
                        } else {
                            Text(
                                text = "Thinking Process",
                                color = Color(0xFFD1C4E9),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isStillThinking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.5.dp,
                                color = Color(0xFFB388FF),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Icon(
                            if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                            contentDescription = if (isExpanded) "Collapse" else "Expand",
                            tint = Color(0xFF9E9E9E),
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
                val shownThinking = if (isStillThinking) {
                    thinkingText.trim()
                } else {
                    hideRepeatedDisclosureHeading(thinkingText.trim(), "Thinking Process")
                }
                Column {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 6.dp),
                        color = Color(0xFF38334C),
                        thickness = 0.5.dp,
                    )
                    CommonMarkdownRenderer(
                        markdown = shownThinking,
                        baseTextColor = Color(0xFFB0BEC5),
                        fontSize = 12.sp,
                        fontStyle = FontStyle.Italic,
                    )
                }
            }
        }
    }
}
