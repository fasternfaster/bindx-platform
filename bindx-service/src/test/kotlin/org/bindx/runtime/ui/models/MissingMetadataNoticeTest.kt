package org.bindx.runtime.ui.models

import org.junit.Assert.assertEquals
import org.junit.Test

class MissingMetadataNoticeTest {
    @Test
    fun ggufWithContextFromHeaderNeedsNoSidecar() {
        assertEquals(emptyList<String>(), missingRequiredMetadata(false, "TEXT_LLM", "TEXT_LLM,VISION", 32768, "x/gemma-4-E2B.gguf"))
    }

    @Test
    fun sidecarPresentNeverWarns() {
        assertEquals(emptyList<String>(), missingRequiredMetadata(true, "TEXT_LLM", "", 0, "x/m.onnx"))
    }

    @Test
    fun textModelWithoutContextWindowNamesIt() {
        assertEquals(listOf("context window"), missingRequiredMetadata(false, "TEXT_LLM", "", 0, "x/m.gguf"))
    }

    @Test
    fun onnxVoiceWithoutConfigNamesIt() {
        assertEquals(listOf("voice config (.onnx.json)"), missingRequiredMetadata(false, "TTS", "", 0, "x/en_US-amy.onnx"))
    }

    @Test
    fun sttPackWithoutSidecarIsFine() {
        assertEquals(emptyList<String>(), missingRequiredMetadata(false, "STT", "STT", 0, "x/sherpa-pack"))
    }

    @Test
    fun litertModelWithoutSidecarOrContextNeverWarnsMissingContext() {
        assertEquals(emptyList<String>(), missingRequiredMetadata(false, "TEXT_LLM", "TEXT_LLM", 0, "file:///models/gemma-4-E2B-it.litertlm"))
        assertEquals(emptyList<String>(), missingRequiredMetadata(false, "TEXT_LLM", "TEXT_LLM", 0, "file:///models/mobilenet.tflite"))
    }
}
