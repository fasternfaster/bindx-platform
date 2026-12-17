package org.bindx.runtime.common.ui.markdown

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Code block card shared by Spoke chat and [CommonMarkdownRenderer]: language header with a
 * Copy button, then the (already highlighted) code with horizontal scroll.
 * [codeColor] Unspecified keeps the inherited content color.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MarkdownCodeBlockCard(
    language: String,
    code: AnnotatedString,
    onCopy: () -> Unit,
    codeColor: Color = Color.Unspecified,
    rawCode: String = code.text,
    onOpenFullscreen: (() -> Unit)? = null,
    compactByDefault: Boolean = LocalCompactCodeBlocks.current,
    wrapByDefault: Boolean = LocalWrapCodeBlocks.current,
) {
    val langLabel = if (language.isNotBlank()) language.uppercase() else "CODE"
    val palette = CodeBlockPalette.forDark(LocalCodeBlockDarkTheme.current)
    val topRequester = remember { BringIntoViewRequester() }
    var wrapLines by remember(wrapByDefault) { mutableStateOf(wrapByDefault) }
    val cardShape = RoundedCornerShape(10.dp)
    val headerShape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.cardBg, cardShape)
            .border(1.dp, palette.border, cardShape),
    ) {
        DisableSelection {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .bringIntoViewRequester(topRequester)
                    .background(palette.headerBg, headerShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = langLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.titleText,
                        fontFamily = FontFamily.Monospace,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = { wrapLines = !wrapLines },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.WrapText,
                                contentDescription = if (wrapLines) "Disable line wrap" else "Wrap lines",
                                tint = if (wrapLines) palette.accent else palette.mutedText,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        TextButton(
                            onClick = onCopy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy",
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Copy", fontSize = 11.sp, color = Color(0xFF80D8FF), fontWeight = FontWeight.SemiBold)
                        }
                        if (onOpenFullscreen != null) {
                            IconButton(
                                onClick = onOpenFullscreen,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Fullscreen,
                                    contentDescription = "Fullscreen code",
                                    tint = Color(0xFF80D8FF),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

        CollapsibleCodeBody(
            code = code,
            rawCode = rawCode,
            codeColor = codeColor,
            compactByDefault = compactByDefault,
            wrapLines = wrapLines,
            topBringIntoViewRequester = topRequester,
        )
    }
}
