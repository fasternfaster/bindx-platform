package org.bindx.chat.notifications

import org.bindx.core.ExecutionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundGenerationTest {
    @Test
    fun `resolveExecutionMode maps finishInBackground to INTERACTIVE vs BACKGROUND_BATCH`() {
        assertEquals(ExecutionMode.INTERACTIVE, resolveExecutionMode(false))
        assertEquals(ExecutionMode.BACKGROUND_BATCH, resolveExecutionMode(true))
    }

    @Test
    fun `shouldNotifyBackgroundEvent fires only when enabled and backgrounded`() {
        assertFalse(shouldNotifyBackgroundEvent(finishInBackground = false, inForeground = false, kind = BackgroundNotificationKind.REPLY_FINISHED))
        assertFalse(shouldNotifyBackgroundEvent(finishInBackground = true, inForeground = true, kind = BackgroundNotificationKind.REPLY_FINISHED))
        assertFalse(shouldNotifyBackgroundEvent(finishInBackground = true, inForeground = false, kind = BackgroundNotificationKind.NONE))

        assertTrue(shouldNotifyBackgroundEvent(finishInBackground = true, inForeground = false, kind = BackgroundNotificationKind.REPLY_FINISHED))
        assertTrue(shouldNotifyBackgroundEvent(finishInBackground = true, inForeground = false, kind = BackgroundNotificationKind.INPUT_REQUIRED))
    }
}
