package org.bindx.chat.ui.statuschrome

import androidx.compose.ui.graphics.Color
import org.bindx.chat.R

/**
 * Lifecycle states for Spoke / Hub model-status chrome (IPC-01.2 / IPC-01.9 preview codes).
 * Shared by the Tune lab and [ModelStatusParkingStrip].
 */
enum class ModelChromeStatus(val displayName: String) {
    IDLE("IDLE"),
    LOADING_WEIGHTS("LOADING_WEIGHTS"),
    COMPILING_SHADERS("COMPILING_SHADERS"),
    WARMING_UP("WARMING_UP"),
    GENERATING("GENERATING"),
    UNLOADING("UNLOADING"),
    SWAPPING("SWAPPING"),
}

/**
 * Up to five resident modalities shown in the Spoke parking strip.
 * Ordered stably by [ordinal] so layout does not reshuffle on every emit.
 */
enum class ParkingModality(
    val displayName: String,
    val hubCode: String,
    val iconRes: Int,
    val tint: Color,
) {
    TEXT("Text", "TEXT_LLM", R.drawable.ic_task_text, Color(0xFFFFB74D)),
    IMAGE("Image", "TEXT_TO_IMAGE", R.drawable.ic_task_image, Color(0xFFF06292)),
    STT("Speech input", "STT", R.drawable.ic_task_stt, Color(0xFF64B5F6)),
    TTS("Speech output", "TTS", R.drawable.ic_task_tts, Color(0xFF4DD0A7)),
    VISION("Vision", "VISION", R.drawable.ic_task_vision, Color(0xFFB39DDB)),
    ;

    companion object {
        const val MAX_RESIDENT = 5

        fun fromHubCode(code: String?): ParkingModality? {
            if (code.isNullOrBlank()) return null
            val key = code.trim().uppercase().replace('-', '_').replace(' ', '_')
            return when (key) {
                "TEXT_LLM", "TEXT", "TEXT_GENERATION", "LLM" -> TEXT
                "TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE" -> IMAGE
                "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR" -> STT
                "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO" -> TTS
                "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT" -> VISION
                else -> null
            }
        }
    }
}

/**
 * One resident (or transitioning) modality slot in the parking strip.
 */
data class ResidentModalitySlot(
    val modality: ParkingModality,
    val modelId: String? = null,
    val modelName: String? = null,
    val status: ModelChromeStatus = ModelChromeStatus.IDLE,
    /** Partner modality when [status] is SWAPPING. */
    val swapPartner: ParkingModality? = null,
    /** Lifecycle animation progress 0-1 (load/unload/swap/warm). */
    val progress: Float = 0f,
    /** When SWAPPING, true if this slot is the morph source (from / unload side). */
    val isSwapSource: Boolean = false,
    /** Served by the one resident multimodal model: drawn inside its white border (EPIC_MULTIMODAL_UX). */
    val coupled: Boolean = false,
)

/**
 * Indices after which an animated corridor gap should open (between neighbors).
 * Used so icons slide apart for swap/load/unload transitions.
 */
fun corridorGapAfterIndices(slots: List<ResidentModalitySlot>): Set<Int> {
    if (slots.isEmpty()) return emptySet()
    val gaps = linkedSetOf<Int>()
    slots.forEachIndexed { i, slot ->
        when (slot.status) {
            ModelChromeStatus.SWAPPING -> {
                val partnerIdx =
                    slot.swapPartner?.let { partner ->
                        slots.indexOfFirst { it.modality == partner }
                    } ?: -1
                if (partnerIdx >= 0) {
                    gaps += minOf(i, partnerIdx)
                } else if (i < slots.lastIndex) {
                    gaps += i
                }
            }

            ModelChromeStatus.LOADING_WEIGHTS,
            ModelChromeStatus.UNLOADING,
            -> {
                if (i > 0) gaps += i - 1
                if (i < slots.lastIndex) gaps += i
            }

            else -> Unit
        }
    }
    return gaps
}
