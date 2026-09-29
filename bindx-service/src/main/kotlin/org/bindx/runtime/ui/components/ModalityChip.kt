package org.bindx.runtime.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.R

/** Special UI tag for omni / any-to-any models (distinct chip; primary modality still routes). */
const val MODALITY_ANY_TO_ANY = "ANY_TO_ANY"

/**
 * Hugging Face–style modality label + accent color shared by consent,
 * Apps tab, Models tab, and the permissions editor.
 *
 * Compact list rows use short labels (e.g. STT → "STT", not the long HF task name).
 *
 * Multi-chip convention (Models tab / tuning metadata):
 * - If sidecar lists several modalities (or comma-separated), show multiple compact chips.
 * - If tagged any-to-any / omni, show a single **"Any ↔ Any"** chip (distinct color).
 * - Primary [modality] still drives Hub routing; extra chips are informational until
 *   Hub supports multi-capability routing.
 */
fun mapToHuggingFaceTask(modality: String, compact: Boolean = false): Pair<String, Color> {
    val key = modality.trim().uppercase().replace('-', '_').replace(' ', '_')
    return when (key) {
        "MULTIMODAL" ->
            "Multimodal" to Color(0xFF8B5CF6)

        "TEXT_LLM", "TEXT_GENERATION", "TEXTGENERATION", "TEXT", "LLM" ->
            (if (compact) "Text Gen" else "Text Generation") to Color(0xFFF59E0B)

        "TEXT_TO_IMAGE", "IMAGE_GENERATION" ->
            (if (compact) "Img Gen" else "Text-to-Image") to Color(0xFFEC4899)

        "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR" ->
            // Compact Models-tab rows: short "STT"; default chip: "Speech Recognition"
            // (not the wide HF "Automatic Speech Recognition").
            (if (compact) "STT" else "Speech Recognition") to Color(0xFF3B82F6)

        "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO", "SPEECH_SYNTHESIS" ->
            (if (compact) "TTS" else "Text-to-Speech") to Color(0xFF10B981)

        "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT", "VISUAL_QUESTION_ANSWERING" ->
            (if (compact) "Vision" else "Image-Text-to-Text") to Color(0xFF8B5CF6)

        "EMBEDDINGS", "FEATURE_EXTRACTION" ->
            (if (compact) "Embed" else "Feature Extraction") to Color(0xFF06B6D4)

        "ANY_TO_ANY", "ANY2ANY", "OMNI", "MULTIMODAL_OMNI", "ANY_ANY" ->
            "Any ↔ Any" to Color(0xFFE879F9)

        else -> modality.trim().ifBlank { "Unknown" } to Color(0xFF6B7280)
    }
}

/**
 * Resolve which chips to show for a model.
 *
 * @param primaryModality routing modality (single Hub capability code)
 * @param modalitiesCsv optional comma-separated list from sidecar `modalities` /
 *   comma-separated `modality` field; may include ANY_TO_ANY / OMNI tags
 */
fun resolveDisplayModalities(
    primaryModality: String,
    modalitiesCsv: String? = null,
): List<String> {
    val fromCsv = modalitiesCsv
        ?.split(',', ';', '|')
        ?.map { it.trim() }
        ?.filter { it.isNotBlank() }
        .orEmpty()
    val fromPrimarySplit = primaryModality
        .split(',', ';', '|')
        .map { it.trim() }
        .filter { it.isNotBlank() }

    val candidates = when {
        fromCsv.isNotEmpty() -> fromCsv
        fromPrimarySplit.size > 1 -> fromPrimarySplit
        else -> listOf(primaryModality.trim()).filter { it.isNotBlank() }
    }

    val anyToAny = candidates.firstOrNull { tag ->
        val k = tag.uppercase().replace('-', '_').replace(' ', '_')
        k in setOf("ANY_TO_ANY", "ANY2ANY", "OMNI", "MULTIMODAL_OMNI", "ANY_ANY")
    }
    if (anyToAny != null) return listOf(MODALITY_ANY_TO_ANY)

    // Dedupe while preserving order; normalize known codes when possible
    val seen = linkedSetOf<String>()
    for (raw in candidates) {
        val normalized = normalizeModalityTag(raw) ?: raw.trim()
        if (normalized.isNotBlank()) seen.add(normalized)
    }

    // If model has both TEXT_LLM and VISION, display single "MULTIMODAL" badge
    if (seen.contains("TEXT_LLM") && seen.contains("VISION")) {
        return listOf("MULTIMODAL")
    }
    if (seen.contains("MULTIMODAL")) {
        return listOf("MULTIMODAL")
    }

    return seen.toList().ifEmpty {
        listOf(primaryModality.trim()).filter { it.isNotBlank() }
    }
}

