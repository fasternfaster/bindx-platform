package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkerResidencyMirrorTest {
    @Test
    fun textLifecycleUnloadLeavesDiffusionResident() {
        val mirror = WorkerResidencyMirror()
        mirror.mark("TTS")
        mirror.mark("STT")
        mirror.mark("IMAGE")
        val unloaded = mutableListOf<String>()

        mirror.releaseForTextLifecycle { unloaded += it }

        assertEquals(listOf("TEXT", "TTS", "STT"), unloaded)
        assertFalse(mirror.tts.get())
        assertFalse(mirror.stt.get())
        assertTrue(mirror.image.get())
    }
}
