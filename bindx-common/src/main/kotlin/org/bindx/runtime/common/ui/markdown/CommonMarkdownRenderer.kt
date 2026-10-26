package org.bindx.runtime.common.ui.markdown

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.MathSymbolFormatter
import org.bindx.runtime.common.ui.syntax.SyntaxHighlighter

fun getHeaderStyle(level: Int, onSurface: Color): Pair<TextUnit, Color> {
    val headingBase = if (onSurface != Color.Unspecified) onSurface else Color(0xFFECEFF1)
    return when (level) {
        1 -> 19.sp to headingBase
        2 -> 16.sp to Color(0xFF80D8FF)
        else -> 14.5.sp to headingBase
    }
}

@Composable
fun CommonMarkdownRenderer(
    markdown: String,
    modifier: Modifier = Modifier,
    baseTextColor: Color = Color(0xFFECEFF1),
    fontSize: TextUnit = 14.sp,
    fontStyle: FontStyle = FontStyle.Normal,
    tagText: ((AnnotatedString) -> AnnotatedString)? = null,
    highlightCode: ((code: String, language: String) -> AnnotatedString)? = null,
    renderImageBlock: (@Composable (alt: String, url: String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val blocks = remember(markdown) { MarkdownParser.parseMarkdownBlocks(markdown) }

    fun tag(annotated: AnnotatedString): AnnotatedString =
        tagText?.invoke(annotated) ?: annotated

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (block in blocks) {
            when (block) {
                is MarkdownBlock.Header -> {
                    val onSurface = MaterialTheme.colorScheme.onSurface
                    val effectiveSurface = if (baseTextColor != Color(0xFFECEFF1) && baseTextColor != Color.Unspecified) {
                        baseTextColor
                    } else {
                        onSurface
                    }
                    val (headerSize, headerColor) = getHeaderStyle(block.level, effectiveSurface)
                    Text(
                        text = tag(MathSymbolFormatter.parseInlineMarkdownWithMath(block.text, headerColor)),
                        color = headerColor,
                        fontSize = headerSize,
                        fontWeight = FontWeight.Bold,
                        fontStyle = fontStyle,
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                    )
                }

                is MarkdownBlock.CodeBlock -> {
                    val langLabel = if (block.language.isNotBlank()) block.language.uppercase() else "CODE"
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF141414),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, Color(0xFF2C2C2C), RoundedCornerShape(10.dp)),
                    ) {
                        Column {
                            DisableSelection {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color(0xFF1F1F1F))
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = langLabel,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF9E9E9E),
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    TextButton(
                                        onClick = {
                                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            val clip = ClipData.newPlainText(block.language.ifBlank { "Code" }, block.code)
                                            clipboard?.setPrimaryClip(clip)
                                            Toast.makeText(context, "Code copied to clipboard", Toast.LENGTH_SHORT).show()
                                        },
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
                                }
                            }

                            val formattedCode = remember(block.code, block.language) {
                                highlightCode?.invoke(block.code, block.language)
                                    ?: SyntaxHighlighter.highlight(block.code, block.language)
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                                    .horizontalScroll(rememberScrollState()),
                            ) {
                                Text(
                                    text = tag(formattedCode),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.5.sp,
                                    color = Color(0xFFECEFF1),
                                    lineHeight = 18.sp,
                                )
                            }
                        }
                    }
                }

                is MarkdownBlock.BulletItem -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (block.indentLevel * 12).dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = tag(AnnotatedString(block.bullet)),
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Bold,
                            fontSize = fontSize,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text(
                            text = tag(MathSymbolFormatter.parseInlineMarkdownWithMath(block.text, baseTextColor)),
                            color = baseTextColor,
                            fontSize = fontSize,
                            fontStyle = fontStyle,
                            lineHeight = (fontSize.value * 1.45f).sp,
                        )
                    }
                }

                is MarkdownBlock.Paragraph -> {
                    Text(
                        text = tag(MathSymbolFormatter.parseInlineMarkdownWithMath(block.text, baseTextColor)),
                        color = baseTextColor,
                        fontSize = fontSize,
                        fontStyle = fontStyle,
                        lineHeight = (fontSize.value * 1.45f).sp,
                    )
                }

                is MarkdownBlock.Table -> {
                    val border = Color(0xFF2C2C2C)
                    val columns = block.header.size
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, border, RoundedCornerShape(8.dp))
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        val allRows = listOf(block.header) + block.rows
                        allRows.forEachIndexed { rowIndex, cells ->
                            val isHeader = rowIndex == 0
                            Row(
                                modifier = Modifier
                                    .background(if (isHeader) Color(0xFF1F1F1F) else Color.Transparent)
                                    .height(IntrinsicSize.Min),
                            ) {
                                for (c in 0 until columns) {
                                    val cell = cells.getOrElse(c) { "" }
                                    Text(
                                        text = tag(MathSymbolFormatter.parseInlineMarkdownWithMath(cell, baseTextColor)),
                                        color = if (isHeader) Color(0xFF80D8FF) else baseTextColor,
                                        fontSize = (fontSize.value - 1f).sp,
                                        fontWeight = if (isHeader) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier
                                            .width(130.dp)
                                            .fillMaxHeight()
                                            .border(0.5.dp, border)
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                is MarkdownBlock.ImageBlock -> {
                    renderImageBlock?.invoke(block.alt, block.url)
                }

                is MarkdownBlock.MathBlock -> {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF161B22),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, Color(0xFF30363D), RoundedCornerShape(8.dp)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .horizontalScroll(rememberScrollState()),
                            contentAlignment = Alignment.Center,
                        ) {
                            val formatted = remember(block.formula) {
                                MathSymbolFormatter.formatMathBlock(block.formula)
                            }
                            Text(
                                text = tag(formatted),
                                fontStyle = FontStyle.Italic,
                                fontFamily = FontFamily.Serif,
                                fontSize = (fontSize.value + 1f).sp,
                                color = Color(0xFF80D8FF),
                                fontWeight = FontWeight.Medium,
                                lineHeight = ((fontSize.value + 1f) * 1.5f).sp,
                            )
                        }
                    }
                }
            }
        }
    }
}