private fun normalizeModalityTag(raw: String): String? {
    val key = raw.trim().uppercase().replace('-', '_').replace(' ', '_')
    return when (key) {
        "MULTIMODAL" -> "MULTIMODAL"
        "TEXT_LLM", "TEXT", "TEXT_GENERATION", "TEXTGENERATION", "LLM" -> "TEXT_LLM"
        "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR" -> "STT"
        "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO", "SPEECH_SYNTHESIS" -> "TTS"
        "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT", "VISUAL_QUESTION_ANSWERING" -> "VISION"
        "TEXT_TO_IMAGE", "IMAGE_GENERATION" -> "TEXT_TO_IMAGE"
        "ANY_TO_ANY", "ANY2ANY", "OMNI", "MULTIMODAL_OMNI", "ANY_ANY" -> MODALITY_ANY_TO_ANY
        "EMBEDDINGS", "FEATURE_EXTRACTION" -> "EMBEDDINGS"
        else -> raw.trim().takeIf { it.isNotBlank() }
    }
}

fun mapToModalityIcon(modality: String): Int {
    val key = modality.trim().uppercase().replace('-', '_').replace(' ', '_')
    return when (key) {
        "MULTIMODAL", "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT", "VISUAL_QUESTION_ANSWERING" -> R.drawable.ic_task_vision
        "TEXT_LLM", "TEXT", "TEXT_GENERATION", "TEXTGENERATION", "LLM" -> R.drawable.ic_task_text
        "TEXT_TO_IMAGE", "IMAGE_GENERATION" -> R.drawable.ic_task_image
        "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR" -> R.drawable.ic_task_stt
        "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO", "SPEECH_SYNTHESIS" -> R.drawable.ic_task_tts
        "ANY_TO_ANY", "ANY2ANY", "OMNI", "MULTIMODAL_OMNI", "ANY_ANY" -> R.drawable.ic_task_omni
        else -> R.drawable.ic_task_text
    }
}

@Composable
fun ModalityChip(
    modality: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    fontSize: TextUnit = if (compact) 10.sp else 12.sp,
    horizontalPadding: Dp = if (compact) 6.dp else 10.dp,
    verticalPadding: Dp = if (compact) 2.dp else 5.dp,
) {
    val (title, color) = mapToHuggingFaceTask(modality, compact = compact)
    val iconRes = mapToModalityIcon(modality)
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.18f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
        modifier = modifier.wrapContentWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = verticalPadding),
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(if (compact) 11.dp else 14.dp),
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = title,
                color = color,
                fontWeight = FontWeight.Bold,
                fontSize = fontSize,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** One or more compact modality chips (multi-capability / Any ↔ Any convention). */
@Composable
fun ModalityChipsRow(
    primaryModality: String,
    modalitiesCsv: String? = null,
    modifier: Modifier = Modifier,
    compact: Boolean = true,
) {
    val tags = resolveDisplayModalities(primaryModality, modalitiesCsv)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        tags.forEach { tag ->
            ModalityChip(modality = tag, compact = compact)
        }
    }
}
