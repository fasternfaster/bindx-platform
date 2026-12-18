package org.bindx.chat.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID
import org.bindx.chat.tools.CanvasRevision
import org.bindx.chat.tools.CanvasStreamExtractor
import org.bindx.chat.tools.SpokeTools
import org.bindx.runtime.common.ui.html.FullscreenHtmlRevision
import org.bindx.runtime.common.ui.html.HtmlPreviewBrowserLauncher
import org.bindx.runtime.common.ui.html.HtmlPreviewController
import org.bindx.runtime.common.ui.html.HtmlPreviewErrorOverlay
import org.bindx.runtime.common.ui.html.HtmlPreviewExternalOverlay
import org.bindx.runtime.common.ui.html.HtmlPreviewSandbox
import org.bindx.runtime.common.ui.html.HtmlPreviewWebView
import org.bindx.runtime.common.ui.html.LocalActiveHtmlPreviewCoordinator
import org.bindx.runtime.common.ui.html.LocalDefaultAllowExternalWebPreview
import org.bindx.runtime.common.ui.html.LocalTrustPreviewHostsAction
import org.bindx.runtime.common.ui.html.LocalTrustedPreviewHosts
import org.bindx.runtime.common.ui.markdown.CodeBlockPalette
import org.bindx.runtime.common.ui.markdown.LocalCodeBlockDarkTheme
import org.bindx.runtime.common.ui.syntax.SyntaxHighlighter

/** Active chat's committed canvas revisions (`SPOKE-28.3`). */
val LocalCanvasRevisions = compositionLocalOf<List<CanvasRevision>> { emptyList() }

/** Callback `(html, messageId)` for 1-tap "Open in Canvas" from fenced HTML blocks (`SPOKE-28.4`). */
val LocalOpenInCanvasNodeAction = staticCompositionLocalOf<((String, String) -> Unit)?> { null }

private enum class CanvasCardTab {
    PREVIEW,
    CODE,
    DIFF,
}

/**
 * Live streaming code block rendered while `canvas_write` or `canvas_edit` is generating/executing
 * so the chat stream shows real-time code progress instead of sitting blank (`SPOKE-28.3`).
 */
