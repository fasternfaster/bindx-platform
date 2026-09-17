package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class LifecycleManagerTest {
    @Test
    fun clampIdleTimeout_defaultsRange() {
        assertEquals(30_000L, LifecycleManager.clampIdleTimeoutMs(1_000L))
        assertEquals(120_000L, LifecycleManager.clampIdleTimeoutMs(999_000L))
        assertEquals(60_000L, LifecycleManager.clampIdleTimeoutMs(60_000L))
        assertEquals(LifecycleManager.DEFAULT_IDLE_TIMEOUT_MS, 60_000L)
    }
}
