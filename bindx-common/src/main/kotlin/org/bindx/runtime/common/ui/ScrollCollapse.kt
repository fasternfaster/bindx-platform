package org.bindx.runtime.common.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * Dashboard chrome collapse driven by content scroll (AST-05.9).
 *
 * Sign convention matches [androidx.compose.foundation.lazy.LazyListState]: a gesture that moves away
 * from the top of the list reports negative `y`, one that travels back toward the top reports positive `y`.
 */
object ScrollCollapse {
    /** Scroll distance away from the top that collapses the chrome. */
    const val COLLAPSE_DP = 16

    /**
     * Accumulated scroll after one gesture. [consumedYPx] is what the list took, [availableYPx] is what it
     * could not take. An upward delta the list cannot take means the list is already at its top, so the
     * chrome releases.
     */
    fun nextAccumulatedPx(
        accumulatedPx: Int,
        consumedYPx: Int,
        availableYPx: Int,
        isUserGesture: Boolean,
    ): Int {
        if (!isUserGesture) return accumulatedPx
        if (consumedYPx == 0 && availableYPx > 0) return 0
        return accumulatedPx + consumedYPx
    }

    fun isCollapsed(accumulatedPx: Int, thresholdPx: Int): Boolean = accumulatedPx <= -thresholdPx
}

/** Collapse state plus the nested-scroll hook the content area carries. */
class ScrollCollapseState(private val thresholdPx: Int) {
    var accumulatedPx by mutableIntStateOf(0)
        private set

    val collapsed: Boolean get() = ScrollCollapse.isCollapsed(accumulatedPx, thresholdPx)

    /** Manual expand, used when the already-selected tab is tapped again. */
    fun expand() {
        accumulatedPx = 0
    }

    val connection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            // Drags and flings only, same gesture test as FollowStream.
            val isUserGesture = source == NestedScrollSource.UserInput || source == NestedScrollSource.SideEffect
            accumulatedPx = ScrollCollapse.nextAccumulatedPx(
                accumulatedPx,
                consumed.y.toInt(),
                available.y.toInt(),
                isUserGesture,
            )
            return Offset.Zero
        }
    }
}

@Composable
fun rememberScrollCollapseState(): ScrollCollapseState {
    val thresholdPx = with(LocalDensity.current) { ScrollCollapse.COLLAPSE_DP.dp.toPx().toInt() }
    return remember(thresholdPx) { ScrollCollapseState(thresholdPx) }
}
