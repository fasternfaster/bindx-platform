package org.bindx.runtime.ui.inspector

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.delay
import org.bindx.runtime.common.ui.MathSymbolFormatter
import org.bindx.runtime.common.ui.html.HtmlPreviewCard
import org.bindx.runtime.common.ui.markdown.CommonMarkdownRenderer
import org.bindx.runtime.common.ui.markdown.MarkdownBlock
import org.bindx.runtime.common.ui.markdown.MarkdownParser
import org.bindx.runtime.common.ui.selection.ConversationalClipboardManager

/** True when the Inspector `Images` filter chip is off: images render as compact thumbnail bars (INSP-01.2.2). */
val LocalInspectorImagesCollapsed = compositionLocalOf { false }

@Composable
fun InspectorRichMediaContent(
    text: String,
    modality: String,
    /** Typed audit `audioUri` for this bubble (TTS output or STT input); drives the audio player. */
    audioUri: String? = null,
    /** Typed audit `imageUri` for this bubble (generated image PNG); drives the image viewer without scanning `text`. */
    imageUri: String? = null,
    baseTextColor: Color = Color(0xFFE8F5E9),
    bubbleId: String? = null,
    speakerLabel: String? = null,
    sessionId: String? = null,
    sessionHeader: String? = null,
    durationMs: Long = 0L,
    detailLines: List<String> = emptyList(),
    /** Inpaint/uncrop/img2img source and mask files: the image renders as original | mask | generated thumbnails. */
    editSourceUri: String? = null,
    editMaskUri: String? = null,
) {
    val context = LocalContext.current

    fun tagContent(raw: CharSequence): androidx.compose.ui.text.AnnotatedString = if (!bubbleId.isNullOrBlank() && !speakerLabel.isNullOrBlank()) {
        ConversationalClipboardManager.tagBubbleText(
            bubbleId = bubbleId,
            speakerLabel = speakerLabel,
            sessionId = sessionId,
            sessionHeader = sessionHeader,
            text = raw,
        )
    } else if (raw is androidx.compose.ui.text.AnnotatedString) {
        raw
    } else {
        androidx.compose.ui.text.AnnotatedString(raw.toString())
    }

    if (text.isBlank() && imageUri.isNullOrBlank() && audioUri.isNullOrBlank()) {
        Text(
            text = "(No content recorded)",
            fontSize = 12.sp,
            color = Color.Gray,
        )
        return
    }

    val renderHtmlCodeBlock: @Composable (MarkdownBlock.CodeBlock) -> Boolean = { block ->
        if (block.isClosed && MarkdownParser.isHtmlLanguage(block.language)) {
            DisableSelection {
                HtmlPreviewCard(source = block.code, language = block.language)
            }
            true
        } else {
            false
        }
    }

    // 1. Image Detection: typed `imageUri` first, falling back to Markdown image ![alt](...) for user attachments.
    val imageRegex = Regex("!\\[(.*?)\\]\\((.*?)\\)")
    val imageMatch = if (imageUri.isNullOrBlank()) imageRegex.find(text) else null
    val imageUrl = imageUri?.takeIf { it.isNotBlank() } ?: imageMatch?.groupValues?.get(2)

    if (imageUrl != null) {
        val altText = if (!imageUri.isNullOrBlank()) "" else imageMatch?.groupValues?.get(1).orEmpty()
        val textWithoutImage = if (imageMatch != null) text.replace(imageMatch.value, "").trim() else text.trim()

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (textWithoutImage.isNotBlank()) {
                CommonMarkdownRenderer(
                    markdown = textWithoutImage,
                    baseTextColor = baseTextColor,
                    fontSize = 12.sp,
                    tagText = ::tagContent,
                    renderCodeBlock = renderHtmlCodeBlock,
                )
            }

            // Decode image from Base64 or File
            var bitmap by remember(imageUrl) { mutableStateOf<Bitmap?>(null) }
            var imageSpecs by remember(imageUrl, durationMs) { mutableStateOf("") }
            var decodeDone by remember(imageUrl) { mutableStateOf(false) }
            val fullscreenHost = LocalInspectorFullscreenImageHost.current

            LaunchedEffect(imageUrl, durationMs) {
                // Decode on a worker thread: a full-size PNG (file or inline data URI) is ~0.7 MB.
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    if (imageUrl.startsWith("data:image/")) {
                        try {
                            val base64Content = imageUrl.substringAfter("base64,")
                            val bytes = android.util.Base64.decode(base64Content, android.util.Base64.DEFAULT)
                            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            bitmap = bmp
                            val sizeKb = (bytes.size / 1024).coerceAtLeast(1)
                            val durStr = if (durationMs > 0L) "⏱️ %.1fs • ".format(Locale.US, durationMs / 1000.0) else ""
                            imageSpecs = "${durStr}${bmp.width} × ${bmp.height} px PNG • $sizeKb KB"
                        } catch (_: Exception) {}
                    } else {
                        try {
                            val pathStr = imageUrl.removePrefix("file://")
                            val cleanPath = if (pathStr.startsWith("/") && pathStr.length > 2 && pathStr[2] == ':') pathStr.substring(1) else pathStr
                            var file = File(cleanPath)
                            if (!file.exists() && !file.isAbsolute) {
                                val inCache = File(File(context.cacheDir, org.bindx.runtime.privacy.AuditRetention.ATTACHMENT_CACHE_DIR), cleanPath)
                                if (inCache.exists()) file = inCache
                            }
                            if (file.exists()) {
                                val bmp = BitmapFactory.decodeFile(file.absolutePath)
                                if (bmp != null) {
                                    bitmap = bmp
                                    val sizeKb = (file.length() / 1024).toInt().coerceAtLeast(1)
                                    val durStr = if (durationMs > 0L) "⏱️ %.1fs • ".format(Locale.US, durationMs / 1000.0) else ""
                                    val ext = if (file.extension.equals("jpg", ignoreCase = true) || file.extension.equals("jpeg", ignoreCase = true)) {
                                        "JPEG"
                                    } else if (file.extension.equals("png", ignoreCase = true)) {
                                        "PNG"
                                    } else {
                                        file.extension.uppercase().ifBlank { "IMAGE" }
                                    }
                                    imageSpecs = "${durStr}${bmp.width} × ${bmp.height} px $ext • $sizeKb KB"
                                }
                            }
                        } catch (_: Exception) {}
                    }
                }
                decodeDone = true
            }

            fun openFullscreen() {
                val bmp = bitmap ?: return
                fullscreenHost?.show(bmp, altText, imageSpecs)
            }

            var detailsExpanded by remember(imageUrl) { mutableStateOf(false) }
            val globalCollapsed = LocalInspectorImagesCollapsed.current
            var imageCollapsed by remember(imageUrl, globalCollapsed) { mutableStateOf(globalCollapsed) }
            // INSP-06.1: when callers omit detailLines (e.g. user attachment), still expose Info
            // with file/URI metadata so Inspector matches Spoke Chat's details affordance.
            val effectiveDetailLines = remember(detailLines, imageUrl, imageSpecs) {
                if (detailLines.isNotEmpty()) {
                    detailLines
                } else {
                    inspectorAttachmentDetailLines(imageUrl, imageSpecs)
                }
            }
            if (imageCollapsed) {
                DisableSelection {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF151B22))
                                .border(BorderStroke(1.dp, Color(0xFF2C3949)), RoundedCornerShape(6.dp))
                                .clickable(enabled = bitmap != null) { openFullscreen() },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap!!.asImageBitmap(),
                                    contentDescription = altText.ifBlank { "Generated Image" },
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                        }
                        IconButton(
                            onClick = { imageCollapsed = false },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = "Expand image",
                                tint = Color(0xFFB0BEC5),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            } else {
                DisableSelection {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1B232D))
                            .border(BorderStroke(1.dp, Color(0xFF2C3949)), RoundedCornerShape(8.dp))
                            .padding(6.dp),
                    ) {
                        if (editSourceUri != null) {
                            InspectorEditThumbnails(
                                sourceUri = editSourceUri,
                                maskUri = editMaskUri,
                                generated = bitmap,
                                generatedMissing = decodeDone && bitmap == null,
                                onOpenGenerated = { openFullscreen() },
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(if (imageCollapsed) 56.dp else 240.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF151B22))
                                    .clickable(enabled = bitmap != null) { openFullscreen() },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (bitmap != null) {
                                    Image(
                                        bitmap = bitmap!!.asImageBitmap(),
                                        contentDescription = altText.ifBlank { "Generated Image" },
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Fit,
                                    )
                                } else {
                                    Text(if (decodeDone) "image file missing" else "loading…", fontSize = 12.sp, color = Color(0xFF90A4AE))
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f, fill = false),
                            ) {
                                Text(
                                    text = imageSpecs.ifBlank { "Image Attachment (${altText.ifBlank { "Generated" }})" },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFFB0BEC5),
                                )
                            }

                            // INSP-06.1 parity with Spoke Chat: Info + copy + download.
                            // Collapse keeps the chevron (Inspector-only). No eye/fullscreen icon ?
                            // tapping the picture already opens fullscreen (same as Spoke).
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = { imageCollapsed = !imageCollapsed },
                                    modifier = Modifier.size(26.dp),
                                ) {
                                    Icon(
                                        if (imageCollapsed) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                                        contentDescription = if (imageCollapsed) "Expand image" else "Collapse image",
                                        tint = Color(0xFFB0BEC5),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                if (effectiveDetailLines.isNotEmpty()) {
                                    IconButton(
                                        onClick = { detailsExpanded = !detailsExpanded },
                                        modifier = Modifier.size(26.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Info,
                                            contentDescription = "Image details",
                                            tint = Color(0xFF80D8FF),
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                }
                                if (bitmap != null) {
                                    IconButton(
                                        onClick = { copyInspectorBitmapToClipboard(context, bitmap!!) },
                                        modifier = Modifier.size(26.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.ContentCopy,
                                            contentDescription = "Copy Image",
                                            tint = Color(0xFFB0BEC5),
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }

                                    IconButton(
                                        onClick = { saveInspectorBitmapToGallery(context, bitmap!!, altText) },
                                        modifier = Modifier.size(26.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Download,
                                            contentDescription = "Save to Gallery",
                                            tint = Color(0xFF00E676),
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                }
                            }
                        }
                        AnimatedVisibility(visible = detailsExpanded && effectiveDetailLines.isNotEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    "Image settings",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFCE93D8),
                                )
                                for (line in effectiveDetailLines) {
                                    Text(line, fontSize = 11.sp, color = Color(0xFFB0BEC5))
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }

    // 2. Audio: the typed audit audioUri column, never text sniffing.
    if (audioUri != null) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CommonMarkdownRenderer(
                markdown = text,
                baseTextColor = baseTextColor,
                fontSize = 12.sp,
                tagText = ::tagContent,
                renderCodeBlock = renderHtmlCodeBlock,
            )
            DisableSelection {
                InspectorAudioPlayerCard(modality = modality, audioUri = audioUri)
            }
        }
        return
    }

    // Default: Rich markdown and math formatting
    CommonMarkdownRenderer(
        markdown = text,
        baseTextColor = baseTextColor,
        fontSize = 12.sp,
        tagText = ::tagContent,
        renderCodeBlock = renderHtmlCodeBlock,
    )
}

/** Original | mask | generated strip for image-edit turns; each thumbnail opens fullscreen on tap. */
@Composable
private fun InspectorEditThumbnails(
    sourceUri: String,
    maskUri: String?,
    generated: Bitmap?,
    generatedMissing: Boolean,
    onOpenGenerated: () -> Unit,
) {
    val fullscreenHost = LocalInspectorFullscreenImageHost.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InspectorFileThumbnail("Original", sourceUri) { bmp -> fullscreenHost?.show(bmp, "Original", "${bmp.width} × ${bmp.height} px") }
        if (maskUri != null) {
            InspectorFileThumbnail("Mask", maskUri) { bmp -> fullscreenHost?.show(bmp, "Mask", "${bmp.width} × ${bmp.height} px") }
        }
        InspectorThumbnailCell("Generated", generated, generatedMissing, onOpenGenerated)
    }
}

