package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The keep-warm notification names every resident (SPRINT_22 Task 14). */
class WorkerResidencyMirrorTest {
    @Test
    fun labelNamesTextFirstThenImage() {
        val m = WorkerResidencyMirror().apply { markImage("sd15-qnn") }
        assertEquals("gemma-4-E2B-it + sd15-qnn kept ready", m.keptReadyLabel("gemma-4-E2B-it"))
    }

    @Test
    fun imageOnlyLabel() {
        val m = WorkerResidencyMirror().apply { markImage("sd15-qnn") }
        assertEquals("sd15-qnn kept ready", m.keptReadyLabel(null))
    }

    @Test
    fun voiceEnginesAreNamed() {
        val m = WorkerResidencyMirror().apply {
            mark("STT")
            mark("TTS")
        }
        assertEquals("speech-to-text + voice kept ready", m.keptReadyLabel(null))
    }

    @Test
    fun nothingResidentFailsFast() {
        assertThrows(IllegalStateException::class.java) { WorkerResidencyMirror().keptReadyLabel(null) }
    }

    @Test
    fun residentKindsAndImageClear() {
        val m = WorkerResidencyMirror().apply {
            markImage("sd15-qnn")
            mark("TTS")
        }
        assertEquals(setOf(ResidencyEviction.IMAGE, ResidencyEviction.TTS), m.residentKinds())
        m.clearKind("IMAGE")
        assertEquals(setOf(ResidencyEviction.TTS), m.residentKinds())
        assertNull(m.imageModelId.get())
    }

    @Test
    fun imageMustCarryItsModelId() {
        assertThrows(IllegalArgumentException::class.java) { WorkerResidencyMirror().mark("IMAGE") }
    }

    @Test
    fun coupledEntryNamesAMultimodalModelsModalities() {
        val m = WorkerResidencyMirror()
        org.junit.Assert.assertEquals("COUPLED:TEXT_LLM,VISION,STT,TTS", m.coupledEntry("TEXT_LLM, VISION,STT,TTS"))
        org.junit.Assert.assertNull(m.coupledEntry("TEXT_LLM"))
        org.junit.Assert.assertNull(m.coupledEntry(null))
    }

    @Test
    fun localSttClearsStaleWebApiStt() {
        val m = WorkerResidencyMirror()
        m.markWebApi("cloud-stt", org.bindx.core.Modality.STT)
        m.mark(ResidencyEviction.STT)
        assertNull(m.webApiModelId.get())
        assertEquals(listOf(org.bindx.core.Modality.STT), m.residentModalities(textLoaded = false))
    }
}
