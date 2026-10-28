package org.bindx.chat.ui.statuschrome

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ENG-07.3: the Hub may evict the warm text model to stage an image turn. The parking strip
 * re-reads residency on every phase change so the swapped-out icon leaves.
 */
class ResidencyRefreshDueTest {
    private fun hub(code: Int) = HubParkingStatus(code, "TEXT_TO_IMAGE", "sd15-qnn", "TEXT_LLM", "TEXT_TO_IMAGE")

    @Test
    fun turnStartAndEndRefresh() {
        assertTrue(residencyRefreshDue(null, hub(1)))
        assertTrue(residencyRefreshDue(hub(4), null))
    }

    @Test
    fun eachLaterPhaseRefreshes() {
        assertTrue(residencyRefreshDue(hub(1), hub(3)))
        assertTrue(residencyRefreshDue(hub(3), hub(4)))
    }

    @Test
    fun sameCodeDoesNotRefresh() {
        assertFalse(residencyRefreshDue(hub(4), hub(4)))
        assertFalse(residencyRefreshDue(null, null))
    }
}
