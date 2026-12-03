package org.bindx.runtime.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.R
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.ModalityFilter
import org.bindx.runtime.common.ui.ModalityTags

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
    val clean = ModalityTags.canonical(modality) ?: modality.trim()
    val key = clean.trim().uppercase().replace('-', '_').replace(' ', '_')
    return when (key) {
        "MULTIMODAL" ->
            "Multimodal" to Color(0xFF8B5CF6)

        "TEXT_LLM", "TEXT_GENERATION", "TEXTGENERATION", "TEXT", "LLM" ->
            (if (compact) "Text Gen" else "Text Generation") to Color(0xFFF59E0B)

        "TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE_GEN" ->
            (if (compact) "Image Gen" else "Image Gen") to Color(0xFFEC4899)

        "IMAGE_EDIT", "INPAINT", "IMAGE_INPAINT", "IMG_EDIT" ->
            (if (compact) "Img Edit" else "Image Edit") to Color(0xFFFF8A65)

        "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR", "AUDIO" ->
            // Compact Models-tab rows: short "STT"; default chip: "Speech Recognition"
            // (not the wide HF "Automatic Speech Recognition").
            (if (compact) "STT" else "Speech Recognition") to Color(0xFF3B82F6)

        "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO", "SPEECH_SYNTHESIS" ->
            (if (compact) "TTS" else "Text-to-Speech") to Color(0xFF10B981)

        "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT", "VISUAL_QUESTION_ANSWERING", "IMAGE" ->
            (if (compact) "Vision" else "Image-Text-to-Text") to Color(0xFF8B5CF6)

        "EMBEDDINGS", "FEATURE_EXTRACTION" ->
            (if (compact) "Embed" else "Feature Extraction") to Color(0xFF06B6D4)

        "VIDEO" ->
            (if (compact) "Video" else "Video-Text-to-Text") to Color(0xFFF97316)

        "ANY_TO_ANY", "ANY2ANY", "OMNI", "MULTIMODAL_OMNI", "ANY_ANY" ->
            "Any ↔ Any" to Color(0xFFE879F9)

        else -> clean.trim().ifBlank { "Unknown" } to Color(0xFF6B7280)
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

    // A bare "MULTIMODAL" tag means text + vision. Beside real modalities it does not add vision.
    val bareMultimodal = seen.size == 1 && seen.contains("MULTIMODAL")
    if (seen.remove("MULTIMODAL")) {
        seen.add("TEXT_LLM")
        if (bareMultimodal) seen.add("VISION")
    }
    val ordered = seen.sortedBy { MODALITY_ORDER.indexOf(it).let { i -> if (i < 0) MODALITY_ORDER.size else i } }

    return ordered.ifEmpty {
        listOf(primaryModality.trim()).filter { it.isNotBlank() }
    }
}

/** Badge order: text, then what the model sees, hears and says. */
val MODALITY_ORDER = listOf("TEXT_LLM", "VISION", "VIDEO", "STT", "TTS", "TEXT_TO_IMAGE", "IMAGE_EDIT", "EMBEDDINGS")

/** One model with more than one modality shows a single multimodal badge (white) holding one icon per modality. */
fun isMultimodal(tags: List<String>): Boolean = tags.size > 1

/** White: the multimodal badge colour, distinct from every single-modality colour (vision is violet). */
val MultimodalBadgeColor = Color(0xFFF5F5F5)

private fun normalizeModalityTag(raw: String): String? {
    val clean = ModalityTags.canonical(raw) ?: raw.trim()
    val key = clean.trim().uppercase().replace('-', '_').replace(' ', '_')
    return when (key) {
        "MULTIMODAL" -> "MULTIMODAL"
        "TEXT_LLM", "TEXT", "TEXT_GENERATION", "TEXTGENERATION", "LLM" -> "TEXT_LLM"
        "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR", "AUDIO" -> "STT"
        "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO", "SPEECH_SYNTHESIS" -> "TTS"
        "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT", "VISUAL_QUESTION_ANSWERING", "IMAGE" -> "VISION"
        "TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE_GEN" -> "TEXT_TO_IMAGE"
        "IMAGE_EDIT", "INPAINT", "IMAGE_INPAINT", "IMG_EDIT" -> "IMAGE_EDIT"
        "ANY_TO_ANY", "ANY2ANY", "OMNI", "MULTIMODAL_OMNI", "ANY_ANY" -> MODALITY_ANY_TO_ANY
        "EMBEDDINGS", "FEATURE_EXTRACTION" -> "EMBEDDINGS"
        else -> clean.trim().takeIf { it.isNotBlank() }
    }
}

fun mapToModalityIcon(modality: String): Int {
    val clean = ModalityTags.canonical(modality) ?: modality.trim()
    val key = clean.trim().uppercase().replace('-', '_').replace(' ', '_')
    return when (key) {
        "MULTIMODAL", "VISION", "VIDEO", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT", "VISUAL_QUESTION_ANSWERING", "IMAGE" -> R.drawable.ic_task_vision
        "TEXT_LLM", "TEXT", "TEXT_GENERATION", "TEXTGENERATION", "LLM" -> R.drawable.ic_task_text
        "TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE_GEN", "IMAGE_EDIT", "INPAINT", "IMAGE_INPAINT", "IMG_EDIT" -> R.drawable.ic_task_image
        "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR", "AUDIO" -> R.drawable.ic_task_stt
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
    status: ModalityTags.ModalityStatus = ModalityTags.statusOf(modality),
) {
    val clean = ModalityTags.canonical(modality) ?: modality.trim()
    val (title, color) = mapToHuggingFaceTask(clean, compact = compact)
    val iconRes = mapToModalityIcon(clean)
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
            when (status) {
                ModalityTags.ModalityStatus.UNCONFIRMED -> {
                    Text(
                        text = " ?",
                        color = Color(0xFFFFD54F),
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = fontSize,
                    )
                }

                ModalityTags.ModalityStatus.FAILED -> {
                    Text(
                        text = " ✗",
                        color = Color(0xFFEF5350),
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = fontSize,
                    )
                }

                else -> {}
            }
        }
    }
}

