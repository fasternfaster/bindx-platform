package org.bindx.runtime.common.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.R

/**
 * Explainer for modalities (Text LLM, Vision, STT, TTS, Image Gen, etc.)
 */
fun modalityExplainer(modalityCode: String, taskTag: String = ""): Pair<String, String> = when (modalityCode.trim().uppercase().replace('-', '_').replace(' ', '_')) {
    "TEXT_LLM", "TEXT", "LLM", "TEXT_GENERATION" ->
        "Text Generation (LLM)" to "Generates text responses, conversational reasoning, and summaries using local on-device autoregressive generation."

    "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT", "VISUAL_QUESTION_ANSWERING" ->
        "Vision & Multimodal Understanding" to "Processes images and visual frames alongside text to understand visual scenes, answer questions, and extract context."

    "VIDEO" ->
        "Video Understanding" to "Processes multi-frame video clips and visual sequences alongside text on-device for temporal scene comprehension."

    "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR" ->
        "Speech-to-Text (STT)" to "Transcribes spoken voice audio into text on-device for live dictation, commands, and real-time conversation."

    "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO" ->
        "Text-to-Speech (TTS)" to "Synthesizes natural-sounding speech audio from text tokens in real time without network connectivity."

    "TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE", "IMAGE_GEN" ->
        "Text-to-Image Generation" to "Generates high-resolution images from descriptive text prompts directly on your device GPU/NPU."

    "IMAGE_EDIT", "INPAINT", "IMAGE_INPAINT", "IMG_EDIT" ->
        "Image Editing & Inpainting" to "Modifies or regenerates image regions and masks using local diffusion models."

    "EMBEDDINGS", "FEATURE_EXTRACTION" ->
        "Embeddings" to "Generates dense vector embeddings for semantic search and retrieval."

    else -> {
        val label = if (taskTag.isNotBlank()) taskTag else modalityCode
        "$label Modality" to "Executes specialized on-device machine learning inference for $label tasks."
    }
}

/**
 * Explainer for STT operational modes (Streaming vs Batch).
 */
fun sttModeExplainer(sttMode: String): Pair<String, String> = when (sttMode.trim().lowercase()) {
    "streaming" -> "Streaming STT" to "Transcribes incoming audio in real time as speech chunks arrive with minimal latency (e.g. Sherpa-ONNX streaming Zipformer)."
    "batch" -> "Batch STT" to "Transcribes recorded audio segments or whole utterances upon completion, prioritizing accuracy over continuous streaming (e.g. Whisper.cpp)."
    else -> "$sttMode Mode" to "Operational speech recognition processing mode ($sttMode)."
}

/**
 * Explainer for gated model status.
 */
fun gatedModelExplainer(hasToken: Boolean): Pair<String, String> = if (hasToken) {
    "Gated Model (Authenticated)" to "This model requires author license acceptance on Hugging Face. Your stored Hugging Face access token will be used to authorize download and access."
} else {
    "Gated Model (Access Token Required)" to "This model is gated by its authors on Hugging Face. You must accept the model's agreement on Hugging Face and provide an access token to download it."
}

/** The tools glyph. Not a modality the pipeline can load. */
@Composable
fun ToolCapabilityGlyph(modifier: Modifier = Modifier, size: Dp = 11.dp) {
    Icon(
        painter = painterResource(id = R.drawable.ic_task_tools),
        contentDescription = "Tools",
        tint = Color(0xFF80D8FF),
        modifier = modifier.size(size),
    )
}

/**
 * Common interactive Modality Badge supporting single and multimodal models with internal icons.
 * [callsTools] draws the tools glyph on the same row. It is not another modality.
 */
