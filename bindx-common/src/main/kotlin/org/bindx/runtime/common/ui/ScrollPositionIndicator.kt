package org.bindx.runtime.common.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Thin trailing-edge mark for a vertical pane (SPOKE-12).
 *
 * Display only: the draw modifier never takes a pointer, so the content keeps the scroll
 * and follow-the-stream is unchanged. The mark is hidden when the content fits.
 * A lazy list has no total height. Each seen item keeps its measured height, and an item
 * not yet seen uses the average of those, so one tall row does not set the size of the rest.
 * The thumb snaps to the top or the bottom when the list cannot scroll that way.
 * Draw this modifier outside the content's horizontal padding. The mark then sits in that
 * gutter, at the screen edge on a screen pane and at the pane edge on a dialog or menu.
 * Thickness, inset, and alpha are the thin low-contrast choices; the spec does not set numbers.
 */
object ScrollPosition {
    const val THUMB_ALPHA = 0.32f

    fun thumbForScroll(value: Int, maxValue: Int, viewportPx: Int): ScrollThumb {
        if (maxValue <= 0 || viewportPx <= 0) return ScrollThumb.Hidden
        val content = viewportPx.toFloat() + maxValue.toFloat()
        val height = (viewportPx.toFloat() / content).coerceIn(0f, 1f)
        val travel = 1f - height
        val top = value.coerceIn(0, maxValue).toFloat() / maxValue.toFloat() * travel
        return ScrollThumb(visible = true, topFraction = top, heightFraction = height)
    }

    /**
     * [firstOffsetPx] is [LazyListState.firstVisibleItemScrollOffset]: pixels of the first
     * visible item already past the top.
     * [itemSizesPx] holds one measured height per index. A zero entry has not been seen yet
     * and uses the average of the measured entries.
     */
    fun thumbForLazy(
        canScrollBackward: Boolean,
        canScrollForward: Boolean,
        firstIndex: Int,
        firstOffsetPx: Int,
        itemSizesPx: IntArray,
        totalItems: Int,
        viewportPx: Int,
    ): ScrollThumb {
        if (viewportPx <= 0 || totalItems <= 0) return ScrollThumb.Hidden
        if (!canScrollBackward && !canScrollForward) return ScrollThumb.Hidden
        var knownSum = 0f
        var knownCount = 0
        val counted = minOf(itemSizesPx.size, totalItems)
        for (i in 0 until counted) {
            val size = itemSizesPx[i]
            if (size > 0) {
                knownSum += size.toFloat()
                knownCount++
            }
        }
        val average = if (knownCount > 0) knownSum / knownCount else viewportPx.toFloat()
        val content = (knownSum + average * (totalItems - knownCount)).coerceAtLeast(viewportPx + 1f)
        val maxScroll = (content - viewportPx).coerceAtLeast(1f)
        val scrolled = when {
            !canScrollBackward -> 0f

            !canScrollForward -> maxScroll

            else -> {
                val start = firstIndex.coerceIn(0, totalItems)
                var before = 0f
                for (i in 0 until start) {
                    val size = if (i < itemSizesPx.size) itemSizesPx[i] else 0
                    before += if (size > 0) size.toFloat() else average
                }
                (before + firstOffsetPx.coerceAtLeast(0)).coerceIn(0f, maxScroll)
            }
        }
        val height = (viewportPx / content).coerceIn(0f, 1f)
        val top = (scrolled / maxScroll) * (1f - height)
        return ScrollThumb(visible = true, topFraction = top, heightFraction = height)
    }

    /** Pixel rect of the mark. Null when the mark is hidden or the pane is too small to draw. */
    fun placeThumb(
        thumb: ScrollThumb,
        widthPx: Float,
        heightPx: Float,
        thumbWidthPx: Float = 2f,
        edgeInsetPx: Float = 2f,
        trackInsetPx: Float = 4f,
        minThumbPx: Float = 12f,
    ): ThumbMark? {
        if (!thumb.visible || widthPx <= 0f || heightPx <= 0f) return null
        val trackHeight = heightPx - trackInsetPx * 2f
        if (trackHeight <= 1f || thumbWidthPx <= 0f) return null
        val thumbHeight = (thumb.heightFraction * trackHeight).coerceAtLeast(minThumbPx).coerceAtMost(trackHeight)
        val travel = (trackHeight - thumbHeight).coerceAtLeast(0f)
        val span = (1f - thumb.heightFraction).coerceAtLeast(0.0001f)
        val progress = (thumb.topFraction / span).coerceIn(0f, 1f)
        return ThumbMark(
            left = widthPx - edgeInsetPx - thumbWidthPx,
            top = trackInsetPx + progress * travel,
            width = thumbWidthPx,
            height = thumbHeight,
        )
    }
}

data class ScrollThumb(
    val visible: Boolean,
    val topFraction: Float,
    val heightFraction: Float,
) {
    companion object {
        val Hidden = ScrollThumb(visible = false, topFraction = 0f, heightFraction = 0f)
    }
}

data class ThumbMark(val left: Float, val top: Float, val width: Float, val height: Float)