@Composable
fun LiveCanvasDraftCard(
    toolName: String,
    rawArguments: String,
    modifier: Modifier = Modifier,
) {
    val previewCode = remember(toolName, rawArguments) {
        CanvasStreamExtractor.extractCodePreview(toolName, rawArguments)
    }
    val isEdit = toolName == SpokeTools.CANVAS_EDIT.functionName
    val lang = if (isEdit) "diff" else "html"
    val darkCodeTheme = LocalCodeBlockDarkTheme.current
    val lines = remember(previewCode) {
        if (previewCode.isEmpty()) emptyList() else previewCode.split('\n')
    }
    val lineCount = lines.size
    val palette = CodeBlockPalette.forDark(darkCodeTheme)
    val cardShape = RoundedCornerShape(10.dp)
    val headerShape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)
    val listState = rememberLazyListState()
    var followBottom by remember { mutableStateOf(true) }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { scrolling ->
                if (scrolling) {
                    followBottom = false
                } else {
                    val info = listState.layoutInfo
                    val total = info.totalItemsCount
                    val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                    followBottom = total == 0 || lastVisible >= total - 2
                }
            }
    }

    LaunchedEffect(lines.size, lines.lastOrNull()?.length) {
        if (followBottom && lines.isNotEmpty()) {
            listState.scrollToItem(lines.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .background(palette.cardBg, cardShape)
            .border(1.dp, palette.border, cardShape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.headerBg, headerShape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (isEdit) "EDITING CANVAS · index.html" else "WRITING CANVAS · index.html",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = palette.accent,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = if (lineCount > 0) "$lineCount lines…" else "streaming…",
                fontSize = 11.sp,
                color = palette.mutedText,
                fontFamily = FontFamily.Monospace,
            )
        }
        if (lines.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp, max = 220.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "Preparing index.html…",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = palette.mutedText,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(
                    horizontal = if (isEdit) 0.dp else 12.dp,
                    vertical = 8.dp,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp, max = 220.dp),
            ) {
                itemsIndexed(lines, key = { index, _ -> index }) { _, line ->
                    if (isEdit) {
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
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = fg,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(bg)
                                .padding(horizontal = 10.dp, vertical = 1.dp),
                        )
                    } else {
                        val highlightedLine = remember(line, lang, darkCodeTheme) {
                            if (line.isEmpty()) {
                                AnnotatedString("")
                            } else {
                                SyntaxHighlighter.highlight(line, lang, darkTheme = darkCodeTheme)
                            }
                        }
                        Text(
                            text = highlightedLine,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = palette.codeText,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Promoted interactive canvas card rendered at the bottom of the latest turn that updated the canvas,
 * with `< vN / total >` version switching, Preview / Code / Diff tabs, and single-live-WebView
 * coordination (`SPOKE-28.3`).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CanvasPreviewCard(
    revisions: List<CanvasRevision>,
    initialVersion: Int,
    initialAutoPreview: Boolean,
    onOpenFullscreen: ((List<FullscreenHtmlRevision>, Int) -> Unit)? = null,
    previewId: String? = null,
    modifier: Modifier = Modifier,
) {
    if (revisions.isEmpty()) return
    val context = LocalContext.current
    val coordinator = LocalActiveHtmlPreviewCoordinator.current
    val defaultAllowWeb = LocalDefaultAllowExternalWebPreview.current
    val trustedHosts = LocalTrustedPreviewHosts.current
    val trustHostsAction = LocalTrustPreviewHostsAction.current
    val cardId = remember(previewId) { previewId ?: UUID.randomUUID().toString() }

    val initialIdx = remember(revisions.size, initialVersion) {
        revisions.indexOfFirst { it.version == initialVersion }.takeIf { it >= 0 } ?: revisions.lastIndex
    }
    var selectedIndex by remember(revisions.size, initialVersion) { mutableIntStateOf(initialIdx) }
    val activeRevision = revisions[selectedIndex.coerceIn(0, revisions.lastIndex)]
    val source = activeRevision.html

    var activeTab by remember(cardId, initialAutoPreview) {
        mutableStateOf(if (initialAutoPreview) CanvasCardTab.PREVIEW else CanvasCardTab.CODE)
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
    val darkCodeTheme = LocalCodeBlockDarkTheme.current
    val highlightedSource = remember(source, darkCodeTheme) {
        SyntaxHighlighter.highlight(source, "html", darkTheme = darkCodeTheme)
    }

    LaunchedEffect(activeTab, coordinator) {
        if (activeTab == CanvasCardTab.PREVIEW) {
            coordinator?.activate(cardId)
        } else {
            coordinator?.deactivate(cardId)
        }
    }
    LaunchedEffect(coordinator?.activePreviewId) {
        val active = coordinator?.activePreviewId
        if (activeTab == CanvasCardTab.PREVIEW && active != null && active != cardId) {
            activeTab = CanvasCardTab.CODE
        }
    }

    val palette = CodeBlockPalette.forDark(LocalCodeBlockDarkTheme.current)
    val cardShape = RoundedCornerShape(10.dp)
    val headerShape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .background(palette.cardBg, cardShape)
            .border(1.dp, palette.border, cardShape),
    ) {
        DisableSelection {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .bringIntoViewRequester(topRequester)
                    .background(palette.headerBg, headerShape)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                // Row 1: Canvas title + Web: On pill + < vN / total > switcher + optional label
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
                            text = "CANVAS",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.accent,
                            fontFamily = FontFamily.Monospace,
                        )
                        if (allowExternalWeb && externalHosts.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.selectedTabBg)
                                    .clickable { allowExternalWeb = false }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "Web: On",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.accent,
                                )
                            }
                        }
                        if (activeRevision.label.isNotBlank()) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "· ${activeRevision.label}",
                                fontSize = 11.sp,
                                color = palette.mutedText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { if (selectedIndex > 0) selectedIndex-- },
                            enabled = selectedIndex > 0,
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                contentDescription = "Previous version",
                                tint = if (selectedIndex > 0) palette.accent else palette.mutedText.copy(alpha = 0.5f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            text = "v${selectedIndex + 1}/${revisions.size}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.codeText,
                            fontFamily = FontFamily.Monospace,
                        )
                        IconButton(
                            onClick = { if (selectedIndex < revisions.lastIndex) selectedIndex++ },
                            enabled = selectedIndex < revisions.lastIndex,
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = "Next version",
                                tint = if (selectedIndex < revisions.lastIndex) palette.accent else palette.mutedText.copy(alpha = 0.5f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                // Row 2: Preview | Code | Diff tabs + nav/copy/fullscreen controls
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        CanvasTabPill(
                            label = "Preview",
                            selected = activeTab == CanvasCardTab.PREVIEW,
                            onClick = { activeTab = CanvasCardTab.PREVIEW },
                        )
                        CanvasTabPill(
                            label = "Code",
                            selected = activeTab == CanvasCardTab.CODE,
                            onClick = { activeTab = CanvasCardTab.CODE },
                        )
                        if (selectedIndex > 0 || activeRevision.diffFromPrev.isNotBlank()) {
                            CanvasTabPill(
                                label = "Diff",
                                selected = activeTab == CanvasCardTab.DIFF,
                                onClick = { activeTab = CanvasCardTab.DIFF },
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (activeTab == CanvasCardTab.PREVIEW) {
                            IconButton(
                                onClick = { previewController.goBack() },
                                enabled = previewController.canGoBack,
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = if (previewController.canGoBack) Color(0xFF80D8FF) else Color(0xFF546E7A),
                                    modifier = Modifier.size(14.dp),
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
                                    modifier = Modifier.size(14.dp),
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
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                        IconButton(
                            onClick = { HtmlPreviewBrowserLauncher.openInBrowser(context, source) },
                            modifier = Modifier.size(26.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = "Open in browser",
                                tint = palette.accent,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText("html", source))
                                Toast.makeText(context, "Canvas v${activeRevision.version} copied", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(26.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy HTML",
                                tint = palette.accent,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        if (onOpenFullscreen != null) {
                            IconButton(
                                onClick = {
                                    val fsRevs = revisions.mapIndexed { idx, r ->
                                        FullscreenHtmlRevision(
                                            displayVersion = idx + 1,
                                            label = r.label,
                                            html = r.html,
                                            diffFromPrev = r.diffFromPrev,
                                        )
                                    }
                                    onOpenFullscreen(fsRevs, selectedIndex)
                                },
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Fullscreen,
                                    contentDescription = "Fullscreen preview",
                                    tint = palette.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Fixed-height body container so switching Preview / Code / Diff never shifts the card size.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(340.dp)
                .background(if (activeTab == CanvasCardTab.PREVIEW) Color(0xFF121417) else palette.cardBg),
        ) {
            when (activeTab) {
                CanvasCardTab.PREVIEW -> {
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
                                if (previewErrors.size > 20) previewErrors.removeAt(0)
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
                        showAllowedPill = false,
                    )
                }

                CanvasCardTab.CODE -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = highlightedSource,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = palette.codeText,
                        )
                    }
                }

                CanvasCardTab.DIFF -> {
                    CanvasDiffBody(
                        diffText = activeRevision.diffFromPrev,
                        version = selectedIndex + 1,
                        fillContainer = true,
                    )
                }
            }
        }
    }
}

/**
 * Slim earlier-turn canvas chip (`Canvas v1 · Initial demo`) allowing the user to inspect what
 * the canvas looked like at that turn without keeping multiple live WebViews open (`SPOKE-28.3`).
 */
@Composable
fun CanvasVersionChip(
    version: Int,
    revisions: List<CanvasRevision>,
    onOpenFullscreen: ((List<FullscreenHtmlRevision>, Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val branchIdx = revisions.indexOfFirst { it.version == version }
    if (branchIdx < 0) return
    val rev = revisions[branchIdx]
    val displayNum = branchIdx + 1
    var expanded by remember(version) { mutableStateOf(false) }
    val palette = CodeBlockPalette.forDark(LocalCodeBlockDarkTheme.current)
    val chipShape = RoundedCornerShape(8.dp)
    val deltaText = when {
        displayNum == 1 -> "${rev.lineCount()} lines"
        else -> "+${rev.linesAdded}/-${rev.linesRemoved}"
    }
    val subtitle = if (rev.label.isNotBlank()) "${rev.label} · $deltaText" else deltaText

    Column(modifier = modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(
            modifier = Modifier
                .clip(chipShape)
                .background(palette.headerBg)
                .border(1.dp, palette.border, chipShape)
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = if (expanded) Icons.Default.Code else Icons.Default.PlayArrow,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = "Canvas v$displayNum",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = palette.accent,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = "· $subtitle",
                fontSize = 11.sp,
                color = palette.mutedText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (expanded) {
            CanvasPreviewCard(
                revisions = revisions,
                initialVersion = rev.version,
                initialAutoPreview = true,
                onOpenFullscreen = onOpenFullscreen,
                previewId = "canvas_chip_${rev.messageId}_v${rev.version}",
            )
        }
    }
}

@Composable
private fun CanvasTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = CodeBlockPalette.forDark(LocalCodeBlockDarkTheme.current)
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) palette.selectedTabBg else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) palette.accent else palette.mutedText,
        )
    }
}

@Composable
internal fun CanvasDiffBody(
    diffText: String,
    version: Int,
    fillContainer: Boolean = false,
    scrollable: Boolean = true,
) {
    val palette = CodeBlockPalette.forDark(LocalCodeBlockDarkTheme.current)
    if (diffText.isBlank()) {
        Text(
            text = if (version == 1) "Initial canvas draft (v1 — no previous version)." else "No line changes.",
            fontSize = 12.sp,
            color = palette.mutedText,
            modifier = Modifier.padding(12.dp),
        )
        return
    }
    val lines = remember(diffText) { diffText.lines() }
    val baseModifier = if (fillContainer) {
        Modifier.fillMaxSize()
    } else if (scrollable) {
        Modifier.fillMaxWidth().heightIn(max = 320.dp)
    } else {
        Modifier.fillMaxWidth()
    }
    val scrollModifier = if (scrollable) {
        baseModifier
            .verticalScroll(rememberScrollState())
            .horizontalScroll(rememberScrollState())
    } else {
        baseModifier
    }
    Column(
        modifier = scrollModifier.padding(vertical = 6.dp),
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
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = fg,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bg)
                    .padding(horizontal = 10.dp, vertical = 1.dp),
            )
        }
    }
}
