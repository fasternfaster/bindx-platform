package org.bindx.manager.ui

import org.bindx.manager.ui.components.playground.SpeechRtf
import org.bindx.manager.ui.components.playground.VoiceSample
import org.bindx.manager.ui.components.playground.VoiceSamplerLogic
import org.bindx.manager.ui.components.playground.cancelUnfinished
import org.bindx.manager.ui.components.playground.replace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsVoiceSamplerTest {
    private val voices = listOf("Female (EN)", "Male (EN)", "Female (DE)", "Male (DE)")

    @Test
    fun filterAndSelectAllWorkOnVisibleVoices() {
        val de = VoiceSamplerLogic.filter(voices, " de")
        assertEquals(listOf("Female (DE)", "Male (DE)"), de)
        assertEquals(voices, VoiceSamplerLogic.filter(voices, ""))
        val sel = VoiceSamplerLogic.toggleAll(setOf("Male (EN)"), de)
        assertEquals(setOf("Male (EN)", "Female (DE)", "Male (DE)"), sel)
        assertEquals(setOf("Male (EN)"), VoiceSamplerLogic.toggleAll(sel, de))
        assertEquals(setOf("Male (EN)", "Female (EN)"), VoiceSamplerLogic.toggle(setOf("Male (EN)"), "Female (EN)"))
    }

    @Test
    fun runOrderFollowsTheVoiceListAndRunNeedsTextAndVoices() {
        assertEquals(listOf("Female (EN)", "Male (DE)"), VoiceSamplerLogic.runOrder(voices, setOf("Male (DE)", "Female (EN)", "Gone")))
        assertTrue(VoiceSamplerLogic.canRun("Hi", setOf("x"), running = false))
        assertFalse(VoiceSamplerLogic.canRun("  ", setOf("x"), running = false))
        assertFalse(VoiceSamplerLogic.canRun("Hi", emptySet(), running = false))
        assertFalse(VoiceSamplerLogic.canRun("Hi", setOf("x"), running = true))
    }

    @Test
    fun failedVoiceKeepsBatchAndCancelKeepsFinishedCards() {
        var rows: List<VoiceSample> = voices.take(3).map { VoiceSample.Pending(it) }
        rows = rows.replace("Female (EN)", VoiceSample.Done("Female (EN)", "/c/a.wav", firstAudioMs = 300, speech = SpeechRtf(generationMs = 1000, audioMs = 2000, totalMs = 4000, wallClock = false)))
        rows = rows.replace("Male (EN)", VoiceSample.Failed("Male (EN)", "boom"))
        rows = rows.replace("Female (DE)", VoiceSample.Running("Female (DE)")).cancelUnfinished()
        assertEquals(0.5, (rows[0] as VoiceSample.Done).rtf!!, 1e-9)
        assertTrue(rows[1] is VoiceSample.Failed)
        assertTrue(rows[2] is VoiceSample.Cancelled)
        assertEquals("IllegalStateException", VoiceSamplerLogic.failureMessage(IllegalStateException()))
    }
}
