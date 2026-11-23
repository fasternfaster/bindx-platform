package org.bindx.runtime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoadDeathRetryContextTest {
    @Test
    fun stepsContextDownOnlyWhenWorkerDiedDuringLoad() {
        assertEquals(30720, loadDeathRetryContext(32768, splicedBytes = 0L, diedDuringLoad = true))
        assertNull(loadDeathRetryContext(32768, splicedBytes = 0L, diedDuringLoad = false))
        assertNull(loadDeathRetryContext(32768, splicedBytes = 10L, diedDuringLoad = true))
    }
}
