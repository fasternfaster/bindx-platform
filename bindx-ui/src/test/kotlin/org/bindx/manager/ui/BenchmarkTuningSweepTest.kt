package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkEntries
import org.bindx.manager.ui.components.playground.BenchmarkResultCodec
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.BenchmarkTuningProfile
import org.bindx.manager.ui.components.playground.BenchmarkTuningSweep
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkTuningSweepTest {
    private val qwen4 = PlaygroundModel(
        id = "tf-qwen4-35b-a3b-nvfp4",
        displayName = "Qwen4-35B-A3B-NVFP4",
        modality = Modality.TEXT_LLM,
        format = "TensorFold",
        acceleration = "GPU",
    )

    private val gemma = PlaygroundModel(
        id = "gemma-4-E2B",
        displayName = "Gemma 4 E2B",
        modality = Modality.TEXT_LLM,
        format = "GGUF",
        acceleration = "GPU",
    )

    @Test
    fun `BenchmarkTuningProfile encodes and decodes TensorFold and GGUF overrides`() {
        val tf = BenchmarkTuningProfile(
            tfFastMode = false,
            tfExpBits = 2,
            moeCacheMib = 1536,
            tfMtpEnabled = true,
            tfPrefillChunk = 64,
            thoughtTier = "off",
        )
        val decodedTf = BenchmarkTuningSweep.decodeKey(tf.encodeKey())
        assertEquals(tf, decodedTf)
        assertTrue(tf.shortLabel().contains("Exact 8b"))
        assertTrue(tf.shortLabel().contains("2b exp"))
        assertTrue(tf.shortLabel().contains("C64"))

        val gguf = BenchmarkTuningProfile(contextLength = 4096, threadCount = 6, thoughtTier = "high")
        assertEquals(gguf, BenchmarkTuningSweep.decodeKey(gguf.encodeKey()))
        assertNull(BenchmarkTuningSweep.decodeKey(""))
    }

    @Test
    fun `BenchmarkCandidate uniqueKey and BenchmarkResultCodec preserve accel and tuning`() {
        val tuning = BenchmarkTuningSweep.presetsFor(qwen4).first().second
        val cand = BenchmarkCandidate(model = qwen4, acceleration = "GPU", tuning = tuning)
        assertTrue(cand.uniqueKey.contains("|accel=GPU|tune="))
        assertNotEquals(BenchmarkCandidate(model = qwen4, acceleration = "GPU").uniqueKey, cand.uniqueKey)

        val saved = BenchmarkResultCodec.toSaved(
            cand,
            BenchmarkCandidateResult(candidate = cand, turns = listOf(TurnResult(prompt = "p", response = "r")), isFinished = true),
            BenchmarkTask.TEXT,
        )
        val restored = BenchmarkResultCodec.resolveCandidate(saved.candidateKey, listOf(qwen4), saved, BenchmarkTask.TEXT)
        assertEquals("GPU", restored.acceleration)
        assertEquals(tuning, restored.tuning)
        assertEquals(cand.uniqueKey, restored.uniqueKey)
    }

    @Test
    fun `BenchmarkEntries change preserves completed entry when tuning changes`() {
        val base = BenchmarkCandidate(model = qwen4, acceleration = "GPU")
        val fast2b = BenchmarkCandidate(
            model = qwen4,
            acceleration = "GPU",
            tuning = BenchmarkTuningProfile(tfFastMode = true, tfExpBits = 2, moeCacheMib = 2048, tfMtpEnabled = true, tfPrefillChunk = 64),
        )
        val updated = BenchmarkEntries.change(listOf(base), base, fast2b, setOf(base.uniqueKey))
        assertEquals(listOf(base, fast2b), updated)
        assertTrue(BenchmarkTuningSweep.presetsFor(gemma).any { it.second.contextLength == 4096 })
    }
}
