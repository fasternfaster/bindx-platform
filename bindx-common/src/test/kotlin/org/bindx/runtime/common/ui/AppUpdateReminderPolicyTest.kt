package org.bindx.runtime.common.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateReminderPolicyTest {
    @Test
    fun shouldPromptWhenNeverDismissed() {
        assertTrue(AppUpdateReminderPolicy.shouldPrompt(nowMs = 1_000_000L, dismissedAtMs = 0L))
    }

    @Test
    fun shouldNotPromptWithinOneDayOfDismissal() {
        val dismissedAt = 10_000_000L
        val almostOneDayLater = dismissedAt + AppUpdateReminderPolicy.SNOOZE_DURATION_MS - 1L
        assertFalse(AppUpdateReminderPolicy.shouldPrompt(nowMs = almostOneDayLater, dismissedAtMs = dismissedAt))
    }

    @Test
    fun shouldPromptAfterOneDayHasElapsed() {
        val dismissedAt = 10_000_000L
        val exactlyOneDayLater = dismissedAt + AppUpdateReminderPolicy.SNOOZE_DURATION_MS
        assertTrue(AppUpdateReminderPolicy.shouldPrompt(nowMs = exactlyOneDayLater, dismissedAtMs = dismissedAt))
        assertTrue(AppUpdateReminderPolicy.shouldPrompt(nowMs = exactlyOneDayLater + 60_000L, dismissedAtMs = dismissedAt))
    }
}
