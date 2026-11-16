package org.bindx.runtime.engine

import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** IBindXService.getResidentModalities: what the Spoke parking strip shows. */
class WorkerResidencyModalitiesTest {
    @Test
    fun nothingLoadedIsEmpty() {
        assertTrue(WorkerResidencyMirror().residentModalities(textLoaded = false).isEmpty())
    }

    @Test
    fun warmTextAndTtsAreReported() {
        val m = WorkerResidencyMirror().apply { mark("TTS") }
        assertEquals(listOf(Modality.TEXT_LLM, Modality.TTS), m.residentModalities(textLoaded = true))
    }

    @Test
    fun memoryReleaseClearsEveryWorkerModality() {
        val m = WorkerResidencyMirror().apply {
            mark("STT")
            mark("TTS")
            markImage("sd15-qnn")
        }
        assertEquals(listOf(Modality.TEXT_TO_IMAGE, Modality.STT, Modality.TTS), m.residentModalities(false))
        m.clearKind("ALL")
        assertTrue(m.residentModalities(textLoaded = false).isEmpty())
    }

    @Test
    fun textEvictionLeavesDiffusion() {
        val m = WorkerResidencyMirror().apply {
            mark("STT")
            markImage("sd15-qnn")
        }
        m.clearKind("TEXT")
        assertEquals(listOf(Modality.TEXT_TO_IMAGE, Modality.STT), m.residentModalities(textLoaded = false))
    }

    @Test
    fun webApiVirtualResidencyIsReportedWithPrefix() {
        val m = WorkerResidencyMirror().apply {
            markWebApi("gpt-4o", Modality.TEXT_LLM)
        }
        assertEquals(listOf("WEB_API:TEXT_LLM"), m.residentModalities(textLoaded = false))
        // keptReadyLabel only names on-device models, web API does not appear in keptReadyLabel
        assertEquals("llama-3-8b kept ready", m.keptReadyLabel("llama-3-8b"))
    }
}
