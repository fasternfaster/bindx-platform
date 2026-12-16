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
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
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

private data class CommonLightBadgeStyle(val bg: Color, val border: Color, val ink: Color)

private fun commonLightTintedStyle(color: Color): CommonLightBadgeStyle = when (color) {
    Color(0xFFF59E0B), Color(0xFFFFB74D) -> CommonLightBadgeStyle(Color(0xFFFEF3C7), Color(0xFFF59E0B), Color(0xFF92400E))
    Color(0xFF8B5CF6), Color(0xFFB39DDB) -> CommonLightBadgeStyle(Color(0xFFEDE9FE), Color(0xFFA78BFA), Color(0xFF5B21B6))
    Color(0xFF3B82F6), Color(0xFF64B5F6) -> CommonLightBadgeStyle(Color(0xFFDBEAFE), Color(0xFF60A5FA), Color(0xFF1E40AF))
    Color(0xFF10B981), Color(0xFF4DD0A7) -> CommonLightBadgeStyle(Color(0xFFD1FAE5), Color(0xFF34D399), Color(0xFF065F46))
    Color(0xFFEC4899), Color(0xFFF06292) -> CommonLightBadgeStyle(Color(0xFFFCE7F3), Color(0xFFF472B6), Color(0xFF9D174D))
    Color(0xFFF97316), Color(0xFFFF8A65) -> CommonLightBadgeStyle(Color(0xFFFFEDD5), Color(0xFFFB923C), Color(0xFF9A3412))
    Color(0xFF80D8FF), Color(0xFF38BDF8) -> CommonLightBadgeStyle(Color(0xFFE0F2FE), Color(0xFF38BDF8), Color(0xFF075985))
    Color(0xFFFF5252) -> CommonLightBadgeStyle(Color(0xFFFEE2E2), Color(0xFFF87171), Color(0xFF991B1B))
    else -> CommonLightBadgeStyle(Color(0xFFE8EEF5), Color(0xFF94A3B8), Color(0xFF1E293B))
}

private fun vividLightJewel(color: Color): Color = when (color) {
    Color(0xFFF59E0B), Color(0xFFFFB74D) -> Color(0xFFD97706)
    Color(0xFF8B5CF6), Color(0xFFB39DDB) -> Color(0xFF7C3AED)
    Color(0xFF3B82F6), Color(0xFF64B5F6) -> Color(0xFF2563EB)
    Color(0xFF10B981), Color(0xFF4DD0A7) -> Color(0xFF059669)
    Color(0xFFEC4899), Color(0xFFF06292) -> Color(0xFFDB2777)
    Color(0xFFF97316), Color(0xFFFF8A65) -> Color(0xFFEA580C)
    Color(0xFF80D8FF), Color(0xFF38BDF8) -> Color(0xFF0284C7)
    Color(0xFFFF5252) -> Color(0xFFDC2626)
    else -> if (color.luminance() > 0.45f) {
        Color(color.red * 0.58f, color.green * 0.58f, color.blue * 0.58f, 1f)
    } else {
        color
    }
}

/** The tools glyph. Not a modality the pipeline can load. */
@Composable
fun ToolCapabilityGlyph(modifier: Modifier = Modifier, size: Dp = 11.dp, tint: Color? = null) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val resolvedTint = tint ?: if (isLight) Color(0xFF0284C7) else Color(0xFF80D8FF)
    Icon(
        painter = painterResource(id = R.drawable.ic_task_tools),
        contentDescription = "Tools",
        tint = resolvedTint,
        modifier = modifier.size(size),
    )
}

