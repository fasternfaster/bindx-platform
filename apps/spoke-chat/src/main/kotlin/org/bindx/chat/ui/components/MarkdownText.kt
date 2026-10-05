package org.bindx.chat.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.ui.selection.ConversationalClipboardManager
import org.bindx.runtime.common.ui.MathSymbolFormatter

sealed class MarkdownBlock {
    data class Header(val level: Int, val text: String) : MarkdownBlock()
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock()
    data class ImageBlock(val alt: String, val url: String) : MarkdownBlock()
    data class BulletItem(val bullet: String, val text: String, val indentLevel: Int = 0) : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
    data class Table(val header: List<String>, val rows: List<List<String>>) : MarkdownBlock()
}

fun getHeaderStyle(level: Int, onSurface: Color): Pair<androidx.compose.ui.unit.TextUnit, Color> {
    val headingBase = if (onSurface != Color.Unspecified) onSurface else Color(0xFFECEFF1)
    return when (level) {
        1 -> 19.sp to headingBase
        2 -> 16.sp to Color(0xFF80D8FF)
        else -> 14.5.sp to headingBase
    }
}

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    baseTextColor: Color = Color(0xFFECEFF1),
    fontSize: androidx.compose.ui.unit.TextUnit = 14.sp,
    fontStyle: FontStyle = FontStyle.Normal,
    bubbleId: String? = null,
    speakerLabel: String? = null,
    latencyMs: Long = 0L,
    showMetrics: Boolean = false,
) {
    val context = LocalContext.current
    val detailLines = remember(markdown) { ImagePanelDetails.toDisplayLines(markdown) }
    val visibleMarkdown = remember(markdown) { ImagePanelDetails.stripMarkers(markdown) }
    val blocks = remember(visibleMarkdown) { parseMarkdownBlocks(visibleMarkdown) }

    fun tagText(annotated: AnnotatedString): AnnotatedString = if (!bubbleId.isNullOrBlank() && !speakerLabel.isNullOrBlank()) {
        ConversationalClipboardManager.tagBubbleText(bubbleId, speakerLabel, annotated)
    } else {
        annotated
    }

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
                        text = tagText(parseInlineMarkdown(block.text, headerColor)),
                        color = headerColor,
                        fontSize = headerSize,
                        fontWeight = FontWeight.Bold,
                        fontStyle = fontStyle,
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                    )
                }

                is MarkdownBlock.CodeBlock -> {
                    CodeBlockCard(
                        language = block.language,
                        code = block.code,
                        onCopy = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = ClipData.newPlainText(block.language.ifBlank { "Code" }, block.code)
                            clipboard?.setPrimaryClip(clip)
                            Toast.makeText(context, "Code copied to clipboard", Toast.LENGTH_SHORT).show()
                        },
                        bubbleId = bubbleId,
                        speakerLabel = speakerLabel,
                    )
                }

                is MarkdownBlock.BulletItem -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (block.indentLevel * 12).dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = tagText(AnnotatedString(block.bullet)),
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Bold,
                            fontSize = fontSize,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text(
                            text = tagText(parseInlineMarkdown(block.text, baseTextColor)),
                            color = baseTextColor,
                            fontSize = fontSize,
                            fontStyle = fontStyle,
                            lineHeight = (fontSize.value * 1.45f).sp,
                        )
                    }
                }

                is MarkdownBlock.Paragraph -> {
                    Text(
                        text = tagText(parseInlineMarkdown(block.text, baseTextColor)),
                        color = baseTextColor,
                        fontSize = fontSize,
                        fontStyle = fontStyle,
                        lineHeight = (fontSize.value * 1.45f).sp,
                    )
                }

                is MarkdownBlock.Table -> {
                    MarkdownTable(
                        block = block,
                        baseTextColor = baseTextColor,
                        fontSize = fontSize,
                        tagText = ::tagText,
                    )
                }

                is MarkdownBlock.ImageBlock -> {
                    DisableSelection {
                        ImagePreviewCard(alt = block.alt, url = block.url, latencyMs = latencyMs, showMetrics = showMetrics, detailLines = detailLines)
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownTable(
    block: MarkdownBlock.Table,
    baseTextColor: Color,
    fontSize: androidx.compose.ui.unit.TextUnit,
    tagText: (AnnotatedString) -> AnnotatedString,
) {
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
                        text = tagText(parseInlineMarkdown(cell, baseTextColor)),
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

private val tableSeparatorRegex = Regex("^\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?$")

private fun splitTableRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

@Composable
fun CodeBlockCard(
    language: String,
    code: String,
    onCopy: () -> Unit,
    bubbleId: String? = null,
    speakerLabel: String? = null,
) {
    val langLabel = if (language.isNotBlank()) language.uppercase() else "CODE"

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF141414),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFF2C2C2C), RoundedCornerShape(10.dp)),
    ) {
        Column {
            // Header Bar with Language and Copy button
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
                }
            }

            // Code Content with syntax highlighting and horizontal scroll
            val highlightedCode = remember(code, language) {
                SyntaxHighlighter.highlight(code, language)
            }
            val finalCode = remember(highlightedCode, bubbleId, speakerLabel) {
                if (!bubbleId.isNullOrBlank() && !speakerLabel.isNullOrBlank()) {
                    ConversationalClipboardManager.tagBubbleText(bubbleId, speakerLabel, highlightedCode)
                } else {
                    highlightedCode
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp)
                    .horizontalScroll(rememberScrollState()),
            ) {
                Text(
                    text = finalCode,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                )
            }
        }
    }
}

