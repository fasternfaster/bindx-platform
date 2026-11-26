package org.bindx.runtime.common.ui.chat

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout

/**
 * Follow-the-stream transcript scroll (SPOKE-01.7).
 *
 * [deltaY] is the nested-scroll delta. Positive moves toward older turns: that is
 * the sign [androidx.compose.foundation.verticalScroll] reports for a finger drag
 * or fling that reveals earlier messages.
 */
object FollowStream {
    /** Pixels of slack that still count as the bottom. */
    const val BOTTOM_SLACK_PX = 48

    fun isAtBottom(
        offsetPx: Int,
        maxOffsetPx: Int,
        slackPx: Int = BOTTOM_SLACK_PX,
    ): Boolean {
        if (maxOffsetPx <= 0) return true
        return offsetPx >= maxOffsetPx - slackPx
    }

    /**
     * A gesture that leaves the bottom releases follow. Landing on the bottom resumes it.
     * Any other gesture keeps the current choice.
     */
    fun afterGesture(
        following: Boolean,
        deltaY: Float,
        offsetPx: Int,
        maxOffsetPx: Int,
        slackPx: Int = BOTTOM_SLACK_PX,
    ): Boolean {
        if (isAtBottom(offsetPx, maxOffsetPx, slackPx)) return true
        if (deltaY > 0f) return false
        return following
    }

    /** True when this delta would move the viewport out of the bottom slack. */
    fun gestureLeavesBottom(
        offsetPx: Int,
        maxOffsetPx: Int,
        deltaY: Float,
        slackPx: Int = BOTTOM_SLACK_PX,
    ): Boolean {
        if (deltaY <= 0f || maxOffsetPx <= 0) return false
        val projected = offsetPx - deltaY.toInt()
        return !isAtBottom(projected, maxOffsetPx, slackPx)
    }

    /** Pin only when the user is already following and the transcript grew. */
    fun shouldPin(following: Boolean, grew: Boolean): Boolean = following && grew

    /** A newly shown turn returns to the bottom. The same count holds position. */
    fun onMessageCount(
        following: Boolean,
        previousCount: Int,
        count: Int,
    ): Boolean {
        if (count != previousCount && count > 0) return true
        return following
    }

    /**
     * Pixels to add to the scroll offset when the transcript grows while following.
     * A negative [previousMaxPx] means this height is not seen yet, so the first
     * pass does not jump. Unknown or shrinking heights do not move.
     */
    fun followGrowthDeltaPx(following: Boolean, previousMaxPx: Int, maxPx: Int): Int {
        if (!following || previousMaxPx < 0 || maxPx < 0 || maxPx == Int.MAX_VALUE) return 0
        val growth = maxPx - previousMaxPx
        return if (growth > 0) growth else 0
    }

    /**
     * Total scrollable content height (`maxOffsetPx + viewportPx`), or -1 when unknown.
     * Tracking content height instead of raw `maxOffsetPx` prevents viewport shrinkage
     * (e.g., an expanding top bar) from looking like new streaming content.
     */
    fun contentHeightPx(maxOffsetPx: Int, viewportPx: Int): Int {
        if (maxOffsetPx < 0 || maxOffsetPx == Int.MAX_VALUE || viewportPx <= 0) return -1
        return maxOffsetPx + viewportPx
    }
}

/**
 * Applies [FollowStream.followGrowthDeltaPx] before the scrolling child is placed,
 * so a new line does not draw the live timer low and then snap it back.
 * [previousMaxPx] index 0 stores the last observed content height even when not following,
 * so a later follow does not replay growth from while the user was scrolled up.
 */
fun Modifier.pinFollowGrowth(
    scrollState: ScrollState,
    following: State<Boolean>,
    previousMaxPx: IntArray,
): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        val contentHeight = FollowStream.contentHeightPx(scrollState.maxValue, placeable.height)
        if (contentHeight >= 0) {
            val delta = FollowStream.followGrowthDeltaPx(following.value, previousMaxPx[0], contentHeight)
            if (delta != 0) {
                scrollState.dispatchRawDelta(delta.toFloat())
            }
            previousMaxPx[0] = contentHeight
        }
        placeable.place(0, 0)
    }
}

fun isTranscriptGesture(source: NestedScrollSource): Boolean = source == NestedScrollSource.UserInput || source == NestedScrollSource.SideEffect

/**
 * Remembers a [NestedScrollConnection] and launched effects that pin [scrollState] to the bottom
 * while [followingBottom] is true and release follow when the user drags up.
 */
@Composable
fun rememberFollowStreamConnection(
    scrollState: ScrollState,
    followingBottom: MutableState<Boolean>,
    messageCount: Int,
): NestedScrollConnection {
    var seenMessageCount by remember { mutableIntStateOf(-1) }

    LaunchedEffect(messageCount) {
        followingBottom.value = FollowStream.onMessageCount(
            followingBottom.value,
            seenMessageCount,
            messageCount,
        )
        seenMessageCount = messageCount
    }

    val connection = remember(scrollState, followingBottom) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (isTranscriptGesture(source) &&
                    FollowStream.gestureLeavesBottom(
                        scrollState.value,
                        scrollState.maxValue,
                        available.y,
                    )
                ) {
                    followingBottom.value = false
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (isTranscriptGesture(source)) {
                    followingBottom.value = FollowStream.afterGesture(
                        following = followingBottom.value,
                        deltaY = consumed.y,
                        offsetPx = scrollState.value,
                        maxOffsetPx = scrollState.maxValue,
                    )
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(followingBottom.value, messageCount) {
        if (!followingBottom.value || messageCount == 0) return@LaunchedEffect
        var lastContentHeight = -1
        snapshotFlow {
            FollowStream.contentHeightPx(scrollState.maxValue, scrollState.viewportSize)
        }.collect { contentHeight ->
            if (contentHeight < 0) return@collect
            val grew = lastContentHeight < 0 || contentHeight > lastContentHeight
            lastContentHeight = contentHeight
            if (!FollowStream.shouldPin(followingBottom.value, grew = grew)) return@collect
            val max = scrollState.maxValue
            if (max != Int.MAX_VALUE && scrollState.value != max) {
                scrollState.scrollTo(max)
            }
        }
    }

    return connection
}