/**
 * A multimodal model's badge: white outline and "Multimodal" label, holding one icon per modality in that
 * modality's own colour (content description lists them, e.g. "Multimodal: Text Gen, Vision, STT, TTS").
 */
@Composable
fun MultimodalBadge(
    tags: List<String>,
    modifier: Modifier = Modifier,
    compact: Boolean = true,
    showLabel: Boolean = true,
    statuses: Map<String, ModalityTags.ModalityStatus> = emptyMap(),
) {
    val names = tags.joinToString(", ") { mapToHuggingFaceTask(it, compact = true).first }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MultimodalBadgeColor.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, MultimodalBadgeColor.copy(alpha = 0.85f)),
        modifier = modifier
            .wrapContentWidth()
            .semantics { contentDescription = "Multimodal: $names" },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = if (compact) 6.dp else 10.dp, vertical = if (compact) 2.dp else 5.dp),
        ) {
            if (showLabel) {
                Text(
                    text = "Multimodal",
                    color = MultimodalBadgeColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (compact) 10.sp else 12.sp,
                    maxLines = 1,
                    softWrap = false,
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            tags.forEach { tag ->
                val cleanTag = ModalityTags.canonical(tag) ?: tag.trim()
                val status = statuses[cleanTag] ?: ModalityTags.statusOf(tag)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 1.dp),
                ) {
                    Icon(
                        painter = painterResource(id = mapToModalityIcon(cleanTag)),
                        contentDescription = null,
                        tint = mapToHuggingFaceTask(cleanTag, compact = true).second,
                        modifier = Modifier.size(if (compact) 12.dp else 15.dp),
                    )
                    when (status) {
                        ModalityTags.ModalityStatus.UNCONFIRMED -> {
                            Text(
                                text = "?",
                                color = Color(0xFFFFD54F),
                                fontSize = if (compact) 9.sp else 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(start = 1.dp),
                            )
                        }

                        ModalityTags.ModalityStatus.FAILED -> {
                            Text(
                                text = "✗",
                                color = Color(0xFFEF5350),
                                fontSize = if (compact) 9.sp else 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(start = 1.dp),
                            )
                        }

                        else -> {}
                    }
                }
            }
        }
    }
}

/** The tuning-sheet graphic: [inputs] -> [modalities] -> [outputs], one column each, wrapping onto lines. */
@Composable
fun ModalityFlowGraphic(tags: List<String>, modifier: Modifier = Modifier) {
    val flow = ModalityFlows.of(tags)
    if (flow.modalities.isEmpty()) return
    val multimodal = isMultimodal(flow.modalities)
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color.Transparent,
        border = if (multimodal) BorderStroke(1.dp, MultimodalBadgeColor.copy(alpha = 0.6f)) else null,
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = "Inputs ${flow.inputs.joinToString()} to ${flow.modalities.joinToString()} to outputs ${flow.outputs.joinToString()}"
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            FlowColumn(flow.inputs.map { it to Color(0xFF90A4AE) })
            FlowArrow()
            FlowColumn(flow.modalities.map { mapToHuggingFaceTask(it, compact = true) }, icons = flow.modalities)
            FlowArrow()
            FlowColumn(flow.outputs.map { it to Color(0xFF90A4AE) })
        }
    }
}

@Composable
private fun FlowArrow() {
    Text("\u2192", color = Color(0xFFB0BEC5), fontSize = 16.sp, modifier = Modifier.padding(horizontal = 6.dp))
}

@Composable
private fun FlowColumn(items: List<Pair<String, Color>>, icons: List<String>? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        items.forEachIndexed { i, (label, color) ->
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = color.copy(alpha = 0.15f),
                border = BorderStroke(1.dp, color.copy(alpha = 0.6f)),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    icons?.getOrNull(i)?.let { tag ->
                        Icon(
                            painter = painterResource(id = mapToModalityIcon(tag)),
                            contentDescription = null,
                            tint = color,
                            modifier = Modifier.size(11.dp),
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                    }
                    Text(label, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/**
 * Modality badges for a model. A multimodal model gets one [MultimodalBadge]; set [grouped] false to show one
 * chip per modality instead (tuning sheet). A single-modality model gets its chip.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModalityChipsRow(
    primaryModality: String,
    modalitiesCsv: String? = null,
    modifier: Modifier = Modifier,
    compact: Boolean = true,
    grouped: Boolean = true,
) {
    if (grouped) {
        CommonModalityBadge(
            modalityCode = primaryModality,
            modalitiesCsv = modalitiesCsv.orEmpty(),
            modifier = modifier,
        )
        return
    }
    val tags = resolveDisplayModalities(primaryModality, modalitiesCsv)
    val statuses = ModalityTags.statuses(primaryModality, modalitiesCsv.orEmpty())
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        tags.forEach { tag ->
            val cleanTag = ModalityTags.canonical(tag) ?: tag.trim()
            val status = statuses[cleanTag] ?: ModalityTags.statusOf(tag)
            ModalityChip(modality = cleanTag, compact = compact, status = status)
        }
    }
}
