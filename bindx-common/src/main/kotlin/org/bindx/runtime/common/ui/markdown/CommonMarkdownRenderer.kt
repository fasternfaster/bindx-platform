package org.bindx.runtime.common.ui.markdown

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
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

@OptIn(ExperimentalFoundationApi::class)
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
    renderCodeBlock: (@Composable (MarkdownBlock.CodeBlock) -> Boolean)? = null,
    highlightQuery: String? = null,
    highlightNonce: Long = 0L,
    onHighlightScrolled: ((Long) -> Unit)? = null,
) {
    val context = LocalContext.current
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val accentColor = if (isLight) Color(0xFF1565C0) else Color(0xFF80D8FF)
    val cardBg = if (isLight) Color(0xFFEFF2F6) else Color(0xFF161B22)
    val cardBorder = if (isLight) Color(0xFFD0D7DE) else Color(0xFF30363D)
    val quoteBg = if (isLight) Color(0xFFE9EFF6) else Color(0xFF1A222B)
    val dividerColor = if (isLight) Color(0xFFD0D7DE) else Color(0xFF3A414A)
    val fullscreenCodeHost = LocalFullscreenCodeHost.current
    val platformUriHandler = LocalUriHandler.current
    var pendingLinkUrl by remember { mutableStateOf<String?>(null) }
    val confirmingUriHandler = remember(platformUriHandler) {
        object : UriHandler {
            override fun openUri(uri: String) {
                pendingLinkUrl = uri
            }
        }
    }
    val parserHolder = remember { IncrementalMarkdownStateHolder() }
    val blocks = remember(markdown) { parserHolder.update(markdown) }
    val activeQuery = highlightQuery?.trim()?.takeIf { it.isNotEmpty() }
    val firstMatchingBlockIndex = remember(blocks, activeQuery) {
        if (activeQuery == null) {
            -1
        } else {
            blocks.indexOfFirst { blockMatchesQuery(it, activeQuery) }
        }
    }

    fun tag(annotated: AnnotatedString): AnnotatedString {
        val tagged = tagText?.invoke(annotated) ?: annotated
        return if (activeQuery != null) SearchHighlight.highlight(tagged, activeQuery) else tagged
    }

    CompositionLocalProvider(LocalUriHandler provides confirmingUriHandler) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        blocks.forEachIndexed { index, block ->
            key(index) {
            val isScrollTarget = highlightNonce != 0L && activeQuery != null && index == firstMatchingBlockIndex
            val blockBringIntoView = if (isScrollTarget) remember(highlightNonce) { BringIntoViewRequester() } else null
            var textLayout by remember(highlightNonce) { mutableStateOf<TextLayoutResult?>(null) }

            if (isScrollTarget && blockBringIntoView != null) {
                LaunchedEffect(highlightNonce, activeQuery) {
                    withFrameNanos {}
                    delay(40L)
                    val layout = textLayout
                    val matchRect = if (layout != null) {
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
                        blockBringIntoView.bringIntoView(matchRect)
                    } else {
                        blockBringIntoView.bringIntoView()
                    }
                    onHighlightScrolled?.invoke(highlightNonce)
                }
            }

            val targetModifier = if (blockBringIntoView != null) {
                Modifier.bringIntoViewRequester(blockBringIntoView)
            } else {
                Modifier
            }

            when (block) {
                is MarkdownBlock.Header -> {
                    val onSurface = MaterialTheme.colorScheme.onSurface
                    val effectiveSurface = if (baseTextColor != Color(0xFFECEFF1) && baseTextColor != Color.Unspecified) {
                        baseTextColor
                    } else {
                        onSurface
                    }
                    val (headerSize, rawHeaderColor) = getHeaderStyle(block.level, effectiveSurface)
                    val headerColor = if (block.level == 2) accentColor else rawHeaderColor
                    val annotated = remember(block.text, headerColor, activeQuery, tagText) {
                        tag(MathSymbolFormatter.parseInlineMarkdownWithMath(block.text, headerColor))
                    }
                    Text(
                        text = annotated,
                        color = headerColor,
                        fontSize = headerSize,
                        fontWeight = FontWeight.Bold,
                        fontStyle = fontStyle,
                        onTextLayout = { if (isScrollTarget) textLayout = it },
                        modifier = targetModifier.padding(top = 4.dp, bottom = 2.dp),
                    )
                }

                is MarkdownBlock.CodeBlock -> {
                    Box(modifier = targetModifier) {
                        if (renderCodeBlock?.invoke(block) != true) {
                            val blockSourceKey = remember { Any() }
                            SideEffect {
                                fullscreenCodeHost?.updateIfOpen(
                                    sourceKey = blockSourceKey,
                                    language = block.language,
                                    code = block.code,
                                )
                            }
                            val darkCodeTheme = LocalCodeBlockDarkTheme.current
                            val formattedCode = remember(block.code, block.language, highlightCode, darkCodeTheme) {
                                highlightCode?.invoke(block.code, block.language)
                                    ?: SyntaxHighlighter.highlight(block.code, block.language, darkTheme = darkCodeTheme)
                            }
                            val taggedCode = remember(formattedCode, activeQuery, tagText) {
                                tag(formattedCode)
                            }
                            MarkdownCodeBlockCard(
                                language = block.language,
                                code = taggedCode,
                                onCopy = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val clip = ClipData.newPlainText(block.language.ifBlank { "Code" }, block.code)
                                    clipboard?.setPrimaryClip(clip)
                                    Toast.makeText(context, "Code copied to clipboard", Toast.LENGTH_SHORT).show()
                                },
                                codeColor = Color(0xFFECEFF1),
                                rawCode = block.code,
                                onOpenFullscreen = fullscreenCodeHost?.let { host ->
                                    { host.open(block.language, block.code, sourceKey = blockSourceKey) }
                                },
                            )
                        }
                    }
                }

                is MarkdownBlock.BulletItem -> {
                    Row(
                        modifier = targetModifier
                            .fillMaxWidth()
                            .padding(start = (block.indentLevel * 16).dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        val bulletAnnotated = remember(block.bullet, activeQuery, tagText) {
                            tag(AnnotatedString(block.bullet))
                        }
                        val bodyAnnotated = remember(block.text, baseTextColor, activeQuery, tagText) {
                            tag(MathSymbolFormatter.parseInlineMarkdownWithMath(block.text, baseTextColor))
                        }
                        Text(
                            text = bulletAnnotated,
                            color = accentColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = fontSize,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text(
                            text = bodyAnnotated,
                            color = baseTextColor,
                            fontSize = fontSize,
                            fontStyle = fontStyle,
                            lineHeight = (fontSize.value * 1.45f).sp,
                            onTextLayout = { if (isScrollTarget) textLayout = it },
                        )
                    }
                }

                is MarkdownBlock.Paragraph -> {
                    val annotated = remember(block.text, baseTextColor, activeQuery, tagText) {
                        tag(MathSymbolFormatter.parseInlineMarkdownWithMath(block.text, baseTextColor))
                    }
                    Text(
                        text = annotated,
                        color = baseTextColor,
                        fontSize = fontSize,
                        fontStyle = fontStyle,
                        lineHeight = (fontSize.value * 1.45f).sp,
                        onTextLayout = { if (isScrollTarget) textLayout = it },
                        modifier = targetModifier,
                    )
                }

                is MarkdownBlock.Table -> {
                    MarkdownTableCard(
                        header = block.header,
                        rows = block.rows,
                        baseTextColor = baseTextColor,
                        fontSize = fontSize,
                        tagText = ::tag,
                        onCopyTable = { tableText ->
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = ClipData.newPlainText("Markdown Table", tableText)
                            clipboard?.setPrimaryClip(clip)
                            Toast.makeText(context, "Table copied to clipboard", Toast.LENGTH_SHORT).show()
                        },
                        modifier = targetModifier,
                    )
                }

                is MarkdownBlock.Blockquote -> {
                    val indentDp = ((block.depth - 1).coerceAtLeast(0) * 10).dp
                    Row(
                        modifier = targetModifier
                            .fillMaxWidth()
                            .padding(start = indentDp)
                            .height(IntrinsicSize.Min)
                            .background(quoteBg, RoundedCornerShape(6.dp)),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .background(
                                    accentColor.copy(alpha = 0.75f),
                                    RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp),
                                ),
                        )
                        val quotedLines = remember(block.lines, baseTextColor, activeQuery, tagText) {
                            block.lines.filter { it.isNotBlank() }.map {
                                tag(MathSymbolFormatter.parseInlineMarkdownWithMath(it, baseTextColor))
                            }
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            for (qLine in quotedLines) {
                                Text(
                                    text = qLine,
                                    color = baseTextColor.copy(alpha = 0.9f),
                                    fontSize = fontSize,
                                    fontStyle = FontStyle.Italic,
                                    lineHeight = (fontSize.value * 1.45f).sp,
                                )
                            }
                        }
                    }
                }

                MarkdownBlock.HorizontalRule -> {
                    HorizontalDivider(
                        color = dividerColor,
                        thickness = 1.dp,
                        modifier = targetModifier.padding(vertical = 4.dp),
                    )
                }

                is MarkdownBlock.TaskItem -> {
                    Row(
                        modifier = targetModifier
                            .fillMaxWidth()
                            .padding(start = (block.indentLevel * 16).dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = if (block.checked) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                            contentDescription = if (block.checked) "Completed task" else "Incomplete task",
                            tint = if (block.checked) {
                                if (isLight) Color(0xFF2E7D32) else Color(0xFF81C784)
                            } else {
                                if (isLight) Color(0xFF5A6675) else Color(0xFF90A4AE)
                            },
                            modifier = Modifier
                                .padding(top = 2.dp, end = 6.dp)
                                .size(16.dp),
                        )
                        val taskColor = if (block.checked) baseTextColor.copy(alpha = 0.65f) else baseTextColor
                        val annotated = remember(block.text, taskColor, activeQuery, tagText) {
                            tag(MathSymbolFormatter.parseInlineMarkdownWithMath(block.text, taskColor))
                        }
                        Text(
                            text = annotated,
                            color = taskColor,
                            fontSize = fontSize,
                            fontStyle = fontStyle,
                            textDecoration = if (block.checked) TextDecoration.LineThrough else TextDecoration.None,
                            lineHeight = (fontSize.value * 1.45f).sp,
                            onTextLayout = { if (isScrollTarget) textLayout = it },
                        )
                    }
                }

                is MarkdownBlock.ImageBlock -> {
                    Box(modifier = targetModifier) {
                        renderImageBlock?.invoke(block.alt, block.url)
                    }
                }

                is MarkdownBlock.MathBlock -> {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = cardBg,
                        modifier = targetModifier
                            .fillMaxWidth()
                            .border(1.dp, cardBorder, RoundedCornerShape(8.dp)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .horizontalScroll(rememberScrollState()),
                            contentAlignment = Alignment.Center,
                        ) {
                            val formatted = remember(block.formula, accentColor) {
                                MathSymbolFormatter.formatMathBlock(block.formula, accentColor)
                            }
                            val taggedFormula = remember(formatted, activeQuery, tagText) {
                                tag(formatted)
                            }
                            Text(
                                text = taggedFormula,
                                fontStyle = FontStyle.Italic,
                                fontFamily = FontFamily.Serif,
                                fontSize = (fontSize.value + 1f).sp,
                                color = accentColor,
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
    }

    val linkTarget = pendingLinkUrl
    if (linkTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingLinkUrl = null },
            title = { Text("Open link?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Verify the full destination URL before opening:")
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = cardBg,
                        border = BorderStroke(1.dp, cardBorder),
                    ) {
                        Text(
                            text = linkTarget,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = accentColor,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("URL", linkTarget))
                            Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                            pendingLinkUrl = null
                        },
                    ) {
                        Text("Copy URL")
                    }
                    TextButton(onClick = { pendingLinkUrl = null }) {
                        Text("Cancel")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingLinkUrl = null
                        runCatching { platformUriHandler.openUri(linkTarget) }
                    },
                ) {
                    Text("Open")
                }
            },
        )
    }
}

private fun blockMatchesQuery(block: MarkdownBlock, query: String): Boolean = when (block) {
    is MarkdownBlock.Header -> block.text.contains(query, ignoreCase = true)
    is MarkdownBlock.CodeBlock -> block.code.contains(query, ignoreCase = true)
    is MarkdownBlock.BulletItem -> block.text.contains(query, ignoreCase = true)
    is MarkdownBlock.Paragraph -> block.text.contains(query, ignoreCase = true)
    is MarkdownBlock.Table ->
        block.header.any { it.contains(query, ignoreCase = true) } ||
            block.rows.any { row -> row.any { it.contains(query, ignoreCase = true) } }
    is MarkdownBlock.ImageBlock -> block.alt.contains(query, ignoreCase = true)
    is MarkdownBlock.MathBlock -> block.formula.contains(query, ignoreCase = true)
    is MarkdownBlock.Blockquote -> block.lines.any { it.contains(query, ignoreCase = true) }
    MarkdownBlock.HorizontalRule -> false
    is MarkdownBlock.TaskItem -> block.text.contains(query, ignoreCase = true)
}
