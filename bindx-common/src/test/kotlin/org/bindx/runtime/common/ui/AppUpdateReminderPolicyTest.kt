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

    @Test
    fun backgroundCheckRespectsIntervalAndDismissalSnooze() {
        assertTrue(
            AppUpdateReminderPolicy.shouldRunBackgroundCheck(
                nowMs = 1_000_000L,
                lastCheckAtMs = 0L,
                dismissedAtMs = 0L,
            ),
        )

        val lastCheck = 50_000_000L
        assertFalse(
            AppUpdateReminderPolicy.shouldRunBackgroundCheck(
                nowMs = lastCheck + AppUpdateReminderPolicy.BACKGROUND_CHECK_INTERVAL_MS - 1L,
                lastCheckAtMs = lastCheck,
                dismissedAtMs = 0L,
            ),
        )
        assertTrue(
            AppUpdateReminderPolicy.shouldRunBackgroundCheck(
                nowMs = lastCheck + AppUpdateReminderPolicy.BACKGROUND_CHECK_INTERVAL_MS,
                lastCheckAtMs = lastCheck,
                dismissedAtMs = 0L,
            ),
        )

        val dismissedAt = 100_000_000L
        assertFalse(
            AppUpdateReminderPolicy.shouldRunBackgroundCheck(
                nowMs = dismissedAt + AppUpdateReminderPolicy.BACKGROUND_CHECK_INTERVAL_MS + 1_000L,
                lastCheckAtMs = dismissedAt,
                dismissedAtMs = dismissedAt,
            ),
        )
        assertTrue(
            AppUpdateReminderPolicy.shouldRunBackgroundCheck(
                nowMs = dismissedAt + AppUpdateReminderPolicy.SNOOZE_DURATION_MS,
                lastCheckAtMs = dismissedAt,
                dismissedAtMs = dismissedAt,
            ),
        )
    }
}
