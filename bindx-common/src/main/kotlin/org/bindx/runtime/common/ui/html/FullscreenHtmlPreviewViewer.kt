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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.markdown.CodeBlockPalette
import org.bindx.runtime.common.ui.markdown.LocalCodeBlockDarkTheme
import org.bindx.runtime.common.ui.syntax.SyntaxHighlighter

/**
 * One version entry passed to [FullscreenHtmlPreviewViewer] for version stepping and Diff view (`SPOKE-28.3`).
 */
data class FullscreenHtmlRevision(
    val displayVersion: Int,
    val label: String = "",
    val html: String,
    val diffFromPrev: String = "",
)

/**
 * Activity-hosted fullscreen HTML/Canvas preview overlay state (`SPOKE-02.10`, `SPOKE-28.3`).
 */
class FullscreenHtmlPreviewHostState {
    var source by mutableStateOf<String?>(null)
        private set
    var revisions by mutableStateOf<List<FullscreenHtmlRevision>>(emptyList())
        private set
    var initialIndex by mutableIntStateOf(0)
        private set

    fun open(htmlSource: String) {
        revisions = emptyList()
        initialIndex = 0
        source = htmlSource
    }

    fun openCanvas(canvasRevisions: List<FullscreenHtmlRevision>, selectedIndex: Int) {
        if (canvasRevisions.isEmpty()) return
        val clamped = selectedIndex.coerceIn(0, canvasRevisions.lastIndex)
        revisions = canvasRevisions
        initialIndex = clamped
        source = canvasRevisions[clamped].html
    }

    fun dismiss() {
        source = null
        revisions = emptyList()
        initialIndex = 0
    }
}

val LocalFullscreenHtmlPreviewHost = staticCompositionLocalOf<FullscreenHtmlPreviewHostState?> { null }

private enum class FullscreenHtmlTab {
    PREVIEW,
    CODE,
    DIFF,
}

/**
 * Fullscreen sandboxed interactive HTML/Canvas preview hosted inside Activity content.
 */
