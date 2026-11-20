package org.bindx.chat.ui.components.mermaid

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.positionChanged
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Schema
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import org.bindx.runtime.common.ui.syntax.SyntaxHighlighter

/**
 * Activity-hosted fullscreen Mermaid diagram viewer state (`SPOKE-02.13`).
 */
class FullscreenMermaidHostState {
    var source by mutableStateOf<String?>(null)
        private set

    fun open(mermaidSource: String) {
        source = mermaidSource
    }

    fun dismiss() {
        source = null
    }
}

val LocalFullscreenMermaidHost = staticCompositionLocalOf<FullscreenMermaidHostState?> { null }

/** Receives inline-card render errors so the chat can ask the model to fix the diagram. */
val LocalMermaidErrorSink = staticCompositionLocalOf<((String) -> Unit)?> { null }

/**
 * Fullscreen interactive pan/zoom viewer for Mermaid diagrams hosted inside Activity content.
 */
@Composable
fun FullscreenMermaidViewer(
    source: String,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val density = LocalDensity.current.density
    var viewport by remember(source) { mutableStateOf(MermaidViewportState()) }
    var showSource by remember(source) { mutableStateOf(false) }
    var isLoading by remember(source) { mutableStateOf(true) }
    var renderError by remember(source) { mutableStateOf<String?>(null) }
    val highlightedSource = remember(source) { SyntaxHighlighter.highlight(source, "mermaid") }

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
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { viewport = viewport.zoomBy(0.8f) },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Remove,
                            contentDescription = "Zoom out",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    TextButton(
                        onClick = { viewport = viewport.reset() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Text(
                            text = "${(viewport.scale * 100f).roundToInt()}%",
                            color = Color(0xFF80D8FF),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    IconButton(
                        onClick = { viewport = viewport.zoomBy(1.25f) },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Zoom in",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { showSource = !showSource },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Icon(
                            imageVector = if (showSource) Icons.Default.Schema else Icons.Default.Code,
                            contentDescription = if (showSource) "Diagram" else "Source",
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (showSource) "Diagram" else "Source",
                            color = Color(0xFF80D8FF),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    TextButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(source))
                            Toast.makeText(context, "Diagram copied to clipboard", Toast.LENGTH_SHORT).show()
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
                    .weight(1f),
            ) {
                when {
                    showSource -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(8.dp),
                        ) {
                            MermaidRawSourceBlock(code = highlightedSource)
                        }
                    }

                    renderError != null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Mermaid syntax error: $renderError",
                                color = Color(0xFFFF8A80),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            MermaidRawSourceBlock(code = highlightedSource)
                        }
                    }

                    else -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(source) {
                                    // Two fingers zoom/pan immediately (no touch slop); one finger pans after slop.
                                    awaitEachGesture {
                                        awaitFirstDown(requireUnconsumed = false)
                                        var slopPassed = false
                                        var slopPan = Offset.Zero
                                        do {
                                            val event = awaitPointerEvent()
                                            val multi = event.changes.count { it.pressed } >= 2
                                            val zoom = event.calculateZoom()
                                            val pan = event.calculatePan()
                                            if (multi) {
                                                slopPassed = true
                                            } else if (!slopPassed) {
                                                slopPan += pan
                                                if (slopPan.getDistance() > viewConfiguration.touchSlop) slopPassed = true
                                            }
                                            if (slopPassed && (zoom != 1f || pan != Offset.Zero)) {
                                                viewport = viewport.applyGesture(
                                                    zoomChange = zoom,
                                                    panX = pan.x / density,
                                                    panY = pan.y / density,
                                                )
                                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                                            }
                                        } while (event.changes.any { it.pressed })
                                    }
                                }
                                .pointerInput(source) {
                                    detectTapGestures(
                                        onDoubleTap = { viewport = viewport.reset() },
                                    )
                                },
                        ) {
                            MermaidWebView(
                                source = source,
                                viewport = viewport,
                                onRendered = { _, _ ->
                                    isLoading = false
                                    renderError = null
                                },
                                onError = { msg ->
                                    isLoading = false
                                    renderError = msg
                                },
                                modifier = Modifier.fillMaxSize(),
                            )

                            if (isLoading) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color(0xFF121417)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(24.dp),
                                        strokeWidth = 2.dp,
                                        color = Color(0xFF80D8FF),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
