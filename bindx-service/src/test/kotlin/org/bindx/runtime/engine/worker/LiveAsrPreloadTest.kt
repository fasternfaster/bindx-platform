package org.bindx.runtime.engine.worker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveAsrPreloadTest {
    @Test
    fun aStartedSessionIsWarm() {
        assertTrue(LiveAsrPreload.warmed(started = true, error = ""))
    }

    @Test
    fun aHearingPackThatDoesNotStreamStillBuiltTheEncoder() {
        assertTrue(
            LiveAsrPreload.warmed(
                started = false,
                error = "this projector has a hearing encoder but not a streaming one",
            ),
        )
    }

    @Test
    fun aMissingModelIsNotWarm() {
        assertFalse(LiveAsrPreload.warmed(started = false, error = "no model is loaded on this slot"))
    }
}
