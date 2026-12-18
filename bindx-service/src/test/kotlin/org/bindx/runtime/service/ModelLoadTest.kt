package org.bindx.runtime.service

import android.os.SharedMemory
import io.mockk.mockk
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelLoadTest {
    @Test
    fun loadCarriesNoPromptAndWritesNoInspectorRow() {
        val request = modelLoadRequest("req-1", "qwen", Modality.TEXT_LLM, voice = "Female (US)")
        assertEquals("", request.prompt)
        assertEquals("qwen", request.preferredModelId)
        assertEquals(Modality.TEXT_LLM, request.modality)
        assertEquals(ExecutionMode.PRELOAD, request.executionMode)
        assertNull(request.systemPrompt)
        assertFalse(request.writesInspectorRow())
    }

    @Test
    fun speechLoadKeepsTheVoiceOffThePrompt() {
        val request = modelLoadRequest("req-2", "lfm3", Modality.TTS, voice = "Female (US)")
        assertEquals("", request.prompt)
        assertEquals("Female (US)", request.systemPrompt)
        assertEquals(Modality.TTS, request.modality)
        assertFalse(request.writesInspectorRow())
    }

    @Test
    fun aNormalTurnStillWritesAnInspectorRow() {
        val request = InferenceRequest(requestId = "req-3", prompt = "hello", modality = Modality.TEXT_LLM)
        assertTrue(request.writesInspectorRow())
    }

    @Test
    fun aSilentTextTurnStillWritesAnInspectorRow() {
        val request = InferenceRequest(requestId = "req-4", prompt = "heard", silent = true)
        assertTrue(request.writesInspectorRow())
    }

    @Test
    fun aSilentVoiceDetectionTurnDoesNotWriteAnInspectorRow() {
        val request = InferenceRequest(
            requestId = "req-5",
            prompt = "Transcribe",
            silent = true,
            audioMemories = listOf(mockk<SharedMemory>(relaxed = true)),
        )
        assertFalse(request.writesInspectorRow())
    }
}