@Composable
private fun InspectorFileThumbnail(label: String, uri: String, onOpen: (Bitmap) -> Unit) {
    var bmp by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var done by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching { BitmapFactory.decodeFile(uri.removePrefix("file://")) }.getOrNull()
        }
        done = true
    }
    InspectorThumbnailCell(label, bmp, done && bmp == null) { bmp?.let(onOpen) }
}

@Composable
private fun InspectorThumbnailCell(label: String, bmp: Bitmap?, missing: Boolean, onOpen: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF151B22))
                .border(BorderStroke(1.dp, Color(0xFF2C3949)), RoundedCornerShape(6.dp))
                .clickable(enabled = bmp != null) { onOpen() },
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null) {
                Image(bitmap = bmp.asImageBitmap(), contentDescription = label, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Text(if (missing) "missing" else "…", fontSize = 10.sp, color = Color(0xFF90A4AE))
            }
        }
        Text(label, fontSize = 10.sp, color = Color(0xFFB0BEC5), modifier = Modifier.padding(top = 2.dp))
    }
}

/**
 * Fallback INSP-06.1 detail lines for Inspector image panels when typed diffusion /
 * upload metadata was not passed in (common for user-attached audit images).
 */
internal fun inspectorAttachmentDetailLines(
    imageUrl: String,
    imageSpecs: String,
): List<String> {
    if (imageUrl.startsWith("data:image/")) {
        return listOfNotNull(
            imageSpecs.takeIf { it.isNotBlank() }?.let { "Specs: $it" },
            "Source: inline data URI",
        )
    }
    val pathStr = imageUrl.removePrefix("file://")
    val cleanPath =
        if (pathStr.startsWith("/") && pathStr.length > 2 && pathStr[2] == ':') {
            pathStr.substring(1)
        } else {
            pathStr
        }
    val file = File(cleanPath)
    val name = file.name.takeIf { it.isNotBlank() && it != "." && it != ".." }
    return listOfNotNull(
        name?.let { "File: $it" },
        imageSpecs.takeIf { it.isNotBlank() }?.let { "Specs: $it" },
        imageUrl.takeIf { it.isNotBlank() }?.let { "URI: $it" },
    )
}