@Composable
fun FullscreenHtmlPreviewViewer(
    source: String,
    revisions: List<FullscreenHtmlRevision> = emptyList(),
    initialIndex: Int = 0,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)

    val context = LocalContext.current
    val darkCodeTheme = LocalCodeBlockDarkTheme.current
    val palette = CodeBlockPalette.forDark(darkCodeTheme)
    val defaultAllowWeb = LocalDefaultAllowExternalWebPreview.current
    val trustedHosts = LocalTrustedPreviewHosts.current
    val trustHostsAction = LocalTrustPreviewHostsAction.current

    var selectedIndex by remember(revisions.size, initialIndex) {
        mutableIntStateOf(if (revisions.isNotEmpty()) initialIndex.coerceIn(0, revisions.lastIndex) else 0)
    }
    val activeRevision = if (revisions.isNotEmpty()) {
        revisions[selectedIndex.coerceIn(0, revisions.lastIndex)]
    } else {
        null
    }
    val activeSource = activeRevision?.html ?: source
    var activeTab by remember(revisions.size) { mutableStateOf(FullscreenHtmlTab.PREVIEW) }

    val staticExternalHosts = remember(activeSource) { HtmlPreviewSandbox.detectExternalWebHosts(activeSource) }
    val runtimeBlockedHosts = remember(activeSource) { mutableStateListOf<String>() }
    val externalHosts = (staticExternalHosts + runtimeBlockedHosts).distinct()
    val allHostsTrusted = externalHosts.isNotEmpty() && externalHosts.all { it in trustedHosts }
    var allowExternalWeb by remember(activeSource, defaultAllowWeb, allHostsTrusted) {
        mutableStateOf(defaultAllowWeb || allHostsTrusted)
    }
    val previewErrors = remember(activeSource, allowExternalWeb) { mutableStateListOf<String>() }
    val previewController = remember(activeSource) { HtmlPreviewController() }
    val highlightedSource = remember(activeSource, darkCodeTheme) {
        SyntaxHighlighter.highlight(activeSource, "html", darkTheme = darkCodeTheme)
    }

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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.headerBg)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = if (activeRevision != null) "CANVAS" else "HTML PREVIEW",
                            color = if (activeRevision != null) palette.accent else palette.titleText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                        )
                        if (allowExternalWeb && externalHosts.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.selectedTabBg)
                                    .clickable { allowExternalWeb = false }
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "Web: On",
                                    color = palette.accent,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        if (activeRevision != null && activeRevision.label.isNotBlank()) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "· ${activeRevision.label}",
                                color = palette.mutedText,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (activeRevision != null) {
                            IconButton(
                                onClick = { if (selectedIndex > 0) selectedIndex-- },
                                enabled = selectedIndex > 0,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                    contentDescription = "Previous version",
                                    tint = if (selectedIndex > 0) Color(0xFF80D8FF) else Color(0xFF546E7A),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Text(
                                text = "v${selectedIndex + 1}/${revisions.size}",
                                color = Color(0xFFECEFF1),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                            )
                            IconButton(
                                onClick = { if (selectedIndex < revisions.lastIndex) selectedIndex++ },
                                enabled = selectedIndex < revisions.lastIndex,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "Next version",
                                    tint = if (selectedIndex < revisions.lastIndex) Color(0xFF80D8FF) else Color(0xFF546E7A),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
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

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FullscreenTabPill(
                            label = "Preview",
                            selected = activeTab == FullscreenHtmlTab.PREVIEW,
                            onClick = { activeTab = FullscreenHtmlTab.PREVIEW },
                        )
                        FullscreenTabPill(
                            label = "Code",
                            selected = activeTab == FullscreenHtmlTab.CODE,
                            onClick = { activeTab = FullscreenHtmlTab.CODE },
                        )
                        if (activeRevision != null && (selectedIndex > 0 || activeRevision.diffFromPrev.isNotBlank())) {
                            FullscreenTabPill(
                                label = "Diff",
                                selected = activeTab == FullscreenHtmlTab.DIFF,
                                onClick = { activeTab = FullscreenHtmlTab.DIFF },
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (activeTab == FullscreenHtmlTab.PREVIEW) {
                            IconButton(
                                onClick = { previewController.goBack() },
                                enabled = previewController.canGoBack,
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = if (previewController.canGoBack) Color(0xFF80D8FF) else Color(0xFF546E7A),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            IconButton(
                                onClick = { previewController.goForward() },
                                enabled = previewController.canGoForward,
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = "Forward",
                                    tint = if (previewController.canGoForward) Color(0xFF80D8FF) else Color(0xFF546E7A),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    previewErrors.clear()
                                    previewController.reload()
                                },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Reload",
                                    tint = Color(0xFF80D8FF),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        IconButton(
                            onClick = { HtmlPreviewBrowserLauncher.openInBrowser(context, activeSource) },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = "Open in browser",
                                tint = palette.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText("html", activeSource))
                                Toast.makeText(context, "HTML copied to clipboard", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy",
                                tint = palette.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(if (activeTab == FullscreenHtmlTab.PREVIEW) Color(0xFF121417) else palette.cardBg),
            ) {
                when (activeTab) {
                    FullscreenHtmlTab.CODE -> {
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
                                color = palette.codeText,
                                lineHeight = 18.sp,
                            )
                        }
                    }

                    FullscreenHtmlTab.DIFF -> {
                        val diffText = activeRevision?.diffFromPrev.orEmpty()
                        if (diffText.isBlank()) {
                            Text(
                                text = "Initial canvas draft (v1 — no previous version).",
                                fontSize = 13.sp,
                                color = palette.mutedText,
                                modifier = Modifier.padding(16.dp),
                            )
                        } else {
                            val lines = remember(diffText) { diffText.lines() }
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())
                                    .padding(vertical = 8.dp),
                            ) {
                                lines.forEach { line ->
                                    val bg = when {
                                        line.startsWith("+") -> palette.diffAddBg
                                        line.startsWith("-") -> palette.diffDelBg
                                        line.startsWith("@@") -> palette.diffHunkBg
                                        else -> Color.Transparent
                                    }
                                    val fg = when {
                                        line.startsWith("+") -> palette.diffAddFg
                                        line.startsWith("-") -> palette.diffDelFg
                                        line.startsWith("@@") -> palette.diffHunkFg
                                        else -> palette.diffContextFg
                                    }
                                    Text(
                                        text = line,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp,
                                        color = fg,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(bg)
                                            .padding(horizontal = 12.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }
                    }

                    FullscreenHtmlTab.PREVIEW -> {
                        HtmlPreviewWebView(
                            rawHtml = activeSource,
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
                            onOpenInBrowser = { HtmlPreviewBrowserLauncher.openInBrowser(context, activeSource) },
                            showAllowedPill = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FullscreenTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) Color(0xFF263B4D) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color(0xFF80D8FF) else Color(0xFF90A4AE),
        )
    }
}