@Composable
fun ImagePreviewCard(
    alt: String,
    url: String,
    latencyMs: Long = 0L,
    showMetrics: Boolean = false,
    detailLines: List<String> = emptyList(),
) {
    val context = LocalContext.current
    val fullscreenHost = LocalFullscreenImageHost.current
    var rawBitmap by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var sizeKb by remember(url) { mutableStateOf(0) }
    var detailsExpanded by remember(url) { mutableStateOf(false) }

    LaunchedEffect(url) {
        try {
            if (url.startsWith("data:image/")) {
                val base64Data = url.substringAfter("base64,")
                val decodedBytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
                val bmp = android.graphics.BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size)
                rawBitmap = bmp
                sizeKb = (decodedBytes.size / 1024).coerceAtLeast(1)
            } else {
                val uri = android.net.Uri.parse(url)
                if (uri.scheme == "file") {
                    val file = uri.path?.let { java.io.File(it) } ?: java.io.File(url.removePrefix("file://"))
                    if (file.exists() && file.canRead()) {
                        val bmp = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
                        if (bmp != null) {
                            rawBitmap = bmp
                            sizeKb = (file.length() / 1024).toInt().coerceAtLeast(1)
                        }
                    }
                } else if (uri.scheme == "content") {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val bytes = stream.readBytes()
                        val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        rawBitmap = bmp
                        sizeKb = (bytes.size / 1024).coerceAtLeast(1)
                    }
                } else {
                    val cleanPath = url.removePrefix("file://")
                    val file = java.io.File(cleanPath)
                    if (file.exists() && file.canRead()) {
                        val bmp = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
                        if (bmp != null) {
                            rawBitmap = bmp
                            sizeKb = (file.length() / 1024).toInt().coerceAtLeast(1)
                        }
                    }
                }
            }
        } catch (_: Exception) {}
    }

    val specsText = remember(rawBitmap, sizeKb, latencyMs, showMetrics) {
        val bmp = rawBitmap
        if (bmp != null) {
            val resStr = "${bmp.width}\u00d7${bmp.height} PNG"
            val kbStr = "$sizeKb KB"
            if (showMetrics && latencyMs > 0L) {
                "\u23f1\ufe0f %.1fs \u2022 %s \u2022 %s".format(java.util.Locale.US, latencyMs / 1000.0, resStr, kbStr)
            } else {
                "%s \u2022 %s".format(java.util.Locale.US, resStr, kbStr)
            }
        } else {
            ""
        }
    }

    fun openFullscreen() {
        val bmp = rawBitmap ?: return
        fullscreenHost?.show(bmp, alt, specsText)
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A)),
        border = BorderStroke(1.dp, Color(0xFF333333)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(280.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF242424))
                    .clickable(enabled = rawBitmap != null) { openFullscreen() },
                contentAlignment = Alignment.Center,
            ) {
                if (rawBitmap != null) {
                    androidx.compose.foundation.Image(
                        bitmap = rawBitmap!!.asImageBitmap(),
                        contentDescription = alt.ifBlank { "Generated Image" },
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.Image,
                            contentDescription = null,
                            tint = Color(0xFF888888),
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (alt.isNotBlank()) alt else "Loading image\u2026",
                            color = Color(0xFFAAAAAA),
                            fontSize = 12.sp,
                        )
                    }
                }
            }

            if (alt.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = alt,
                    fontSize = 12.sp,
                    color = Color(0xFFECEFF1),
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = specsText.ifBlank { "preview" },
                    fontSize = 11.sp,
                    color = Color(0xFF90A4AE),
                    fontWeight = FontWeight.Normal,
                    modifier = Modifier.weight(1f, fill = false),
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (detailLines.isNotEmpty()) {
                        IconButton(
                            onClick = { detailsExpanded = !detailsExpanded },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                if (detailsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = "Image details",
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    if (rawBitmap != null) {
                        // No eye/fullscreen icon - tapping the picture already opens fullscreen.
                        IconButton(
                            onClick = { ImageActionHelper.copyBitmapToClipboard(context, rawBitmap!!) },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "Copy Image",
                                tint = Color(0xFFB0BEC5),
                                modifier = Modifier.size(15.dp),
                            )
                        }
                        IconButton(
                            onClick = { ImageActionHelper.saveBitmapToGallery(context, rawBitmap!!, alt) },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Icons.Default.Download,
                                contentDescription = "Save to Gallery",
                                tint = Color(0xFF00E676),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = detailsExpanded && detailLines.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, start = 4.dp, end = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    for (line in detailLines) {
                        Text(
                            text = line,
                            fontSize = 11.sp,
                            color = Color(0xFFB0BEC5),
                        )
                    }
                }
            }
        }
    }
}