val COMMON_BADGE_HEIGHT = 22.dp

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
    compact: Boolean = false,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val tags = ModalityTags.of(modalityCode, modalitiesCsv)
    val isMulti = tags.size > 1
    var showDialog by remember { mutableStateOf(false) }
    val badgeHeight = if (compact) 18.dp else COMMON_BADGE_HEIGHT
    val badgeShape = RoundedCornerShape(if (compact) 4.dp else 6.dp)
    val hPad = if (compact) 4.dp else 6.dp
    val iconSize = if (compact) 10.dp else 11.dp
    val badgeTextStyle = LocalTextStyle.current.copy(
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both,
        ),
    )

    if (isMulti) {
        Surface(
            shape = badgeShape,
            color = if (isLight) Color(0xFFE8EEF5) else MultimodalWhite.copy(alpha = 0.10f),
            border = BorderStroke(1.dp, if (isLight) Color(0xFF64748B) else MultimodalWhite.copy(alpha = 0.85f)),
            modifier = modifier
                .height(badgeHeight)
                .clickable {
                    if (onClick != null) onClick() else showDialog = true
                },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = hPad),
            ) {
                if (!compact) {
                    Text(
                        text = "Multimodal",
                        color = if (isLight) Color(0xFF0F172A) else MultimodalWhite,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        maxLines = 1,
                        style = badgeTextStyle,
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                }
                val statuses = ModalityTags.statuses(modalityCode, modalitiesCsv)
                tags.forEach { tag ->
                    val status = statuses[tag] ?: ModalityTags.ModalityStatus.CONFIRMED
                    val tagColor = commonModalityColor(tag)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 1.dp),
                    ) {
                        Icon(
                            painter = painterResource(id = commonModalityIcon(tag)),
                            contentDescription = null,
                            tint = if (isLight) vividLightJewel(tagColor) else tagColor,
                            modifier = Modifier.size(iconSize),
                        )
                        when (status) {
                            ModalityTags.ModalityStatus.UNCONFIRMED -> {
                                Text(
                                    text = "?",
                                    color = if (isLight) Color(0xFFD97706) else Color(0xFFFFD54F),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.padding(start = 1.dp),
                                )
                            }

                            ModalityTags.ModalityStatus.FAILED -> {
                                Text(
                                    text = "✗",
                                    color = if (isLight) Color(0xFFDC2626) else Color(0xFFEF5350),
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
        val lightStyle = if (isLight) commonLightTintedStyle(effectiveColor) else null
        val pillFill = if (isLight) lightStyle!!.bg else effectiveColor.copy(alpha = 0.18f)
        val pillBorder = if (isLight) lightStyle!!.border else effectiveColor.copy(alpha = 0.45f)
        val pillContent = if (isLight) lightStyle!!.ink else effectiveColor
        val statuses = ModalityTags.statuses(modalityCode, modalitiesCsv)
        val singleStatus = statuses[modalityCode] ?: ModalityTags.statusOf(modalityCode)
        val statusSuffix = when (singleStatus) {
            ModalityTags.ModalityStatus.UNCONFIRMED -> " ?"
            ModalityTags.ModalityStatus.FAILED -> " ✗"
            ModalityTags.ModalityStatus.CONFIRMED -> ""
        }
        val rawLabel = if (taskTag.isNotBlank() && taskTag != "Multimodal") taskTag else commonModalityFace(modalityCode).first
        val displayLabel = if (compact) {
            when (rawLabel) {
                "Text Gen" -> "Text"
                "Image Gen" -> "Image"
                else -> rawLabel
            }
        } else {
            rawLabel
        }
        Surface(
            shape = badgeShape,
            color = pillFill,
            border = BorderStroke(1.dp, pillBorder),
            modifier = modifier
                .height(badgeHeight)
                .clickable {
                    if (onClick != null) onClick() else showDialog = true
                },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = hPad),
            ) {
                Icon(
                    painter = painterResource(id = commonModalityIcon(modalityCode)),
                    contentDescription = null,
                    tint = pillContent,
                    modifier = Modifier.size(iconSize),
                )
                Spacer(modifier = Modifier.width(if (compact) 2.dp else 3.dp))
                Text(
                    text = displayLabel + statusSuffix,
                    color = pillContent,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (compact) 9.sp else 10.sp,
                    lineHeight = if (compact) 11.sp else 12.sp,
                    maxLines = 1,
                    style = badgeTextStyle,
                )
                if (callsTools) {
                    Spacer(modifier = Modifier.width(3.dp))
                    ToolCapabilityGlyph(tint = if (isLight) pillContent else null)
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
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val pillBg = if (isLight) Color(0xFFE8EEF5) else Color(0xFF2C323D)
    val pillBorder = if (isLight) Color(0xFF94A3B8) else Color(0xFF3F4756)
    val pillContent = if (isLight) Color(0xFF1E293B) else Color(0xFFB0BEC5)

    Surface(
        shape = RoundedCornerShape(4.dp),
        color = pillBg,
        border = BorderStroke(1.dp, pillBorder),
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
                tint = pillContent,
                modifier = Modifier.size(11.dp),
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = formatLabel,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = pillContent,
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
    height: Dp = COMMON_BADGE_HEIGHT,
    onClick: (() -> Unit)? = null,
) {
    var showDialog by remember { mutableStateOf(false) }
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val pillBg = if (isLight) Color(0xFFE8EEF5) else Color(0xFF252A34)
    val pillBorder = if (isLight) Color(0xFF94A3B8) else Color(0xFF3D4452)
    val pillContent = if (isLight) Color(0xFF1E293B) else Color(0xFF90A4AE)

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = pillBg,
        border = BorderStroke(1.dp, pillBorder),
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
                color = pillContent,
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

fun formatTierLabel(tierCode: String): String = tierCode.trim().uppercase()

/**
 * Explainer for Real-Time Factor (RTF) used on speech cards, details, and benchmark views.
 */
fun rtfExplainer(): Pair<String, String> =
    "Real-Time Factor (RTF)" to
        "RTF = processing time ÷ audio length.\n\nLower is better. Below 1.0x means faster than real time (for example, 0.2x processes 5 seconds of audio in 1 second). Above 1.0x means slower than real time."

/**
 * Interactive RTF badge with an info icon that explains what RTF means and that lower is better.
 */
@Composable
fun CommonRtfBadge(
    text: String,
    modifier: Modifier = Modifier,
    accentColor: Color = Color(0xFF00E676),
    onClick: (() -> Unit)? = null,
) {
    var showDialog by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = accentColor.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
        modifier = modifier.clickable {
            if (onClick != null) onClick() else showDialog = true
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        ) {
            Text(
                text = text,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = accentColor,
            )
        }
    }

    if (showDialog && onClick == null) {
        val (title, desc) = rtfExplainer()
        InfoTooltipDialog(title = title, infoText = desc, onDismiss = { showDialog = false })
    }
}
