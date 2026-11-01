package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkAcceleration
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkResultCodec
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.SavedCandidateResultData
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.components.playground.buildSummaryMatrixColumns
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkAccelerationTest {
    private val gguf = PlaygroundModel(id = "qwen", displayName = "Qwen", modality = Modality.TEXT_LLM, format = "GGUF")
    private val litert = PlaygroundModel(id = "gemma", displayName = "Gemma", modality = Modality.TEXT_LLM, format = "LiteRT")
    private val onnx = PlaygroundModel(id = "kokoro", displayName = "Kokoro", modality = Modality.TTS, format = "ONNX")

    @Test
    fun sameModelWithDifferentProfilesHasDistinctKeysAndRoundTrips() {
        val hub = BenchmarkCandidate(litert)
        val gpu = BenchmarkCandidate(litert, acceleration = "GPU")
        assertEquals("gemma", hub.uniqueKey)
        assertEquals("gemma|accel=GPU", gpu.uniqueKey)
        assertEquals("Gemma \u00B7 GPU", gpu.displayLabel)
        assertEquals(gpu, BenchmarkResultCodec.resolveCandidate(gpu.uniqueKey, listOf(litert), null))
        val gone = BenchmarkResultCodec.resolveCandidate(
            "old|accel=NPU",
            emptyList(),
            SavedCandidateResultData(candidateKey = "old|accel=NPU", displayLabel = "Old \u00B7 NPU", modality = Modality.TEXT_LLM),
        )
        assertEquals("NPU", gone.acceleration)
        assertEquals("Old \u00B7 NPU", gone.displayLabel)
        assertFalse(gone.isModelAvailable)
    }

    @Test
    fun unsupportedProfilesAreUnselectableUpFront() {
        assertNotNull(BenchmarkAcceleration.disabledReason(gguf, BenchmarkTask.TEXT, "NPU"))
        for (p in listOf(null, "AUTO", "GPU", "CPU")) assertNull(BenchmarkAcceleration.disabledReason(gguf, BenchmarkTask.TEXT, p))
        for (p in BenchmarkAcceleration.PROFILES) assertNull(BenchmarkAcceleration.disabledReason(litert, BenchmarkTask.TEXT, p))
        assertFalse(BenchmarkAcceleration.hasProfiles(onnx, BenchmarkTask.TTS))
        assertFalse(BenchmarkAcceleration.hasProfiles(litert, BenchmarkTask.STT))
        assertNull(BenchmarkAcceleration.disabledReason(onnx, BenchmarkTask.TTS, null))
        assertEquals("AUTO", BenchmarkAcceleration.nextUnused(gguf, BenchmarkTask.TEXT, listOf(null)))
        assertNull(BenchmarkAcceleration.nextUnused(gguf, BenchmarkTask.TEXT, listOf(null, "AUTO", "GPU", "CPU")))
    }

    @Test
    fun leavingTextTaskCollapsesProfilesToHub() {
        val sel = listOf(BenchmarkCandidate(litert), BenchmarkCandidate(litert, acceleration = "NPU"), BenchmarkCandidate(gguf, acceleration = "CPU"))
        assertEquals(sel, BenchmarkAcceleration.normalize(sel, BenchmarkTask.TEXT))
        assertEquals(listOf("gemma", "qwen"), BenchmarkAcceleration.normalize(sel, BenchmarkTask.STT).map { it.uniqueKey })
    }

    @Test
    fun accelColumnShowsRequestedAndActualAndFlagsMismatch() {
        val col = buildSummaryMatrixColumns(1, false, false).first { it.id == "accel" }
        val ok = BenchmarkCandidateResult(
            candidate = BenchmarkCandidate(litert, acceleration = "GPU"),
            turns = listOf(TurnResult(prompt = "a", response = "x", backend = "Qualcomm Adreno GPU")),
        )
        val hub = BenchmarkCandidateResult(
            candidate = BenchmarkCandidate(gguf),
            turns = listOf(TurnResult(prompt = "a", response = "x", backend = "CPU")),
        )
        val wrong = BenchmarkCandidateResult(
            candidate = BenchmarkCandidate(litert, acceleration = "NPU"),
            turns = listOf(TurnResult(prompt = "a", response = "x", backend = "CPU")),
        )
        val pending = BenchmarkCandidateResult(candidate = BenchmarkCandidate(litert, acceleration = "CPU"))
        assertEquals("GPU \u2192 GPU", col.text(ok))
        assertEquals("Hub \u2192 CPU", col.text(hub))
        assertEquals("CPU", col.text(pending))
        assertEquals(BenchmarkAcceleration.GPU_COLOR, col.cellColor(ok))
        assertEquals(BenchmarkAcceleration.CPU_COLOR, col.cellColor(hub))
        assertTrue(BenchmarkAcceleration.isMismatch(wrong))
        assertEquals(BenchmarkAcceleration.MISMATCH_COLOR, col.cellColor(wrong))
        assertEquals(col.color, BenchmarkAcceleration.GPU_COLOR)
        val ids = buildSummaryMatrixColumns(1, false, false).map { it.id }
        assertEquals(ids.indexOf("format") + 1, ids.indexOf("accel"))
        assertFalse("accel" in buildSummaryMatrixColumns(1, false, false, hasText = false, hasSpeech = true).map { it.id })
    }
}
