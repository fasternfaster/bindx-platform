package org.bindx.chat.ui.components.mermaid

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Schema
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.syntax.SyntaxHighlighter

private sealed interface MermaidRenderState {
    data object Loading : MermaidRenderState

    data class Rendered(
        val width: Float,
        val height: Float,
    ) : MermaidRenderState

    data class Error(
        val message: String,
    ) : MermaidRenderState
}

/**
 * Inline chat card for closed `mermaid` code fences (`SPOKE-02.13`).
 * Renders the diagram inside [MermaidWebView] with source toggle, clipboard copy,
 * error fallback showing raw source, and tap-to-open fullscreen pan/zoom.
 */
@Composable
fun MermaidDiagramCard(
    source: String,
    onOpenFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val errorSink = LocalMermaidErrorSink.current
    var showSource by remember(source) { mutableStateOf(false) }
    var renderState by remember(source) { mutableStateOf<MermaidRenderState>(MermaidRenderState.Loading) }
    val highlightedSource = remember(source) { SyntaxHighlighter.highlight(source, "mermaid") }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF14181D),
        modifier = modifier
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
                        text = "MERMAID",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF9E9E9E),
                        fontFamily = FontFamily.Monospace,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { showSource = !showSource },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(28.dp),
                        ) {
                            Icon(
                                imageVector = if (showSource) Icons.Default.Schema else Icons.Default.Code,
                                contentDescription = if (showSource) "Diagram" else "Source",
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (showSource) "Diagram" else "Source",
                                fontSize = 11.sp,
                                color = Color(0xFF80D8FF),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        TextButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(source))
                                Toast.makeText(context, "Diagram copied to clipboard", Toast.LENGTH_SHORT).show()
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
                        IconButton(
                            onClick = onOpenFullscreen,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Fullscreen,
                                contentDescription = "Fullscreen diagram",
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            when {
                showSource -> {
                    MermaidRawSourceBlock(code = highlightedSource)
                }

                renderState is MermaidRenderState.Error -> {
                    val error = renderState as MermaidRenderState.Error
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Mermaid syntax error: ${error.message}",
                            color = Color(0xFFFF8A80),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        MermaidRawSourceBlock(
                            code = highlightedSource,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF0F1317), RoundedCornerShape(6.dp))
                                .border(1.dp, Color(0xFF26303A), RoundedCornerShape(6.dp)),
                        )
                    }
                }

                else -> {
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val state = renderState
                        val diagramHeight = if (state is MermaidRenderState.Rendered && state.width > 0f && state.height > 0f) {
                            (maxWidth * (state.height / state.width)).coerceIn(140.dp, 420.dp)
                        } else {
                            220.dp
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(diagramHeight)
                                .background(Color(0xFF121417)),
                        ) {
                            MermaidWebView(
                                source = source,
                                viewport = MermaidViewportState(),
                                onRendered = { w, h ->
                                    renderState = MermaidRenderState.Rendered(w, h)
                                },
                                onError = { msg ->
                                    if (renderState !is MermaidRenderState.Error) errorSink?.invoke(msg)
                                    renderState = MermaidRenderState.Error(msg)
                                },
                                modifier = Modifier.fillMaxSize(),
                            )

                            if (renderState is MermaidRenderState.Loading) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color(0xFF14181D)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = Color(0xFF80D8FF),
                                        )
                                        Text(
                                            text = "Rendering diagram…",
                                            color = Color(0xFFB0BEC5),
                                            fontSize = 12.sp,
                                        )
                                    }
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clickable(onClick = onOpenFullscreen),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MermaidRawSourceBlock(
    code: AnnotatedString,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(12.dp)
            .horizontalScroll(rememberScrollState()),
    ) {
        Text(
            text = code,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.5.sp,
            color = Color(0xFFECEFF1),
            lineHeight = 18.sp,
        )
    }
}
