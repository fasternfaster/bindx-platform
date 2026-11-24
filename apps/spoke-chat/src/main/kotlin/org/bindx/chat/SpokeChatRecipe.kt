package org.bindx.chat

import org.bindx.core.AiRecipe
import org.bindx.core.AiRecipeGroup
import org.bindx.core.Modality
import org.bindx.core.ModelTier

object SpokeChatRecipe {
    val RECIPE = AiRecipe(
        callingAppName = "Spoke Chat",
        groups = listOf(
            AiRecipeGroup(
                groupId = "chat",
                requiredModality = Modality.TEXT_LLM,
                minTier = ModelTier.SMALL,
                minContext = 4096,
                testedModelIds = listOf("gemma-4-E2B-it", "LFM3-1.7B", "qwen2.5-0.5b-instruct-q4_k_m"),
                purpose = "Offline chat, reasoning, and document Q&A",
            ),
            AiRecipeGroup(
                groupId = "voice_stt",
                requiredModality = Modality.STT,
                testedModelIds = listOf("sherpa-zipformer-en", "whisper-tiny.en"),
                purpose = "On-device voice dictation and live speech input",
            ),
            AiRecipeGroup(
                groupId = "voice_tts",
                requiredModality = Modality.TTS,
                testedModelIds = listOf("phonon-31m-en", "piper-en_US-lessac-medium"),
                purpose = "Spoken assistant replies",
            ),
        ),
    )
}
