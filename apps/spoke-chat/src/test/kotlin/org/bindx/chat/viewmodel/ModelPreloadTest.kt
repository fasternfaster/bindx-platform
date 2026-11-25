package org.bindx.chat.viewmodel

import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.TtsRuleOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPreloadTest {
    private fun model(id: String, modalities: String) = ModelOption(
        id = id,
        name = id,
        modality = Modality.TEXT_LLM,
        tier = "NANO",
        sizeText = "1 MB",
        modalitiesCsv = modalities,
    )

    @Test
    fun textOnlyModelLoadsTextAndNothingElse() {
        val steps = ModelPreload.plan(model("qwen", Modality.TEXT_LLM), TtsRuleOptions.AUTO_SPEAK_OFF, "piper")
        assertEquals(listOf(PreloadStep(Modality.TEXT_LLM, "qwen")), steps)
    }

    @Test
    fun coupledSpeechInIsSecondAndAutoSpeakVoiceIsLast() {
        val steps = ModelPreload.plan(
            model("gemma", "${Modality.TEXT_LLM},${Modality.STT},${Modality.TTS}"),
            TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY,
            "piper-ryan",
        )
        assertEquals(
            listOf(
                PreloadStep(Modality.TEXT_LLM, "gemma"),
                PreloadStep(Modality.STT, "gemma"),
                PreloadStep(Modality.TTS, "piper-ryan"),
            ),
            steps,
        )
    }

    @Test
    fun autoSpeakOffSkipsTheVoiceEvenWhenOneIsSelected() {
        val steps = ModelPreload.plan(
            model("gemma", "${Modality.TEXT_LLM},${Modality.STT}"),
            TtsRuleOptions.AUTO_SPEAK_OFF,
            "piper-ryan",
        )
        assertEquals(
            listOf(
                PreloadStep(Modality.TEXT_LLM, "gemma"),
                PreloadStep(Modality.STT, "gemma"),
            ),
            steps,
        )
    }

    @Test
    fun platformVoiceIsNotAModelLoad() {
        assertFalse(ModelPreload.loadsVoice(TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY, "platform:voice"))
        assertFalse(ModelPreload.loadsVoice(TtsRuleOptions.AUTO_SPEAK_OFF, "piper"))
        assertTrue(ModelPreload.loadsVoice(TtsRuleOptions.AUTO_SPEAK_THINKING_ANSWER, "piper"))
    }

    @Test
    fun noTextModelLoadsNothing() {
        assertEquals(emptyList<PreloadStep>(), ModelPreload.plan(null, TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY, "piper"))
    }

    @Test
    fun openPipelineDoesNotStartADifferentPlan() {
        assertEquals(PreloadGate.DeferCancel, gatePreload(pipelineOpen = true, covered = false))
    }

    @Test
    fun openPipelineLeavesTheCurrentLoadAlone() {
        assertEquals(PreloadGate.Keep, gatePreload(pipelineOpen = true, covered = true))
    }

    @Test
    fun closedPipelineStartsThePlan() {
        assertEquals(PreloadGate.Start, gatePreload(pipelineOpen = false, covered = false))
        assertEquals(PreloadGate.Start, gatePreload(pipelineOpen = false, covered = true))
    }

    @Test
    fun backgroundStateDefersAndCancelsPreload() {
        assertEquals(PreloadGate.DeferCancel, gatePreload(pipelineOpen = false, covered = false, inForeground = false))
        assertEquals(PreloadGate.DeferCancel, gatePreload(pipelineOpen = false, covered = true, inForeground = false))
        assertEquals(PreloadGate.DeferCancel, gatePreload(pipelineOpen = true, covered = true, inForeground = false))
    }
}
