package org.bindx.runtime.common.ui.html

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.syntax.SyntaxHighlighter

/**
 * Activity-hosted fullscreen HTML/Canvas preview overlay state (`SPOKE-02.10`).
 */
class FullscreenHtmlPreviewHostState {
    var source by mutableStateOf<String?>(null)
        private set

    fun open(htmlSource: String) {
        source = htmlSource
    }

    fun dismiss() {
        source = null
    }
}

val LocalFullscreenHtmlPreviewHost = staticCompositionLocalOf<FullscreenHtmlPreviewHostState?> { null }

/**
 * Fullscreen sandboxed interactive HTML/Canvas preview hosted inside Activity content.
 */
@Composable
fun FullscreenHtmlPreviewViewer(
    source: String,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)

    val context = LocalContext.current
    val defaultAllowWeb = LocalDefaultAllowExternalWebPreview.current
    var showCode by remember(source) { mutableStateOf(false) }
    var allowExternalWeb by remember(source, defaultAllowWeb) { mutableStateOf(defaultAllowWeb) }
    val staticExternalHosts = remember(source) { HtmlPreviewSandbox.detectExternalWebHosts(source) }
    val runtimeBlockedHosts = remember(source) { mutableStateListOf<String>() }
    val previewErrors = remember(source, allowExternalWeb) { mutableStateListOf<String>() }
    val externalHosts = (staticExternalHosts + runtimeBlockedHosts).distinct()
    val previewController = remember(source) { HtmlPreviewController() }
    val highlightedSource = remember(source) { SyntaxHighlighter.highlight(source, "html") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xF50A0E14))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xCC111827))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "HTML PREVIEW",
                    color = Color(0xFF9E9E9E),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!showCode) {
                        IconButton(
                            onClick = { previewController.goBack() },
                            enabled = previewController.canGoBack,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = if (previewController.canGoBack) Color(0xFF80D8FF) else Color(0xFF546E7A),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(
                            onClick = { previewController.goForward() },
                            enabled = previewController.canGoForward,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = "Forward",
                                tint = if (previewController.canGoForward) Color(0xFF80D8FF) else Color(0xFF546E7A),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(
                            onClick = { previewController.reload() },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Reload",
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    TextButton(
                        onClick = { showCode = !showCode },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Icon(
                            imageVector = if (showCode) Icons.Default.PlayArrow else Icons.Default.Code,
                            contentDescription = if (showCode) "Preview" else "Code",
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (showCode) "Preview" else "Code",
                            color = Color(0xFF80D8FF),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    TextButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("html", source))
                            Toast.makeText(context, "HTML copied to clipboard", Toast.LENGTH_SHORT).show()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy",
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Copy",
                            color = Color(0xFF80D8FF),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = Color.White,
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Color(0xFF121417)),
            ) {
                if (showCode) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp),
                    ) {
                        Text(
                            text = highlightedSource,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            color = Color(0xFFECEFF1),
                            lineHeight = 18.sp,
                        )
                    }
                } else {
                    HtmlPreviewWebView(
                        rawHtml = source,
                        modifier = Modifier.fillMaxSize(),
                        controller = previewController,
                        allowExternalWeb = allowExternalWeb,
                        onBlockedExternalHost = { host ->
                            if (host !in runtimeBlockedHosts) {
                                runtimeBlockedHosts.add(host)
                            }
                        },
                        onPreviewError = { err ->
                            if (err !in previewErrors) {
                                previewErrors.add(err)
                                if (previewErrors.size > 20) {
                                    previewErrors.removeAt(0)
                                }
                            }
                        },
                    )
                    HtmlPreviewErrorOverlay(
                        errors = previewErrors,
                        onDismiss = { previewErrors.clear() },
                    )
                    HtmlPreviewExternalOverlay(
                        externalHosts = externalHosts,
                        allowExternalWeb = allowExternalWeb,
                        onAllowExternalWebChange = { allowExternalWeb = it },
                        onOpenInBrowser = { HtmlPreviewBrowserLauncher.openInBrowser(context, source) },
                    )
                }
            }
        }
    }
}
