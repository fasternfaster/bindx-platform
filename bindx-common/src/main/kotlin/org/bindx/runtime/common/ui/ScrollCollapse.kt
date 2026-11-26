package org.bindx.runtime.common.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
 *
 * The chrome consumes its own height change out of the gesture before the list gets the rest, so the row under
 * the finger never drifts: chrome shrink pixels + list scroll pixels = finger pixels. That only holds while the
 * pixels the chrome claims equal the height it actually gives up, which is why [ScrollCollapseState.rangePx] is
 * the measured chrome travel (header height plus the tab row travel), not a fixed constant.
 */
object ScrollCollapse {
    /** Tab row height the chrome gives up between fully open and fully collapsed. */
    const val TAB_TRAVEL_DP = 38

    /** 0 = fully open, 1 = fully collapsed. */
    fun nextProgress(progress: Float, deltaYPx: Float, rangePx: Float): Float = (progress - deltaYPx / rangePx).coerceIn(0f, 1f)

    /** Pixels of the gesture the chrome takes, in the sign of [deltaYPx]; never more than its remaining travel. */
    fun chromeConsumedPx(progress: Float, deltaYPx: Float, rangePx: Float): Float = (progress - nextProgress(progress, deltaYPx, rangePx)) * rangePx

    /** Drags and flings only, same gesture test as FollowStream. Compose 1.7 folds programmatic scroll into [SideEffect]. */
    fun isGesture(source: NestedScrollSource): Boolean = source == NestedScrollSource.UserInput || source == NestedScrollSource.SideEffect
}

/** Chrome progress plus the nested-scroll hook the content area carries. */
class ScrollCollapseState(var rangePx: Float) {
    /** 0 = fully open, 1 = fully collapsed. */
    var progress by mutableFloatStateOf(0f)
        private set

    /**
     * When true, downward drags (`available.y > 0`) scroll the content first and only expand
     * the chrome in `onPostScroll` once the content reaches its top.
     */
    var contentFirstExpand: Boolean = false

    /** Manual expand, used when the already-selected tab is tapped again. */
    fun expand() {
        progress = 0f
    }

    /** Direct vertical drag delta (in pixels), used by non-scrollable header bars. */
    fun scrollBy(deltaYPx: Float): Float = take(deltaYPx, NestedScrollSource.UserInput)

    private fun take(deltaYPx: Float, source: NestedScrollSource): Float {
        if (!ScrollCollapse.isGesture(source) || rangePx <= 0f) return 0f
        val target = ScrollCollapse.nextProgress(progress, deltaYPx, rangePx)
        val consumed = (progress - target) * rangePx
        progress = target
        return consumed
    }

    val connection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (contentFirstExpand && available.y > 0f) return Offset.Zero
            return Offset(0f, take(available.y, source))
        }

        // Pixels the list could not take (a short list already at its top) still move the chrome.
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.SideEffect && !contentFirstExpand) {
                take(consumed.y + available.y, source)
            } else {
                take(available.y, source)
            }
            return Offset.Zero
        }
    }
}

val LocalScrollCollapseState = compositionLocalOf<ScrollCollapseState?> { null }

/** The chrome starts at its tab-row travel; [ScrollAwareTopBar] updates [rangePx] once the header is measured. */
@Composable
fun rememberScrollCollapseState(): ScrollCollapseState {
    val initialRange = with(LocalDensity.current) { ScrollCollapse.TAB_TRAVEL_DP.dp.toPx() }
    return remember(initialRange) { ScrollCollapseState(initialRange) }
}
