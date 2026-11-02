package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkAcceleration
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkInstallCheck
import org.bindx.manager.ui.components.playground.BenchmarkSpeech
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.PlatformTts
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.components.playground.matrixColumnsFor
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformTtsTest {
    private val platform = PlaygroundModel(
        id = PlatformTts.MODEL_ID, displayName = "Android Platform TextToSpeech", modality = Modality.TTS, format = "PLATFORM",
    )

    @Test
    fun platformTtsIsRecognisedAndAvailableWithoutRuntimeInstall() {
        assertTrue(PlatformTts.isPlatform("platform-text-to-speech"))
        assertFalse(PlatformTts.isPlatform("piper-ryan"))
        assertFalse(PlatformTts.isPlatform(null))
        assertNull(BenchmarkInstallCheck.skipResult(BenchmarkCandidate(platform), BenchmarkTask.TTS, emptySet(), null))
        assertEquals(listOf(PlatformTts.DEFAULT_VOICE), BenchmarkSpeech.voiceOptions(PlatformTts.MODEL_ID, emptyList()))
    }

    @Test
    fun engineVoicesListLocalInstalledVoicesAfterSystemDefault() {
        val names = PlatformTts.voiceNames(
            listOf(
                PlatformTts.VoiceInfo("en-us-x-tpf-local", networkRequired = false, notInstalled = false),
                PlatformTts.VoiceInfo("en-us-x-iol-network", networkRequired = true, notInstalled = false),
                PlatformTts.VoiceInfo("de-de-x-deb-local", networkRequired = false, notInstalled = true),
                PlatformTts.VoiceInfo("en-gb-x-gba-local", networkRequired = false, notInstalled = false),
            ),
        )
        assertEquals(listOf(PlatformTts.DEFAULT_VOICE, "en-gb-x-gba-local", "en-us-x-tpf-local"), names)
    }

    @Test
    fun firstAudioPrefersAudioChunkThenBeginSynthesisThenStart() {
        assertEquals(120L to "onAudioAvailable", PlatformTts.firstAudio(1000, 1120, 1050, 1010))
        assertEquals(50L to "onBeginSynthesis", PlatformTts.firstAudio(1000, 0, 1050, 1010))
        assertEquals(10L to "onStart", PlatformTts.firstAudio(1000, 0, 0, 1010))
        assertEquals(0L to "none", PlatformTts.firstAudio(1000, 0, 0, 0))
    }

    @Test
    fun platformRunShowsPlatformAccelAndNoPeakRam() {
        val r = BenchmarkCandidateResult(
            BenchmarkCandidate(platform, voiceId = PlatformTts.DEFAULT_VOICE),
            task = BenchmarkTask.TTS,
            turns = listOf(TurnResult(prompt = "p", response = "r", durationMs = 500, audioDurationMs = 2000, realTimeFactor = 0.25, backend = PlatformTts.BACKEND, generationMs = 500)),
            isFinished = true,
        )
        assertEquals("Platform", BenchmarkAcceleration.cellText(r))
        assertFalse(BenchmarkAcceleration.isMismatch(r))
        val cols = matrixColumnsFor(listOf(r), 1, false, false)
        assertEquals("---", cols.first { it.id == "peakram" }.text(r))
        // Wall-clock synth-to-file, marked in the cell and labelled in RTF_DEFINITION.
        assertEquals("0.25*", cols.first { it.id == "rtf" }.text(r))
        assertTrue(r.rtfWallClock)
    }
}
