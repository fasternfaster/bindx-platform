package org.bindx.runtime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TestControlIpcHarnessTest {
    @Test
    fun rgbaBufferHasExpectedCapacityAndIsDirect() {
        val buf = TestControlIpcHarness.rgba(8, 8)
        assertEquals(8 * 8 * 4, buf.remaining())
        assertTrue(buf.isDirect)
    }

    @Test
    fun checksumIsStableForIdenticalBuffers() {
        val a = TestControlIpcHarness.rgba(4, 4)
        val b = TestControlIpcHarness.rgba(4, 4)
        assertEquals(
            TestControlIpcHarness.checksum(a.duplicate()),
            TestControlIpcHarness.checksum(b.duplicate()),
        )
    }
}
