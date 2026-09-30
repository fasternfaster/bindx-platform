package org.bindx.chat.ui.statuschrome

import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.ui.components.ModelOption

/**
 * Best-effort Spoke-side parking slots until IPC-01.2 AIDL onStatusUpdate lands.
 *
 * Only modalities that are resident / in-flight for this turn. Typically one icon
 * (selected chat model, or the modality of the active generate). Do not seed every
 * preferred sidecar modality just because it is selected in settings.
 */
fun deriveSpokeParkingSlots(
    hubConnected: Boolean,
    currentModelName: String,
    selectedTextModel: ModelOption?,
    isGenerating: Boolean,
    isLoadingModels: Boolean,
    isListening: Boolean,
    ttsPlaybackState: TtsPlaybackState,
    /** Hub modality code for the in-flight request (TEXT_LLM / TEXT_TO_IMAGE / VISION). */
    activeInferenceModality: String? = null,
): List<ResidentModalitySlot> {
    if (!hubConnected) return emptyList()

    val slots = linkedMapOf<ParkingModality, ResidentModalitySlot>()

    fun put(
        modality: ParkingModality,
        status: ModelChromeStatus,
        modelId: String? = null,
        modelName: String? = null,
    ) {
        slots[modality] = ResidentModalitySlot(
            modality = modality,
            modelId = modelId,
            modelName = modelName,
            status = status,
        )
    }

    val textName =
        selectedTextModel?.name
            ?: currentModelName.takeIf { it.isNotBlank() && it != "No AI Engine" }

    when {
        isGenerating -> {
            val mod = ParkingModality.fromHubCode(activeInferenceModality) ?: ParkingModality.TEXT
            put(
                modality = mod,
                status = ModelChromeStatus.GENERATING,
                modelId = selectedTextModel?.id.takeIf { mod == ParkingModality.TEXT },
                modelName = textName.takeIf { mod == ParkingModality.TEXT },
            )
        }
        isListening -> {
            put(ParkingModality.STT, ModelChromeStatus.GENERATING)
        }
        ttsPlaybackState == TtsPlaybackState.LOADING -> {
            put(ParkingModality.TTS, ModelChromeStatus.LOADING_WEIGHTS)
        }
        ttsPlaybackState == TtsPlaybackState.PLAYING ||
            ttsPlaybackState == TtsPlaybackState.PAUSED -> {
            put(ParkingModality.TTS, ModelChromeStatus.GENERATING)
        }
        isLoadingModels -> {
            put(
                ParkingModality.TEXT,
                ModelChromeStatus.LOADING_WEIGHTS,
                selectedTextModel?.id,
                textName,
            )
        }
        else -> {
            if (textName != null || selectedTextModel != null) {
                put(
                    ParkingModality.TEXT,
                    ModelChromeStatus.IDLE,
                    selectedTextModel?.id,
                    textName ?: selectedTextModel?.id,
                )
            }
        }
    }

    return slots.values
        .sortedBy { it.modality.ordinal }
        .take(ParkingModality.MAX_RESIDENT)
}
