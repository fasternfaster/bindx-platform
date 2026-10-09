package org.bindx.chat.ui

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
}
