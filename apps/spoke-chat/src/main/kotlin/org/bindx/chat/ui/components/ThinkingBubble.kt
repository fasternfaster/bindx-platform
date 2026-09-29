package org.bindx.chat.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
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
import org.bindx.chat.ui.selection.ConversationalClipboardManager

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

@Composable
fun ThinkingBubble(
    thinkingText: String,
    initiallyExpanded: Boolean = true,
    isStillThinking: Boolean = false,
    modifier: Modifier = Modifier,
    bubbleId: String? = null,
    speakerLabel: String? = null,
) {
    var isExpanded by remember { mutableStateOf(initiallyExpanded) }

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
                        .clickable { isExpanded = !isExpanded },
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
                Column {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 6.dp),
                        color = Color(0xFF38334C),
                        thickness = 0.5.dp,
                    )
                    val taggedThinking = remember(thinkingText, bubbleId, speakerLabel) {
                        val trimmed = thinkingText.trim()
                        if (!bubbleId.isNullOrBlank() && !speakerLabel.isNullOrBlank()) {
                            ConversationalClipboardManager.tagBubbleText(bubbleId, speakerLabel, trimmed)
                        } else {
                            androidx.compose.ui.text.AnnotatedString(trimmed)
                        }
                    }
                    Text(
                        text = taggedThinking,
                        color = Color(0xFFB0BEC5),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontStyle = FontStyle.Italic,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}
