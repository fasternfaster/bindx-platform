package org.bindx.manager.ui

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.bindx.manager.ui.components.centeredBelowAnchorPopup
import org.junit.Assert.assertEquals
import org.junit.Test

class CenteredPopupTest {
    @Test
    fun menuIsCenteredAndStartsAtTheAnchorBottom() {
        val offset = centeredBelowAnchorPopup().calculatePosition(
            anchorBounds = IntRect(10, 20, 40, 80),
            windowSize = IntSize(100, 200),
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = IntSize(40, 50),
        )
        assertEquals(IntOffset(30, 80), offset)
    }

    @Test
    fun aMenuWiderThanTheWindowStaysOnScreen() {
        val offset = centeredBelowAnchorPopup().calculatePosition(
            anchorBounds = IntRect(0, 0, 10, 40),
            windowSize = IntSize(100, 200),
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = IntSize(140, 20),
        )
        assertEquals(IntOffset(0, 40), offset)
    }
}
