package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkAcceleration
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkResultCodec
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.SavedCandidateResultData
import org.bindx.manager.ui.components.playground.SavedTurnResultData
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
    private val litertGpu = litert.copy(acceleration = "GPU")
    private val ggufNpuSaved = gguf.copy(acceleration = "NPU")

    @Test
    fun sameModelWithDifferentProfilesHasDistinctKeysAndRoundTrips() {
        val none = BenchmarkCandidate(litert)
        val gpu = BenchmarkCandidate(litert, acceleration = "GPU")
        assertEquals("gemma", none.uniqueKey)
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
        assertEquals(listOf("AUTO", "GPU", "NPU", "CPU"), BenchmarkAcceleration.PROFILES)
        assertNotNull(BenchmarkAcceleration.disabledReason(gguf, BenchmarkTask.TEXT, "NPU"))
        for (p in listOf("AUTO", "GPU", "CPU")) assertNull(BenchmarkAcceleration.disabledReason(gguf, BenchmarkTask.TEXT, p))
        for (p in BenchmarkAcceleration.PROFILES) assertNull(BenchmarkAcceleration.disabledReason(litert, BenchmarkTask.TEXT, p))
        assertFalse(BenchmarkAcceleration.hasProfiles(onnx, BenchmarkTask.TTS))
        assertFalse(BenchmarkAcceleration.hasProfiles(litert, BenchmarkTask.STT))
        assertEquals("GPU", BenchmarkAcceleration.nextUnused(gguf, BenchmarkTask.TEXT, listOf("AUTO")))
        assertNull(BenchmarkAcceleration.nextUnused(gguf, BenchmarkTask.TEXT, listOf("AUTO", "GPU", "CPU")))
    }

    @Test
    fun newEntriesStartOnTheSavedSettingAndSpeechHasNoProfile() {
        assertEquals("gemma|accel=GPU", BenchmarkAcceleration.newCandidate(litertGpu, BenchmarkTask.TEXT).uniqueKey)
        // AUTO is never a new entry's default; the Hub reports the concrete backend.
        assertNull(BenchmarkAcceleration.defaultFor(litert.copy(acceleration = "auto"), BenchmarkTask.TEXT))
        assertEquals("NPU", BenchmarkAcceleration.defaultFor(litert.copy(acceleration = "npu"), BenchmarkTask.TEXT))
        assertNull(BenchmarkAcceleration.newCandidate(litertGpu, BenchmarkTask.STT).acceleration)
        assertNull(BenchmarkAcceleration.newCandidate(onnx.copy(acceleration = "CPU"), BenchmarkTask.TTS, "B").acceleration)
        // Unknown or unselectable saved setting: no profile, shown as a dash, never "Hub".
        assertNull(BenchmarkAcceleration.defaultFor(litert, BenchmarkTask.TEXT))
        assertNull(BenchmarkAcceleration.defaultFor(ggufNpuSaved, BenchmarkTask.TEXT))
        assertEquals(BenchmarkAcceleration.UNKNOWN_LABEL, BenchmarkAcceleration.label(null))
    }

    @Test
    fun normalizeGivesTextEntriesAProfileAndDropsItOffText() {
        val sel = listOf(BenchmarkCandidate(litertGpu), BenchmarkCandidate(litertGpu, acceleration = "NPU"), BenchmarkCandidate(gguf, acceleration = "CPU"))
        assertEquals(listOf("gemma|accel=GPU", "gemma|accel=NPU", "qwen|accel=CPU"), BenchmarkAcceleration.normalize(sel, BenchmarkTask.TEXT).map { it.uniqueKey })
        assertEquals(listOf("gemma", "qwen"), BenchmarkAcceleration.normalize(sel, BenchmarkTask.STT).map { it.uniqueKey })
    }

    @Test
    fun savedHubEntriesMigrateToTheBackendTheyRanOn() {
        val ran = SavedCandidateResultData(
            candidateKey = "gemma", displayLabel = "Gemma", modality = Modality.TEXT_LLM,
            turns = listOf(SavedTurnResultData(prompt = "a", response = "x", backend = "Qualcomm Adreno GPU (OpenCL)")),
        )
        assertEquals("gemma|accel=GPU", BenchmarkResultCodec.resolveCandidate("gemma", listOf(litert), ran).uniqueKey)
        // Never ran: the model's saved setting.
        val idle = ran.copy(turns = emptyList())
        assertEquals("gemma|accel=CPU", BenchmarkResultCodec.resolveCandidate("gemma", listOf(litert.copy(acceleration = "CPU")), idle).uniqueKey)
        // Speech results keep no profile.
        val tts = SavedCandidateResultData(candidateKey = "kokoro::B", displayLabel = "Kokoro (B)", task = BenchmarkTask.TTS.name)
        assertNull(BenchmarkResultCodec.resolveCandidate("kokoro::B", listOf(onnx), tts).acceleration)
    }

    @Test
    fun accelColumnShowsBackendUsedAndRequestOnlyOnMismatch() {
        val col = buildSummaryMatrixColumns(1, false, false).first { it.id == "accel" }
        val ok = BenchmarkCandidateResult(
            candidate = BenchmarkCandidate(litert, acceleration = "GPU"),
            turns = listOf(TurnResult(prompt = "a", response = "x", backend = "Qualcomm Adreno GPU")),
        )
        val auto = BenchmarkCandidateResult(
            candidate = BenchmarkCandidate(gguf, acceleration = "AUTO"),
            turns = listOf(TurnResult(prompt = "a", response = "x", backend = "CPU")),
        )
        val wrong = BenchmarkCandidateResult(
            candidate = BenchmarkCandidate(litert, acceleration = "NPU"),
            turns = listOf(TurnResult(prompt = "a", response = "x", backend = "CPU")),
        )
        val pending = BenchmarkCandidateResult(candidate = BenchmarkCandidate(litert, acceleration = "CPU"))
        assertEquals("GPU", col.text(ok))
        assertEquals("CPU", col.text(auto))
        assertEquals("NPU \u2192 CPU", col.text(wrong))
        assertEquals("CPU", col.text(pending))
        assertEquals(BenchmarkAcceleration.GPU_COLOR, col.cellColor(ok))
        assertEquals(BenchmarkAcceleration.CPU_COLOR, col.cellColor(auto))
        assertTrue(BenchmarkAcceleration.isMismatch(wrong))
        assertFalse(BenchmarkAcceleration.isMismatch(auto))
        assertEquals(BenchmarkAcceleration.MISMATCH_COLOR, col.cellColor(wrong))
        assertEquals(col.color, BenchmarkAcceleration.GPU_COLOR)
        assertFalse(listOf(ok, auto, wrong, pending).any { col.text(it).contains("Hub") })
        val ids = buildSummaryMatrixColumns(1, false, false).map { it.id }
        assertEquals(ids.indexOf("format") + 1, ids.indexOf("accel"))
        assertFalse("accel" in buildSummaryMatrixColumns(1, false, false, hasText = false, hasSpeech = true).map { it.id })
    }

    @Test
    fun autoEntriesFromOlderSavesShowTheBackendThatRanOrTheHubsValue() {
        val m = org.bindx.manager.ui.model.PlaygroundModel(id = "q", displayName = "q", modality = org.bindx.core.Modality.TEXT_LLM, format = "GGUF", acceleration = "GPU")
        val auto = BenchmarkCandidate(m, acceleration = "AUTO")
        // Ran on CPU: that is what it shows.
        assertEquals("CPU", BenchmarkAcceleration.migrate(auto, BenchmarkTask.TEXT, listOf("CPU (llama.cpp)")).acceleration)
        // Never ran: the Hub's concrete value.
        assertEquals("GPU", BenchmarkAcceleration.migrate(auto, BenchmarkTask.TEXT).acceleration)
        // Hub value unknown and never ran: stays AUTO (nothing invented).
        assertEquals("AUTO", BenchmarkAcceleration.migrate(auto.copy(model = m.copy(acceleration = "")), BenchmarkTask.TEXT).acceleration)
        // A GPU entry already exists: AUTO keeps its own key and results.
        assertEquals("AUTO", BenchmarkAcceleration.migrate(auto, BenchmarkTask.TEXT, taken = setOf("q|accel=GPU")).acceleration)
        // Explicit profiles are untouched.
        assertEquals("CPU", BenchmarkAcceleration.migrate(auto.copy(acceleration = "CPU"), BenchmarkTask.TEXT, listOf("GPU")).acceleration)
    }
}
