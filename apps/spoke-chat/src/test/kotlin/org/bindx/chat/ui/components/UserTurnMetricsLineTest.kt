package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Spoke settings: performance metrics off hides the prompt turn's Read line too. */
class UserTurnMetricsLineTest {
    @Test
    fun metricsOffHidesFinishedAndLiveRead() {
        assertNull(userTurnMetricsLine(false, "Read 412 tok 0.8s") { "Read 0.3s" })
        assertNull(userTurnMetricsLine(false, null) { "Read 0.3s" })
    }

    @Test
    fun metricsOnPrefersTheFinishedLine() {
        assertEquals("Read 412 tok 0.8s", userTurnMetricsLine(true, "Read 412 tok 0.8s") { "Read 0.3s" })
        assertEquals("Read 0.3s", userTurnMetricsLine(true, null) { "Read 0.3s" })
        assertNull(userTurnMetricsLine(true, null) { null })
    }
}
