package org.bindx.chat.audio

import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PipelineConcurrencyGovernorTest {

    private fun model(
        id: String,
        name: String,
        modality: String,
        format: String = "",
        modalitiesCsv: String = modality,
        sizeBytes: Long = 1_000_000_000L,
        isCloud: Boolean = false,
    ) = ModelOption(
        id = id,
        name = name,
        modality = modality,
        tier = "FULLY_ACCELERATED",
        sizeText = "1 GB",
        isCloud = isCloud,
        sizeBytes = sizeBytes,
        format = format,
        modalitiesCsv = modalitiesCsv,
    )

    @Test
    fun nullModelsReturnNone() {
        val decision = PipelineConcurrencyGovernor.evaluate(
            textModel = null,
            ttsModel = null,
            availMemBytes = 4_000_000_000L,
            totalMemBytes = 12_000_000_000L,
        )
        assertEquals(PipelineExecutionMode.NONE, decision.mode)
    }

    @Test
    fun sameModelReturnsIntegratedWithoutForcedSerial() {
        val lfm3 = model(
            id = "lfm3-audio",
            name = "LFM3 Audio 2B",
            modality = Modality.TEXT_LLM,
            format = "GGUF",
            modalitiesCsv = "TEXT_LLM,STT,TTS",
        )
        val decision = PipelineConcurrencyGovernor.evaluate(
            textModel = lfm3,
            ttsModel = lfm3,
            availMemBytes = 4_000_000_000L,
            totalMemBytes = 12_000_000_000L,
        )
        assertEquals(PipelineExecutionMode.INTEGRATED, decision.mode)
    }

    @Test
    fun distinctHeavyLlmsEnforceSerialEngineExclusivity() {
        val gemma = model(
            id = "gemma-4-E2B-it",
            name = "Gemma 4 E2B",
            modality = Modality.TEXT_LLM,
            format = "LITERT_BUNDLE",
            sizeBytes = 2_500_000_000L,
        )
        val lfm3 = model(
            id = "lfm3-audio-tts",
            name = "LFM3 Audio 2B",
            modality = Modality.TEXT_LLM,
            format = "GGUF",
            modalitiesCsv = "TEXT_LLM,STT,TTS",
            sizeBytes = 2_000_000_000L,
        )
        val decision = PipelineConcurrencyGovernor.evaluate(
            textModel = gemma,
            ttsModel = lfm3,
            availMemBytes = 6_000_000_000L,
            totalMemBytes = 12_000_000_000L,
        )
        assertEquals(PipelineExecutionMode.SERIAL, decision.mode)
        assertEquals("Shared Engine Exclusivity", decision.reasonTitle)
    }

    @Test
    fun auxiliaryOnnxVoiceAllowsParallelWhenHeadroomPermits() {
        val gemma = model(
            id = "gemma-4-E2B-it",
            name = "Gemma 4 E2B",
            modality = Modality.TEXT_LLM,
            format = "LITERT_BUNDLE",
            sizeBytes = 2_500_000_000L,
        )
        val piper = model(
            id = "piper-ryan",
            name = "Piper Ryan",
            modality = Modality.TTS,
            format = "ONNX",
            sizeBytes = 60_000_000L,
        )
        // 12 GB total, 4 GB available -> target headroom is 2.4 GB, permissible is 1.6 GB >= 60 MB
        val decision = PipelineConcurrencyGovernor.evaluate(
            textModel = gemma,
            ttsModel = piper,
            availMemBytes = 4_000_000_000L,
            totalMemBytes = 12_000_000_000L,
        )
        assertEquals(PipelineExecutionMode.PARALLEL, decision.mode)
        assertEquals("Parallel Execution", decision.reasonTitle)
    }

    @Test
    fun lowMemoryEnforcesSerialForAuxiliaryVoice() {
        val gemma = model(
            id = "gemma-4-E2B-it",
            name = "Gemma 4 E2B",
            modality = Modality.TEXT_LLM,
            format = "LITERT_BUNDLE",
        )
        val piper = model(
            id = "piper-ryan",
            name = "Piper Ryan",
            modality = Modality.TTS,
            format = "ONNX",
            sizeBytes = 60_000_000L,
        )
        val decision = PipelineConcurrencyGovernor.evaluate(
            textModel = gemma,
            ttsModel = piper,
            availMemBytes = 4_000_000_000L,
            totalMemBytes = 12_000_000_000L,
            lowMemory = true,
        )
        assertEquals(PipelineExecutionMode.SERIAL, decision.mode)
        assertEquals("Low System Memory", decision.reasonTitle)
    }

    @Test
    fun insufficientHeadroomEnforcesSerialForAuxiliaryVoice() {
        val gemma = model(
            id = "gemma-4-E2B-it",
            name = "Gemma 4 E2B",
            modality = Modality.TEXT_LLM,
            format = "LITERT_BUNDLE",
        )
        val piper = model(
            id = "piper-ryan",
            name = "Piper Ryan",
            modality = Modality.TTS,
            format = "ONNX",
            sizeBytes = 150_000_000L,
        )
        // 12 GB total -> headroom is 2.4 GB. Avail is 2.45 GB -> permissible is 50 MB < 150 MB
        val decision = PipelineConcurrencyGovernor.evaluate(
            textModel = gemma,
            ttsModel = piper,
            availMemBytes = 2_450_000_000L,
            totalMemBytes = 12_000_000_000L,
        )
        assertEquals(PipelineExecutionMode.SERIAL, decision.mode)
        assertEquals("Memory Headroom Constrained", decision.reasonTitle)
    }

    @Test
    fun evaluateSttNullReturnsNone() {
        val decision = PipelineConcurrencyGovernor.evaluateStt(null, null)
        assertEquals(PipelineExecutionMode.NONE, decision.mode)
    }

    @Test
    fun evaluateSttSameModelReturnsIntegrated() {
        val lfm3 = model(
            id = "lfm3-omni",
            name = "LFM3 Omni",
            modality = Modality.TEXT_LLM,
            format = "GGUF",
            modalitiesCsv = "TEXT_LLM,VISION,STT,TTS",
        )
        val decision = PipelineConcurrencyGovernor.evaluateStt(lfm3, lfm3)
        assertEquals(PipelineExecutionMode.INTEGRATED, decision.mode)
        assertEquals("Integrated Speech-In", decision.reasonTitle)
    }

    @Test
    fun evaluateSttDistinctHeavyLlmsEnforcesSerialExclusivity() {
        val gemma = model(
            id = "gemma-4-E2B-it",
            name = "Gemma 4 E2B",
            modality = Modality.TEXT_LLM,
            format = "LITERT_BUNDLE",
            modalitiesCsv = "TEXT_LLM,VISION,STT",
        )
        val lfm3 = model(
            id = "lfm3-audio-stt",
            name = "LFM3 Audio 2B",
            modality = Modality.TEXT_LLM,
            format = "GGUF",
            modalitiesCsv = "TEXT_LLM,STT,TTS",
        )
        val decision = PipelineConcurrencyGovernor.evaluateStt(textModel = gemma, sttModel = lfm3)
        assertEquals(PipelineExecutionMode.SERIAL, decision.mode)
        assertEquals("Shared Engine Exclusivity", decision.reasonTitle)
        assertEquals(org.bindx.chat.ui.statuschrome.ParkingModality.STT, decision.firstModality)
        assertEquals(org.bindx.chat.ui.statuschrome.ParkingModality.TEXT, decision.secondModality)
    }

    @Test
    fun evaluateSttDedicatedOnnxReturnsNone() {
        val gemma = model(
            id = "gemma-4-E2B-it",
            name = "Gemma 4 E2B",
            modality = Modality.TEXT_LLM,
            format = "LITERT_BUNDLE",
        )
        val sherpa = model(
            id = "sherpa-onnx-streaming",
            name = "Sherpa ONNX",
            modality = Modality.STT,
            format = "ONNX",
        )
        val decision = PipelineConcurrencyGovernor.evaluateStt(textModel = gemma, sttModel = sherpa)
        assertEquals(PipelineExecutionMode.NONE, decision.mode)
    }

    @Test
    fun evaluateVisionNullReturnsNone() {
        val decision = PipelineConcurrencyGovernor.evaluateVision(null, null)
        assertEquals(PipelineExecutionMode.NONE, decision.mode)
    }

    @Test
    fun evaluateVisionSameModelReturnsIntegrated() {
        val omni = model(
            id = "lfm3-omni",
            name = "LFM3 Omni",
            modality = Modality.TEXT_LLM,
            format = "GGUF",
            modalitiesCsv = "TEXT_LLM,VISION,STT,TTS",
        )
        val decision = PipelineConcurrencyGovernor.evaluateVision(omni, omni)
        assertEquals(PipelineExecutionMode.INTEGRATED, decision.mode)
        assertEquals("Integrated Vision", decision.reasonTitle)
    }

    @Test
    fun evaluateVisionDistinctHeavyLlmsEnforcesSerialExclusivity() {
        val omni = model(
            id = "lfm3-omni",
            name = "LFM3 Omni",
            modality = Modality.TEXT_LLM,
            format = "GGUF",
            modalitiesCsv = "TEXT_LLM,VISION,STT,TTS",
        )
        val lfm3Vl = model(
            id = "lfm3-vl",
            name = "LFM3 VL",
            modality = Modality.VISION,
            format = "GGUF",
            modalitiesCsv = "MULTIMODAL",
        )
        val decision = PipelineConcurrencyGovernor.evaluateVision(textModel = omni, visionModel = lfm3Vl)
        assertEquals(PipelineExecutionMode.SERIAL, decision.mode)
        assertEquals("Shared Engine Exclusivity", decision.reasonTitle)
        assertEquals(org.bindx.chat.ui.statuschrome.ParkingModality.VISION, decision.firstModality)
        assertEquals(org.bindx.chat.ui.statuschrome.ParkingModality.TEXT, decision.secondModality)
    }

    @Test
    fun cloudModelIsNotHeavyLlm() {
        val cloudText = model(
            id = "cloud:gpt-4o",
            name = "GPT-4o",
            modality = Modality.TEXT_LLM,
            modalitiesCsv = "TEXT_LLM,MULTIMODAL",
            isCloud = true,
        )
        assertFalse(PipelineConcurrencyGovernor.isHeavyLlm(cloudText))
    }

    @Test
    fun cloudTextModelWithLocalHeavyTtsReturnsParallel() {
        val cloudText = model(
            id = "cloud:gpt-4o",
            name = "GPT-4o",
            modality = Modality.TEXT_LLM,
            isCloud = true,
        )
        val lfm3Tts = model(
            id = "lfm3-audio-tts",
            name = "LFM3 Audio 2B",
            modality = Modality.TEXT_LLM,
            format = "GGUF",
            modalitiesCsv = "TEXT_LLM,STT,TTS",
            sizeBytes = 2_000_000_000L,
        )
        val decision = PipelineConcurrencyGovernor.evaluate(
            textModel = cloudText,
            ttsModel = lfm3Tts,
            availMemBytes = 4_000_000_000L,
            totalMemBytes = 12_000_000_000L,
        )
        assertEquals(PipelineExecutionMode.PARALLEL, decision.mode)
    }

    @Test
    fun cloudTextModelWithLocalOnnxTtsIgnoresLowMemoryAndTightHeadroom() {
        val cloudText = model(
            id = "cloud:claude-sonnet",
            name = "Claude Sonnet",
            modality = Modality.TEXT_LLM,
            isCloud = true,
        )
        val piper = model(
            id = "piper-ryan",
            name = "Piper Ryan",
            modality = Modality.TTS,
            format = "ONNX",
            sizeBytes = 150_000_000L,
        )
        val lowMemDecision = PipelineConcurrencyGovernor.evaluate(
            textModel = cloudText,
            ttsModel = piper,
            availMemBytes = 4_000_000_000L,
            totalMemBytes = 12_000_000_000L,
            lowMemory = true,
        )
        assertEquals(PipelineExecutionMode.PARALLEL, lowMemDecision.mode)

        val tightHeadroomDecision = PipelineConcurrencyGovernor.evaluate(
            textModel = cloudText,
            ttsModel = piper,
            availMemBytes = 500_000_000L,
            totalMemBytes = 12_000_000_000L,
            lowMemory = false,
        )
        assertEquals(PipelineExecutionMode.PARALLEL, tightHeadroomDecision.mode)
    }

    @Test
    fun localHeavyTextModelWithCloudTtsReturnsParallelUnderTightHeadroom() {
        val gemma = model(
            id = "gemma-4-E2B-it",
            name = "Gemma 4 E2B",
            modality = Modality.TEXT_LLM,
            format = "LITERT_BUNDLE",
        )
        val cloudTts = model(
            id = "cloud:tts-1",
            name = "Cloud TTS",
            modality = Modality.TTS,
            isCloud = true,
            sizeBytes = 0L,
        )
        val decision = PipelineConcurrencyGovernor.evaluate(
            textModel = gemma,
            ttsModel = cloudTts,
            availMemBytes = 500_000_000L,
            totalMemBytes = 12_000_000_000L,
            lowMemory = true,
        )
        assertEquals(PipelineExecutionMode.PARALLEL, decision.mode)
    }

    @Test
    fun evaluateSttWithCloudTextModelAndLocalHeavySttReturnsNone() {
        val cloudText = model(
            id = "cloud:gpt-4o",
            name = "GPT-4o",
            modality = Modality.TEXT_LLM,
            isCloud = true,
        )
        val lfm3Stt = model(
            id = "lfm3-audio-stt",
            name = "LFM3 Audio 2B",
            modality = Modality.TEXT_LLM,
            format = "GGUF",
            modalitiesCsv = "TEXT_LLM,STT,TTS",
        )
        val decision = PipelineConcurrencyGovernor.evaluateStt(textModel = cloudText, sttModel = lfm3Stt)
        assertEquals(PipelineExecutionMode.NONE, decision.mode)
    }

    @Test
    fun evaluateVisionWithCloudTextModelAndLocalHeavyVisionReturnsNone() {
        val cloudText = model(
            id = "cloud:gpt-4o",
            name = "GPT-4o",
            modality = Modality.TEXT_LLM,
            isCloud = true,
        )
        val lfm3Vl = model(
            id = "lfm3-vl",
            name = "LFM3 VL",
            modality = Modality.VISION,
            format = "GGUF",
            modalitiesCsv = "MULTIMODAL",
        )
        val decision = PipelineConcurrencyGovernor.evaluateVision(textModel = cloudText, visionModel = lfm3Vl)
        assertEquals(PipelineExecutionMode.NONE, decision.mode)
    }
}
