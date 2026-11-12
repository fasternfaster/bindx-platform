package org.bindx.runtime.service

import java.util.UUID
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams

/**
 * The request the worker runs for [IBindXService.loadModel]. The prompt is empty.
 * A GGUF speech graph still warms from its own internal phrase, which is not this prompt.
 */
internal fun modelLoadRequest(
    requestId: String,
    modelId: String,
    modality: String,
    voice: String?,
): InferenceRequest {
    val mode = modality.ifBlank { Modality.TEXT_LLM }
    return InferenceRequest(
        requestId = requestId.ifBlank { UUID.randomUUID().toString() },
        prompt = "",
        systemPrompt = if (mode.equals(Modality.TTS, ignoreCase = true)) voice?.takeIf { it.isNotBlank() } else null,
        modality = mode,
        preferredModelId = modelId,
        executionMode = ExecutionMode.PRELOAD,
        silent = true,
        historyInPrompt = true,
        sessionId = "ephemeral-preload",
        textParams = TextGenerationParams(
            maxTokens = 1,
            applyChatTemplate = false,
            maxThoughtTokens = 0,
        ),
    )
}
