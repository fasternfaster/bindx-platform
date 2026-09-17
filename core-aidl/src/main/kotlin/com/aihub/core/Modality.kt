package com.aihub.core

object Modality {
    const val TEXT_LLM = "TEXT_LLM"
    const val STT = "STT"
    const val TTS = "TTS"
    const val VISION = "VISION"
    const val TEXT_TO_IMAGE = "TEXT_TO_IMAGE"
    const val UNCLASSIFIED = "UNCLASSIFIED"

    val ALL = listOf(TEXT_LLM, STT, TTS, VISION, TEXT_TO_IMAGE)

    fun isUsable(modality: String): Boolean = ALL.any { it.equals(modality, ignoreCase = true) }
}
