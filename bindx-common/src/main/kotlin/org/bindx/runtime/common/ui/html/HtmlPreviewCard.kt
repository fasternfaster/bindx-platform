package org.bindx.runtime.common.ui.html

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.UUID
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.markdown.CodeBlockPalette
import org.bindx.runtime.common.ui.markdown.CollapsibleCodeBody
import org.bindx.runtime.common.ui.markdown.LocalCodeBlockDarkTheme
import org.bindx.runtime.common.ui.syntax.SyntaxHighlighter

/**
 * Chat-wide single-live-WebView coordinator (`SPOKE-28.3`).
 * Whenever one preview card activates its WebView, all other cards in the stream automatically
 * switch back to Code view or a compact card to bound WebView memory/GPU overhead on Android.
 */
class ActiveHtmlPreviewCoordinator {
    var activePreviewId by mutableStateOf<String?>(null)
        private set

    fun activate(id: String) {
        activePreviewId = id
    }

    fun deactivate(id: String) {
        if (activePreviewId == id) {
            activePreviewId = null
        }
    }
}

val LocalActiveHtmlPreviewCoordinator = staticCompositionLocalOf<ActiveHtmlPreviewCoordinator?> { null }

/**
 * Default value for allowing HTTPS external subresources inside sandboxed HTML previews (`SPOKE-28.4`).
 */
val LocalDefaultAllowExternalWebPreview = compositionLocalOf { false }

/**
 * External hostnames trusted for the active chat across verification and previews (`SPOKE-28.2`).
 */
val LocalTrustedPreviewHosts = compositionLocalOf<Set<String>> { emptySet() }

/**
 * Callback invoked when the user allows external web hosts in a preview card so the trust
 * persists for the rest of the chat.
 */
val LocalTrustPreviewHostsAction = staticCompositionLocalOf<((List<String>) -> Unit)?> { null }

/**
 * Inline card for closed HTML code fences (`SPOKE-02.10`) offering Code vs sandboxed Preview,
 * clipboard copy, optional 1-tap "Open in Canvas" (`SPOKE-28.4`), and optional fullscreen expansion.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HtmlPreviewCard(
    source: String,
    language: String = "html",
    onOpenFullscreen: (() -> Unit)? = null,
    onOpenInCanvas: (() -> Unit)? = null,
    initialShowPreview: Boolean = false,
    previewId: String? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coordinator = LocalActiveHtmlPreviewCoordinator.current
    val defaultAllowWeb = LocalDefaultAllowExternalWebPreview.current
    val trustedHosts = LocalTrustedPreviewHosts.current
    val trustHostsAction = LocalTrustPreviewHostsAction.current
    val cardId = remember(previewId) { previewId ?: UUID.randomUUID().toString() }
    var showPreview by remember(source, initialShowPreview) { mutableStateOf(initialShowPreview) }

    LaunchedEffect(showPreview, coordinator) {
        if (showPreview) {
            coordinator?.activate(cardId)
        } else {
            coordinator?.deactivate(cardId)
        }
    }
    LaunchedEffect(coordinator?.activePreviewId) {
        val active = coordinator?.activePreviewId
        if (showPreview && active != null && active != cardId) {
            showPreview = false
        }
    }
    val staticExternalHosts = remember(source) { HtmlPreviewSandbox.detectExternalWebHosts(source) }
    val runtimeBlockedHosts = remember(source) { mutableStateListOf<String>() }
    val externalHosts = (staticExternalHosts + runtimeBlockedHosts).distinct()
    val allHostsTrusted = externalHosts.isNotEmpty() && externalHosts.all { it in trustedHosts }
    var allowExternalWeb by remember(source, defaultAllowWeb, allHostsTrusted) {
        mutableStateOf(defaultAllowWeb || allHostsTrusted)
    }
    val previewErrors = remember(source, allowExternalWeb) { mutableStateListOf<String>() }
    val previewController = remember(source) { HtmlPreviewController() }
    val topRequester = remember { BringIntoViewRequester() }
    val resolvedLang = language.ifBlank { "html" }
    val darkCodeTheme = LocalCodeBlockDarkTheme.current
    val palette = CodeBlockPalette.forDark(darkCodeTheme)
    val highlightedSource = remember(source, resolvedLang, darkCodeTheme) {
        SyntaxHighlighter.highlight(source, resolvedLang, darkTheme = darkCodeTheme)
    }
    val cardShape = RoundedCornerShape(10.dp)
    val headerShape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)

    Column(
        modifier = modifier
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
                        text = resolvedLang.uppercase(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.titleText,
                        fontFamily = FontFamily.Monospace,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (showPreview) {
                            IconButton(
                                onClick = { previewController.goBack() },
                                enabled = previewController.canGoBack,
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = if (previewController.canGoBack) Color(0xFF80D8FF) else Color(0xFF546E7A),
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            IconButton(
                                onClick = { previewController.goForward() },
                                enabled = previewController.canGoForward,
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = "Forward",
                                    tint = if (previewController.canGoForward) Color(0xFF80D8FF) else Color(0xFF546E7A),
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    previewErrors.clear()
                                    previewController.reload()
                                },
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Reload",
                                    tint = Color(0xFF80D8FF),
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                        TextButton(
                            onClick = { showPreview = !showPreview },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(28.dp),
                        ) {
                            Icon(
                                imageVector = if (showPreview) Icons.Default.Code else Icons.Default.PlayArrow,
                                contentDescription = if (showPreview) "Code" else "Preview",
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (showPreview) "Code" else "Preview",
                                fontSize = 11.sp,
                                color = Color(0xFF80D8FF),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        TextButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText(resolvedLang, source))
                                Toast.makeText(context, "HTML copied to clipboard", Toast.LENGTH_SHORT).show()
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
                            Text(
                                text = "Copy",
                                fontSize = 11.sp,
                                color = Color(0xFF80D8FF),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (onOpenInCanvas != null) {
                            TextButton(
                                onClick = onOpenInCanvas,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(28.dp),
                            ) {
                                Text(
                                    text = "Canvas",
                                    fontSize = 11.sp,
                                    color = Color(0xFF80D8FF),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        if (onOpenFullscreen != null) {
                            IconButton(
                                onClick = onOpenFullscreen,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Fullscreen,
                                    contentDescription = "Fullscreen preview",
                                    tint = Color(0xFF80D8FF),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (showPreview) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .background(Color(0xFF121417)),
                ) {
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
                        onAllowExternalWebChange = { allow ->
                            allowExternalWeb = allow
                            if (allow && externalHosts.isNotEmpty()) {
                                trustHostsAction?.invoke(externalHosts)
                            }
                        },
                        onOpenInBrowser = { HtmlPreviewBrowserLauncher.openInBrowser(context, source) },
                    )
                }
            } else {
            CollapsibleCodeBody(
                code = highlightedSource,
                rawCode = source,
                codeColor = palette.codeText,
                topBringIntoViewRequester = topRequester,
            )
        }
    }
}
