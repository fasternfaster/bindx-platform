package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatDrawerWidthTest {
    @Test
    fun portraitUsesStandardPhoneFraction() {
        assertEquals(337, computeDrawerWidthDp(screenWidthDp = 411, isLandscape = false))
    }

    @Test
    fun landscapeCapsDrawerAt320DpInsteadOfOverStretching() {
        assertEquals(320, computeDrawerWidthDp(screenWidthDp = 915, isLandscape = true))
        assertEquals(302, computeDrawerWidthDp(screenWidthDp = 720, isLandscape = true))
    }

    @Test
    fun narrowScreenClampsToScreenWidth() {
        assertEquals(240, computeDrawerWidthDp(screenWidthDp = 240, isLandscape = false))
    }
}