@Composable
fun CommonModalityBadge(
    modalityCode: String,
    taskTag: String = "",
    taskColor: Color = commonModalityColor(modalityCode),
    modalitiesCsv: String = "",
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    callsTools: Boolean = false,
) {
    val tags = ModalityTags.of(modalityCode, modalitiesCsv)
    val isMulti = tags.size > 1
    var showDialog by remember { mutableStateOf(false) }

    if (isMulti) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MultimodalWhite.copy(alpha = 0.10f),
            border = BorderStroke(1.dp, MultimodalWhite.copy(alpha = 0.85f)),
            modifier = modifier.clickable {
                if (onClick != null) onClick() else showDialog = true
            },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = "Multimodal",
                    color = MultimodalWhite,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                )
                Spacer(modifier = Modifier.width(3.dp))
                val statuses = ModalityTags.statuses(modalityCode, modalitiesCsv)
                tags.forEach { tag ->
                    val status = statuses[tag] ?: ModalityTags.ModalityStatus.CONFIRMED
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 1.dp),
                    ) {
                        Icon(
                            painter = painterResource(id = commonModalityIcon(tag)),
                            contentDescription = null,
                            tint = commonModalityColor(tag),
                            modifier = Modifier.size(11.dp),
                        )
                        when (status) {
                            ModalityTags.ModalityStatus.UNCONFIRMED -> {
                                Text(
                                    text = "?",
                                    color = Color(0xFFFFD54F),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.padding(start = 1.dp),
                                )
                            }

                            ModalityTags.ModalityStatus.FAILED -> {
                                Text(
                                    text = "✗",
                                    color = Color(0xFFEF5350),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.padding(start = 1.dp),
                                )
                            }

                            ModalityTags.ModalityStatus.CONFIRMED -> {}
                        }
                    }
                }
                if (callsTools) {
                    Spacer(modifier = Modifier.width(3.dp))
                    ToolCapabilityGlyph()
                }
            }
        }
    } else {
        val effectiveColor = if (taskColor != MultimodalWhite) taskColor else commonModalityColor(modalityCode)
        val statuses = ModalityTags.statuses(modalityCode, modalitiesCsv)
        val singleStatus = statuses[modalityCode] ?: ModalityTags.statusOf(modalityCode)
        val statusSuffix = when (singleStatus) {
            ModalityTags.ModalityStatus.UNCONFIRMED -> " ?"
            ModalityTags.ModalityStatus.FAILED -> " ✗"
            ModalityTags.ModalityStatus.CONFIRMED -> ""
        }
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = effectiveColor.copy(alpha = 0.18f),
            border = BorderStroke(1.dp, effectiveColor.copy(alpha = 0.45f)),
            modifier = modifier.clickable {
                if (onClick != null) onClick() else showDialog = true
            },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Icon(
                    painter = painterResource(id = commonModalityIcon(modalityCode)),
                    contentDescription = null,
                    tint = effectiveColor,
                    modifier = Modifier.size(11.dp),
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = (if (taskTag.isNotBlank() && taskTag != "Multimodal") taskTag else commonModalityFace(modalityCode).first) + statusSuffix,
                    color = effectiveColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                )
                if (callsTools) {
                    Spacer(modifier = Modifier.width(3.dp))
                    ToolCapabilityGlyph()
                }
            }
        }
    }

    if (showDialog && onClick == null) {
        val statuses = ModalityTags.statuses(modalityCode, modalitiesCsv)
        val hasUnconfirmed = statuses.values.any { it == ModalityTags.ModalityStatus.UNCONFIRMED }
        val hasFailed = statuses.values.any { it == ModalityTags.ModalityStatus.FAILED }
        val statusNote = when {
            hasFailed -> "\n\n❌ Capability Probe Failed: One or more modalities failed an active capability test on this endpoint. Check that companion weights (e.g. mmproj) are loaded on your server and re-probe in Model Tuning."
            hasUnconfirmed -> "\n\n⚠️ Unconfirmed Modality (?): Detected from Hugging Face model repository or architecture, but the Web API server has not confirmed that companion projector/audio weights are loaded. Test capability in Model Tuning to verify."
            else -> ""
        }
        val (title, desc) = if (isMulti) {
            "Multimodal Architecture" to ("Processes and correlates multiple modalities (" + tags.joinToString(", ") { commonModalityFace(it).first } + ") in a unified local neural network pipeline." + statusNote)
        } else {
            val (t, d) = modalityExplainer(modalityCode, taskTag)
            t to (d + statusNote)
        }
        InfoTooltipDialog(title = title, infoText = desc, onDismiss = { showDialog = false })
    }
}

