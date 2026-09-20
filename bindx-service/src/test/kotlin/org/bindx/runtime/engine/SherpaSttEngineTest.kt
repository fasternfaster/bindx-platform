package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SherpaSttEngineTest {

    @Test
    fun testDefaultStateBeforeLoading() {
        val engine = SherpaSttEngine()
        assertFalse(engine.isResident())
        assertEquals("", engine.getPartial())
        assertFalse(engine.isEndpoint())
        assertEquals(0L, engine.feedPcm(FloatArray(0)))
        assertEquals(0L, engine.feedPcm(FloatArray(1600)))
    }

    @Test
    fun testSafeLifecycleCallsWhenUnloaded() {
        val engine = SherpaSttEngine()
        engine.reset()
        engine.inputFinished()
        engine.unload()
        assertFalse(engine.isResident())
    }
}