/**
 * Frame for a multi-line entry whose own scroller does not report an offset.
 * The field grows ([fieldMaxLines] is [Int.MAX_VALUE]) and this modifier scrolls the parent,
 * so the mark can show the fraction in view. A single-line cap is left unchanged.
 * Pass the outlined field's border colors here and set that field's own border to transparent,
 * so the outline stays on the viewport while the text scrolls. [interactionSource] is the one
 * the field must use so the border can thicken while focused.
 */
data class MultiLineEntry(
    val modifier: Modifier,
    val interactionSource: MutableInteractionSource,
    val fieldMaxLines: Int,
)

@Composable
fun rememberMultiLineEntry(
    maxLines: Int,
    minHeight: Dp = Dp.Unspecified,
    maxHeight: Dp? = null,
    textStyle: TextStyle? = null,
    shape: Shape = RoundedCornerShape(4.dp),
    focusedBorderColor: Color = Color.Unspecified,
    unfocusedBorderColor: Color = Color.Unspecified,
    enabled: Boolean = true,
): MultiLineEntry {
    val scroll = rememberScrollState()
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val style = textStyle ?: MaterialTheme.typography.bodyLarge
    val lineCap = with(LocalDensity.current) {
        (entryLineHeight(style).roundToPx() * maxLines.coerceAtLeast(1)).toDp() + EntryChrome
    }
    val scrolls = maxLines > 1 || maxHeight != null
    val cap = maxHeight ?: lineCap
    var frame = if (minHeight != Dp.Unspecified) Modifier.heightIn(min = minHeight, max = cap) else Modifier.heightIn(max = cap)
    val hasBorder = focusedBorderColor != Color.Unspecified || unfocusedBorderColor != Color.Unspecified
    if (hasBorder) {
        val showFocused = enabled && focused
        val color = when {
            showFocused && focusedBorderColor != Color.Unspecified -> focusedBorderColor
            unfocusedBorderColor != Color.Unspecified -> unfocusedBorderColor
            else -> focusedBorderColor
        }
        frame = frame.border(if (showFocused) 2.dp else 1.dp, color, shape).clip(shape)
    }
    val scrolling = frame.verticalScrollWithIndicator(scroll).padding(end = 8.dp)
    if (!scrolls) {
        return MultiLineEntry(Modifier, interaction, maxLines.coerceAtLeast(1))
    }
    return MultiLineEntry(scrolling, interaction, Int.MAX_VALUE)
}

private val EntryChrome = 32.dp

private fun entryLineHeight(style: TextStyle): TextUnit = when {
    style.lineHeight != TextUnit.Unspecified -> style.lineHeight
    style.fontSize != TextUnit.Unspecified -> style.fontSize * 1.25f
    else -> 20.sp
}

@Composable
fun Modifier.verticalScrollWithIndicator(
    state: ScrollState,
    enabled: Boolean = true,
    flingBehavior: FlingBehavior? = null,
    reverseScrolling: Boolean = false,
): Modifier {
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = ScrollPosition.THUMB_ALPHA)
    return this.drawThumb(color) {
        val raw = ScrollPosition.thumbForScroll(state.value, state.maxValue, size.height.toInt())
        if (reverseScrolling && raw.visible) {
            raw.copy(topFraction = (1f - raw.heightFraction - raw.topFraction).coerceAtLeast(0f))
        } else {
            raw
        }
    }.verticalScroll(state, enabled, flingBehavior, reverseScrolling)
}

@Composable
fun Modifier.lazyScrollPositionIndicator(state: LazyListState): Modifier {
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = ScrollPosition.THUMB_ALPHA)
    val measured = remember { HashMap<Int, Int>() }
    return this.drawThumb(color) {
        val info = state.layoutInfo
        val total = info.totalItemsCount
        for (item in info.visibleItemsInfo) {
            if (item.index >= 0 && item.size > 0) measured[item.index] = item.size
        }
        measured.keys.retainAll { it in 0 until total }
        val sizes = IntArray(total)
        for ((index, size) in measured) {
            if (index in sizes.indices) sizes[index] = size
        }
        ScrollPosition.thumbForLazy(
            canScrollBackward = state.canScrollBackward,
            canScrollForward = state.canScrollForward,
            firstIndex = state.firstVisibleItemIndex,
            firstOffsetPx = state.firstVisibleItemScrollOffset,
            itemSizesPx = sizes,
            totalItems = total,
            viewportPx = info.viewportSize.height,
        )
    }
}

private fun Modifier.drawThumb(color: Color, thumb: DrawScope.() -> ScrollThumb): Modifier = drawWithContent {
    drawContent()
    val mark = ScrollPosition.placeThumb(
        thumb = thumb(),
        widthPx = size.width,
        heightPx = size.height,
        thumbWidthPx = 2.dp.toPx(),
        edgeInsetPx = 2.dp.toPx(),
        trackInsetPx = 4.dp.toPx(),
        minThumbPx = 12.dp.toPx(),
    ) ?: return@drawWithContent
    drawRoundRect(
        color = color,
        topLeft = Offset(mark.left, mark.top),
        size = Size(mark.width, mark.height),
        cornerRadius = CornerRadius(mark.width / 2f, mark.width / 2f),
    )
}