fun parseMarkdownBlocks(input: String): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    val lines = input.lines()
    var i = 0

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.startsWith("<!--") && trimmed.endsWith("-->")) {
            i++
            continue
        }

        // 0. Image block: ![alt](url)
        val imageMatch = Regex("^!\\[(.*?)\\]\\((.*?)\\)$").find(trimmed)
        if (imageMatch != null) {
            val alt = imageMatch.groupValues[1]
            val url = imageMatch.groupValues[2]
            blocks.add(MarkdownBlock.ImageBlock(alt, url))
            i++
            continue
        }

        // 1. Code block
        if (trimmed.startsWith("```")) {
            val language = trimmed.removePrefix("```").trim()
            val codeBuilder = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeBuilder.append(lines[i]).append("\n")
                i++
            }
            blocks.add(MarkdownBlock.CodeBlock(language, codeBuilder.toString().trimEnd()))
            i++
            continue
        }

        // 1b. Table: header row, separator row (|:--- |:---), then body rows
        if (trimmed.startsWith("|") && i + 1 < lines.size && lines[i + 1].trim().let { it.contains("-") && tableSeparatorRegex.matches(it) }) {
            val header = splitTableRow(trimmed)
            val rows = mutableListOf<List<String>>()
            i += 2
            while (i < lines.size && lines[i].trim().startsWith("|")) {
                rows.add(splitTableRow(lines[i]))
                i++
            }
            blocks.add(MarkdownBlock.Table(header, rows))
            continue
        }

        // 2. Headers
        if (trimmed.startsWith("#")) {
            val hashCount = trimmed.takeWhile { it == '#' }.length
            val content = trimmed.substring(hashCount).trim()
            blocks.add(MarkdownBlock.Header(hashCount, content))
            i++
            continue
        }

        // 3. Bullet points or numbered lists or sub-bullets
        val isBullet = trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") || trimmed.startsWith("↳ ")
        val isNumbered = Regex("^\\d+\\.\\s+").containsMatchIn(trimmed)

        if (isBullet || isNumbered) {
            val indent = (line.length - line.trimStart().length) / 2
            val bulletPrefix: String
            val content: String
            if (isNumbered) {
                val match = Regex("^(\\d+\\.)\\s+(.*)").find(trimmed)
                bulletPrefix = match?.groupValues?.get(1) ?: "•"
                content = match?.groupValues?.get(2) ?: trimmed
            } else if (trimmed.startsWith("↳ ")) {
                bulletPrefix = "↳"
                content = trimmed.removePrefix("↳ ").trim()
            } else {
                bulletPrefix = "•"
                content = trimmed.replace(Regex("^[-*?]\\s+"), "")
            }
            blocks.add(MarkdownBlock.BulletItem(bulletPrefix, content, indentLevel = indent))
            i++
            continue
        }

        // 4. Regular paragraph (if not blank)
        if (trimmed.isNotBlank()) {
            blocks.add(MarkdownBlock.Paragraph(line))
        }

        i++
    }

    return blocks
}

/**
 * Parses inline markdown: math symbols, exponents, $...$, **bold**, *italic*, and `inline code`.
 */
fun parseInlineMarkdown(text: String, defaultColor: Color): AnnotatedString =
    MathSymbolFormatter.parseInlineMarkdownWithMath(text, defaultColor)

