package org.bindx.chat.ui.statuschrome

import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.ui.components.ModelOption

/**
 * Best-effort Spoke-side parking slots until IPC-01.2 AIDL onStatusUpdate lands.
 *
 * Driven from client-visible signals (selected models, isGenerating, listening,
 * TTS playback). Hub residency sub-phases (LOADING_WEIGHTS / COMPILING_SHADERS /
 * WARMING_UP / SWAPPING partners) are incomplete without the AIDL bus - see TODO.
 */
fun deriveSpokeParkingSlots(
    hubConnected: Boolean,
    currentModelName: String,
    selectedTextModel: ModelOption?,
    selectedVisionModel: ModelOption?,
    selectedSttModel: ModelOption?,
    selectedImageGenModel: ModelOption?,
    hasLocalTts: Boolean,
    hasLocalStt: Boolean,
    isGenerating: Boolean,
    isLoadingModels: Boolean,
    isListening: Boolean,
    ttsPlaybackState: TtsPlaybackState,
    pendingHasImage: Boolean = false,
): List<ResidentModalitySlot> {
    if (!hubConnected) return emptyList()

    val slots = linkedMapOf<ParkingModality, ResidentModalitySlot>()

    val textName = selectedTextModel?.name
        ?: currentModelName.takeIf { it.isNotBlank() && it != "No AI Engine" }
    if (textName != null || selectedTextModel != null) {
        val status = when {
            isGenerating && !pendingHasImage -> ModelChromeStatus.GENERATING
            isLoadingModels -> ModelChromeStatus.LOADING_WEIGHTS
            else -> ModelChromeStatus.IDLE
        }
        slots[ParkingModality.TEXT] = ResidentModalitySlot(
            modality = ParkingModality.TEXT,
            modelId = selectedTextModel?.id,
            modelName = textName ?: selectedTextModel?.id,
            status = status,
        )
    }

    if (selectedVisionModel != null) {
        val visionBusy = isGenerating && pendingHasImage
        slots[ParkingModality.VISION] = ResidentModalitySlot(
            modality = ParkingModality.VISION,
            modelId = selectedVisionModel.id,
            modelName = selectedVisionModel.name,
            status = if (visionBusy) ModelChromeStatus.GENERATING else ModelChromeStatus.IDLE,
        )
    }

    if (selectedImageGenModel != null) {
        slots[ParkingModality.IMAGE] = ResidentModalitySlot(
            modality = ParkingModality.IMAGE,
            modelId = selectedImageGenModel.id,
            modelName = selectedImageGenModel.name,
            status = ModelChromeStatus.IDLE,
        )
    }

    if (hasLocalStt || selectedSttModel != null) {
        slots[ParkingModality.STT] = ResidentModalitySlot(
            modality = ParkingModality.STT,
            modelId = selectedSttModel?.id,
            modelName = selectedSttModel?.name,
            status = if (isListening) ModelChromeStatus.GENERATING else ModelChromeStatus.IDLE,
        )
    }

    if (hasLocalTts) {
        val ttsStatus = when (ttsPlaybackState) {
            TtsPlaybackState.LOADING -> ModelChromeStatus.LOADING_WEIGHTS
            TtsPlaybackState.PLAYING, TtsPlaybackState.PAUSED -> ModelChromeStatus.GENERATING
            TtsPlaybackState.IDLE -> ModelChromeStatus.IDLE
        }
        slots[ParkingModality.TTS] = ResidentModalitySlot(
            modality = ParkingModality.TTS,
            status = ttsStatus,
        )
    }

    return slots.values
        .sortedBy { it.modality.ordinal }
        .take(ParkingModality.MAX_RESIDENT)
}
