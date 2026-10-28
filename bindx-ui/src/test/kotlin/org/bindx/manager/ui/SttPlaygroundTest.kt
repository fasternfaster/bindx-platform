package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.components.playground.SttInputMode
import org.bindx.manager.ui.model.ModalityClassifier
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.audio.AudioDecoder
import org.bindx.runtime.common.audio.DecodedAudio
import org.junit.Assert.*
import org.junit.Test

class SttPlaygroundTest {

    @Test
    fun testSttInputModesAvailable() {
        val modes = SttInputMode.entries
        assertEquals(3, modes.size)
        assertTrue(modes.contains(SttInputMode.SNIPPET))
        assertTrue(modes.contains(SttInputMode.FILE))
        assertTrue(modes.contains(SttInputMode.STREAM))
    }

    @Test
    fun testModalityClassifierIdentifiesSttModels() {
        assertEquals(Modality.STT, ModalityClassifier.detectModality("whisper-tiny-en.bin"))
        assertEquals(Modality.STT, ModalityClassifier.detectModality("ggml-whisper-base.bin"))
        assertEquals(Modality.STT, ModalityClassifier.detectModality("sherpa-onnx-streaming-zipformer-stt"))
        assertEquals(Modality.STT, ModalityClassifier.detectModality("my-model", declaredModality = Modality.STT))
    }

    @Test
    fun testAudioNormalizationTo16kMono() {
        // 44100 Hz Stereo audio -> should normalize to 16000 Hz Mono
        val stereoPcm = ByteArray(44100 * 4) { (it % 100).toByte() }
        val unnormalized = DecodedAudio(
            pcmData = stereoPcm,
            sampleRate = 44100,
            channels = 2,
            bitsPerSample = 16,
            durationMs = 1000L,
            wavBytes = ByteArray(0),
        )

        val normalized = AudioDecoder.normalizeTo16kMono(unnormalized)
        assertEquals(16000, normalized.sampleRate)
        assertEquals(1, normalized.channels)
        assertEquals(16, normalized.bitsPerSample)
        assertTrue(AudioDecoder.isRiffWav(normalized.wavBytes))
        assertEquals(AudioDecoder.TARGET_SAMPLE_RATE, normalized.sampleRate)
    }

    @Test
    fun testSttRealTimeFactorTelemetry() {
        val audioDurationSec = 3.0
        val recognitionElapsedMs = 600L // 0.6 seconds to recognize 3 seconds of audio

        // RTF = recognition time / audio duration = 0.6 / 3.0 = 0.20
        // (Values < 1.0 indicate faster than real-time performance)
        val rtf = (recognitionElapsedMs / 1000.0) / audioDurationSec
        assertEquals(0.2, rtf, 0.001)

        val telemetry = PlaygroundTelemetry(
            ttftMs = 180L,
            tokPerSec = (12.0 * 1000.0) / recognitionElapsedMs,
            totalTokens = 12,
            durationMs = recognitionElapsedMs,
            peakRssMb = 142L,
            isRunning = false,
        )

        assertEquals(180L, telemetry.ttftMs)
        assertEquals(20.0, telemetry.tokPerSec, 0.01)
        assertEquals(12, telemetry.totalTokens)
        assertEquals(600L, telemetry.durationMs)
        assertEquals(142L, telemetry.peakRssMb)
        assertFalse(telemetry.isRunning)
    }

    @Test
    fun testDataUriGenerationForWav() {
        val pcm = ByteArray(320) { 1 }
        val wav = AudioDecoder.wrapPcm16MonoWav(pcm, 16000)
        val uri = AudioDecoder.encodeWavToDataUri(wav)

        assertTrue(uri.startsWith("data:audio/wav;base64,"))
        val rawBase64 = uri.substringAfter("base64,")
        assertTrue(rawBase64.isNotBlank())
    }
}
