package org.bindx.chat.ui.statuschrome

import org.junit.Assert.assertEquals
import org.junit.Test

class ParkingFitTest {
    @Test
    fun fullSizeWhenItFits() {
        assertEquals(ParkingFit(30f, 5), parkingFit(availableDp = 400f, count = 5, coupledCount = 4))
    }

    @Test
    fun shrinksBeforeDropping() {
        // 4 coupled + 1 loose: fixed = 6 (border) + 4 (one gap) = 10; (140 - 10) / 5 = 26 dp.
        assertEquals(ParkingFit(26f, 5), parkingFit(availableDp = 140f, count = 5, coupledCount = 4))
    }

    @Test
    fun dropsTrailingSlotsBehindMoreMarker() {
        val fit = parkingFit(availableDp = 90f, count = 5, coupledCount = 0)
        assertEquals(22f, fit.slotDp)
        assertEquals(2, fit.visible) // 2*22 + 4 + 4 + 20 = 72 <= 90; 3 slots would need 98.
    }
}
