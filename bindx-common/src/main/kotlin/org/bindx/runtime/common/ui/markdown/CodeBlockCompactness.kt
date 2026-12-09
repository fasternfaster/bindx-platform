package org.bindx.runtime.common.ui.markdown

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

const val COMPACT_CODE_LINE_THRESHOLD = 12
const val CODE_CHUNK_LINES = 40
val COMPACT_CODE_MAX_HEIGHT = 240.dp
const val PINCH_EXPAND_THRESHOLD = 1.15f
const val PINCH_COLLAPSE_THRESHOLD = 0.85f

val LocalCompactCodeBlocks = compositionLocalOf { false }
val LocalWrapCodeBlocks = compositionLocalOf { false }

fun countCodeLines(code: String): Int = if (code.isEmpty()) 0 else code.count { it == '\n' } + 1

fun isLongCodeBlock(
    code: String,
    threshold: Int = COMPACT_CODE_LINE_THRESHOLD,
): Boolean = countCodeLines(code) > threshold

fun resolvePinchExpanded(
    currentExpanded: Boolean,
    cumulativeZoom: Float,
): Boolean = when {
    !currentExpanded && cumulativeZoom >= PINCH_EXPAND_THRESHOLD -> true
    currentExpanded && cumulativeZoom <= PINCH_COLLAPSE_THRESHOLD -> false
    else -> currentExpanded
}

fun splitAnnotatedCodeChunks(
    code: AnnotatedString,
    linesPerChunk: Int = CODE_CHUNK_LINES,
): List<AnnotatedString> {
    if (code.isEmpty() || linesPerChunk <= 0) return listOf(code)
    val text = code.text
    val chunks = mutableListOf<AnnotatedString>()
    var chunkStart = 0
    var linesInChunk = 0
    for (i in text.indices) {
        if (text[i] == '\n') {
            linesInChunk++
            if (linesInChunk >= linesPerChunk) {
                chunks.add(code.subSequence(chunkStart, i))
                chunkStart = i + 1
                linesInChunk = 0
            }
        }
    }
    if (chunkStart <= text.length) {
        if (chunks.isEmpty()) return listOf(code)
        chunks.add(code.subSequence(chunkStart, text.length))
    }
    return chunks
}

/**
 * Renders code inside a card body. Long blocks (> [COMPACT_CODE_LINE_THRESHOLD] lines)
 * support compact independent vertical scrolling, a bottom Expand/Collapse bar, and
 * two-finger pinch-to-expand / pinch-to-collapse.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CollapsibleCodeBody(
    code: AnnotatedString,
    rawCode: String,
    codeColor: Color = Color.Unspecified,
    compactByDefault: Boolean = LocalCompactCodeBlocks.current,
    wrapLines: Boolean = LocalWrapCodeBlocks.current,
    topBringIntoViewRequester: BringIntoViewRequester? = null,
) {
    val lineCount = remember(rawCode) { countCodeLines(rawCode) }
    val isLong = lineCount > COMPACT_CODE_LINE_THRESHOLD
    var expanded by remember(compactByDefault) { mutableStateOf(!compactByDefault) }
    var collapseScrollNonce by remember { mutableIntStateOf(0) }
    val fallbackRequester = remember { BringIntoViewRequester() }
    val requester = topBringIntoViewRequester ?: fallbackRequester

    fun setExpanded(next: Boolean) {
        if (expanded && !next) {
            collapseScrollNonce++
        }
        expanded = next
    }

    LaunchedEffect(collapseScrollNonce) {
        if (collapseScrollNonce > 0) {
            withFrameNanos {}
            requester.bringIntoView()
        }
    }

    val pinchModifier = if (isLong) {
        Modifier.pointerInput(isLong) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var cumulativeZoom = 1f
                do {
                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } >= 2) {
                        val zoom = event.calculateZoom()
                        if (zoom != 1f) {
                            cumulativeZoom *= zoom
                            val next = resolvePinchExpanded(expanded, cumulativeZoom)
                            if (next != expanded) {
                                setExpanded(next)
                                cumulativeZoom = 1f
                            }
                        }
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }
    } else {
        Modifier
    }

    val containerModifier = Modifier
        .fillMaxWidth()
        .let { if (topBringIntoViewRequester == null) it.bringIntoViewRequester(fallbackRequester) else it }

    Column(modifier = containerModifier) {
        val boxModifier = if (isLong && !expanded) {
            Modifier
                .fillMaxWidth()
                .then(pinchModifier)
                .heightIn(max = COMPACT_CODE_MAX_HEIGHT)
                .verticalScrollWithIndicator(rememberScrollState())
                .let { if (wrapLines) it else it.horizontalScroll(rememberScrollState()) }
                .padding(12.dp)
        } else {
            Modifier
                .fillMaxWidth()
                .then(pinchModifier)
                .let { if (wrapLines) it else it.horizontalScroll(rememberScrollState()) }
                .padding(12.dp)
        }

        val chunks = remember(code) { splitAnnotatedCodeChunks(code) }
        Box(modifier = boxModifier) {
            if (chunks.size == 1) {
                Text(
                    text = code,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    color = codeColor,
                    lineHeight = 18.sp,
                    softWrap = wrapLines,
                )
            } else {
                Column {
                    for (chunk in chunks) {
                        Text(
                            text = chunk,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            color = codeColor,
                            lineHeight = 18.sp,
                            softWrap = wrapLines,
                        )
                    }
                }
            }
        }

        if (isLong) {
            DisableSelection {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(Color(0xFF2C2C2C)),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp)
                        .background(Color(0xFF1A1F26), RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp))
                        .clickable { setExpanded(!expanded) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = if (expanded) "Collapse" else "Expand",
                        tint = Color(0xFF80D8FF),
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (expanded) "Collapse" else "Expand ($lineCount lines)",
                        fontSize = 11.sp,
                        color = Color(0xFF80D8FF),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
