package org.bindx.runtime.common.ui.chat

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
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
}

/**
 * Applies [FollowStream.followGrowthDeltaPx] before the scrolling child is placed,
 * so a new line does not draw the live timer low and then snap it back.
 * [previousMaxPx] index 0 is updated for a finite max even when not following,
 * so a later follow does not replay growth from while the user was scrolled up.
 */
fun Modifier.pinFollowGrowth(
    scrollState: ScrollState,
    following: State<Boolean>,
    previousMaxPx: IntArray,
): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        val max = scrollState.maxValue
        if (max != Int.MAX_VALUE) {
            val delta = FollowStream.followGrowthDeltaPx(following.value, previousMaxPx[0], max)
            if (delta != 0) {
                scrollState.dispatchRawDelta(delta.toFloat())
            }
            previousMaxPx[0] = max
        }
        placeable.place(0, 0)
    }
}

fun isTranscriptGesture(source: NestedScrollSource): Boolean =
    source == NestedScrollSource.UserInput || source == NestedScrollSource.SideEffect
