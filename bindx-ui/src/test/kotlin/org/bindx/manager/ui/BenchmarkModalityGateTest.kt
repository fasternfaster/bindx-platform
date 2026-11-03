package org.bindx.manager.ui

import org.bindx.manager.ui.components.playground.BenchmarkModalityGate
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.runtime.common.ui.ModalityFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkModalityGateTest {
    private val textOnly = listOf("TEXT_LLM")
    private val vision = listOf("TEXT_LLM", "VISION")
    private val tts = listOf("TTS")
    private val stt = listOf("STT")

    @Test
    fun textTaskAcceptsTextAndVisionModelsButDisablesSpeechOnly() {
        val req = BenchmarkModalityGate.requirements(BenchmarkTask.TEXT, imageCount = 0)
        assertNull(BenchmarkModalityGate.disabledReason(textOnly, req))
        assertNull(BenchmarkModalityGate.disabledReason(listOf("VISION"), req))
        assertEquals("No text generation", BenchmarkModalityGate.disabledReason(tts, req))
    }

    @Test
    fun imagesRequireVisionAndDisableTextOnlyModels() {
        val req = BenchmarkModalityGate.requirements(BenchmarkTask.TEXT, imageCount = 1)
        assertEquals("No vision input", BenchmarkModalityGate.disabledReason(textOnly, req))
        assertNull(BenchmarkModalityGate.disabledReason(vision, req))
        assertEquals("No text generation / vision input", BenchmarkModalityGate.disabledReason(stt, req))
    }

    @Test
    fun speechTasksRequireTheirModality() {
        val ttsReq = BenchmarkModalityGate.requirements(BenchmarkTask.TTS, 0)
        val sttReq = BenchmarkModalityGate.requirements(BenchmarkTask.STT, 0)
        assertNull(BenchmarkModalityGate.disabledReason(tts, ttsReq))
        assertEquals("No speech output (TTS)", BenchmarkModalityGate.disabledReason(textOnly, ttsReq))
        assertNull(BenchmarkModalityGate.disabledReason(stt, sttReq))
        assertEquals("No speech input (STT)", BenchmarkModalityGate.disabledReason(tts, sttReq))
    }

    @Test
    fun addingImagesUnselectsModelsWithoutVision() {
        val selected = listOf("qwen" to textOnly, "gemma" to vision)
        val req = BenchmarkModalityGate.requirements(BenchmarkTask.TEXT, imageCount = 2)
        val (kept, removed) = BenchmarkModalityGate.prune(selected, { it.second }, req)
        assertEquals(listOf("gemma"), kept.map { it.first })
        assertEquals(listOf("qwen"), removed.map { it.first })
        assertEquals(
            "Unselected 1 model(s) without vision input: qwen",
            BenchmarkModalityGate.pruneNotice(removed.map { it.first }, listOf("vision input")),
        )
    }

    @Test
    fun videoRequiresVideoAndDocumentsDoNot() {
        val videoReq = BenchmarkModalityGate.requirements(BenchmarkTask.TEXT, imageCount = 0, hasVideo = true)
        assertEquals("No video input", BenchmarkModalityGate.disabledReason(textOnly, videoReq))
        assertNull(BenchmarkModalityGate.disabledReason(listOf("TEXT_LLM", "VIDEO"), videoReq))
        assertEquals(
            setOf(ModalityFilter.TEXT, ModalityFilter.VIDEO),
            BenchmarkModalityGate.requiredFilters(BenchmarkTask.TEXT, imageCount = 0, hasVideo = true),
        )
        assertNull(BenchmarkModalityGate.disabledReason(textOnly, BenchmarkModalityGate.requirements(BenchmarkTask.TEXT, 0)))
    }

    @Test
    fun taskNameRoundTripsAndDefaultsToText() {
        assertEquals(BenchmarkTask.STT, BenchmarkTask.fromName("STT"))
        assertEquals(BenchmarkTask.IMAGE, BenchmarkTask.fromName("IMAGE"))
        assertEquals(BenchmarkTask.TEXT, BenchmarkTask.fromName(null))
        assertEquals(BenchmarkTask.TEXT, BenchmarkTask.fromName("bogus"))
    }
}