/**
 * Common interactive Format Badge.
 */
@Composable
fun CommonFormatBadge(
    formatLabel: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    var showDialog by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(4.dp),
        color = Color(0xFF2C323D),
        border = BorderStroke(1.dp, Color(0xFF3F4756)),
        modifier = modifier.clickable {
            if (onClick != null) onClick() else showDialog = true
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
        ) {
            Icon(
                painter = painterResource(id = commonFormatIcon(formatLabel)),
                contentDescription = null,
                tint = Color(0xFFB0BEC5),
                modifier = Modifier.size(11.dp),
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = formatLabel,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFFB0BEC5),
            )
        }
    }

    if (showDialog && onClick == null) {
        val (title, desc) = formatExplainer(formatLabel)
        InfoTooltipDialog(title = title, infoText = desc, onDismiss = { showDialog = false })
    }
}

/**
 * Common interactive Tier Badge.
 */
@Composable
fun CommonTierBadge(
    tier: String,
    modifier: Modifier = Modifier,
    height: Dp = 20.dp,
    onClick: (() -> Unit)? = null,
) {
    var showDialog by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(4.dp),
        color = Color(0xFF252A34),
        border = BorderStroke(1.dp, Color(0xFF3D4452)),
        modifier = modifier
            .height(height)
            .clickable {
                if (onClick != null) onClick() else showDialog = true
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 6.dp),
        ) {
            ModelTierBars(tier = tier, modifier = Modifier.padding(end = 4.dp))
            Text(
                text = formatTierLabel(tier),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF90A4AE),
            )
        }
    }

    if (showDialog && onClick == null) {
        val (title, desc) = tierExplainer(tier)
        InfoTooltipDialog(title = title, infoText = desc, onDismiss = { showDialog = false })
    }
}

/**
 * Common interactive STT Mode Badge (Streaming / Batch).
 */
@Composable
fun CommonSttModeBadge(
    sttMode: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    if (sttMode.isBlank()) return
    var showDialog by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = Color(0x2280D8FF),
        border = BorderStroke(1.dp, Color(0xFF80D8FF)),
        modifier = modifier.clickable {
            if (onClick != null) onClick() else showDialog = true
        },
    ) {
        Text(
            text = sttMode.uppercase(),
            color = Color(0xFF80D8FF),
            fontWeight = FontWeight.Bold,
            fontSize = 9.sp,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
        )
    }

    if (showDialog && onClick == null) {
        val (title, desc) = sttModeExplainer(sttMode)
        InfoTooltipDialog(title = title, infoText = desc, onDismiss = { showDialog = false })
    }
}

/**
 * Common interactive Gated Badge.
 * Only shows a lock if hasToken is false. Shows verified/unlocked badge if token is present.
 */
@Composable
fun CommonGatedBadge(
    hasToken: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (hasToken) Color(0x2200E676) else Color(0x33FFB74D),
        border = BorderStroke(1.dp, if (hasToken) Color(0xFF00E676) else Color(0xFFFFB74D)),
        modifier = modifier.clickable { onClick() },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
        ) {
            Icon(
                imageVector = if (hasToken) Icons.Default.VerifiedUser else Icons.Default.Lock,
                contentDescription = null,
                tint = if (hasToken) Color(0xFF00E676) else Color(0xFFFFB74D),
                modifier = Modifier.size(10.dp),
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = if (hasToken) "AUTH" else "GATED",
                color = if (hasToken) Color(0xFF00E676) else Color(0xFFFFB74D),
                fontWeight = FontWeight.Bold,
                fontSize = 9.sp,
            )
        }
    }
}

fun formatTierLabel(tierCode: String): String = when (tierCode.trim().uppercase()) {
    "NANO" -> "Nano"
    "SMALL" -> "Small"
    "MEDIUM" -> "Medium"
    "LARGE" -> "Large"
    else -> tierCode.trim().lowercase().replaceFirstChar { it.uppercase() }
}
