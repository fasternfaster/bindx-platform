package org.bindx.chat.ui.components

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
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.runtime.common.ui.MathSymbolFormatter
import org.bindx.runtime.common.ui.markdown.CommonMarkdownRenderer
import org.bindx.runtime.common.ui.markdown.MarkdownParser
import org.bindx.runtime.common.ui.selection.ConversationalClipboardManager
import org.bindx.runtime.common.ui.syntax.SyntaxHighlighter
import android.content.ClipData

typealias MarkdownBlock = org.bindx.runtime.common.ui.markdown.MarkdownBlock

fun getHeaderStyle(level: Int, onSurface: Color): Pair<androidx.compose.ui.unit.TextUnit, Color> = org.bindx.runtime.common.ui.markdown.getHeaderStyle(level, onSurface)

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
    /** Typed generated-image settings (`MessageNode.imageSettingsJson`). */
    imageSettingsJson: String? = null,
) {
    val detailLines = remember(imageSettingsJson) {
        imageSettingsJson?.let { ImagePanelDetails.linesFromJson(it) }.orEmpty()
    }

    CommonMarkdownRenderer(
        markdown = markdown,
        modifier = modifier,
        baseTextColor = baseTextColor,
        fontSize = fontSize,
        fontStyle = fontStyle,
        tagText = { annotated ->
            if (!bubbleId.isNullOrBlank() && !speakerLabel.isNullOrBlank()) {
                ConversationalClipboardManager.tagBubbleText(bubbleId, speakerLabel, text = annotated)
            } else {
                annotated
            }
        },
        highlightCode = { code, lang -> SyntaxHighlighter.highlight(code, lang) },
        renderImageBlock = { alt, url ->
            DisableSelection {
                ImagePreviewCard(
                    alt = alt,
                    url = url,
                    latencyMs = latencyMs,
                    showMetrics = showMetrics,
                    detailLines = detailLines,
                )
            }
        },
    )
}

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
                    ConversationalClipboardManager.tagBubbleText(bubbleId, speakerLabel, text = highlightedCode)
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
                // Decode off main thread — history reopen with a complete PNG must not ANR.
                val (bmp, kb) = withContext(Dispatchers.Default) {
                    val base64Data = url.substringAfter("base64,")
                    val decodedBytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
                    val decoded = android.graphics.BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size)
                    decoded to (decodedBytes.size / 1024).coerceAtLeast(1)
                }
                rawBitmap = bmp
                sizeKb = kb
            } else {
                // File / content decode off main too: generated images and diffusion previews
                // arrive as file:// URIs since typed image delivery (SPEC_IPC §2.3.1).
                val decoded = withContext(Dispatchers.IO) {
                    val uri = android.net.Uri.parse(url)
                    if (uri.scheme == "content") {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            val bytes = stream.readBytes()
                            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                ?.let { it to (bytes.size / 1024).coerceAtLeast(1) }
                        }
                    } else {
                        val file = if (uri.scheme == "file") {
                            uri.path?.let { java.io.File(it) } ?: java.io.File(url.removePrefix("file://"))
                        } else {
                            java.io.File(url.removePrefix("file://"))
                        }
                        if (file.exists() && file.canRead()) {
                            android.graphics.BitmapFactory.decodeFile(file.absolutePath)
                                ?.let { it to (file.length() / 1024).toInt().coerceAtLeast(1) }
                        } else {
                            null
                        }
                    }
                }
                if (decoded != null) {
                    rawBitmap = decoded.first
                    sizeKb = decoded.second
                }
            }
        } catch (_: Exception) {}
    }

    val specsText = remember(rawBitmap, sizeKb, latencyMs, showMetrics, url) {
        val bmp = rawBitmap
        if (bmp != null) {
            val format = if (url.startsWith("data:image/jpeg") || url.endsWith(".jpg") || url.endsWith(".jpeg")) "JPEG" else "PNG"
            val resStr = "${bmp.width}\u00d7${bmp.height} $format"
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
                                Icons.Default.Info,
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

fun parseMarkdownBlocks(input: String): List<MarkdownBlock> = MarkdownParser.parseMarkdownBlocks(input)

/**
 * Parses inline markdown: math symbols, exponents, $...$, **bold**, *italic*, and `inline code`.
 */
fun parseInlineMarkdown(text: String, defaultColor: Color): AnnotatedString = MathSymbolFormatter.parseInlineMarkdownWithMath(text, defaultColor)
