package org.bindx.runtime.common.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactSwitchTest {
    @Test
    fun offIsSlate() {
        val paint = compactSwitchPaint(checked = false)
        assertEquals(Color(0xFF24303A), paint.track)
        assertEquals(Color(0xFF90A4AE), paint.thumb)
        assertEquals(Color(0xFF3A4A58), paint.edge)
    }

    @Test
    fun onIsTheSessionBadgeCyan() {
        val paint = compactSwitchPaint(checked = true)
        assertEquals(Color(0xFF80D8FF), paint.thumb)
        assertEquals(Color(0xFF4FC3F7), paint.edge)
        assertEquals(Color(0xFF16384A), paint.track)
    }

    @Test
    fun theTrackIsShort() {
        assertEquals(40, COMPACT_SWITCH_TRACK_WIDTH_DP)
        assertEquals(22, COMPACT_SWITCH_TRACK_HEIGHT_DP)
        assertTrue(COMPACT_SWITCH_TRACK_WIDTH_DP < 52)
        assertTrue(COMPACT_SWITCH_TRACK_HEIGHT_DP < 32)
    }
}
