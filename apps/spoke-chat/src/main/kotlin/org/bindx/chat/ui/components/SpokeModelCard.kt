package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.R
import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.BindXModelCard
import org.bindx.runtime.common.ui.modalityOutlineColor
import org.bindx.runtime.common.ui.modelTierLevel

@Composable
fun SpokeModelCard(
    model: ModelOption,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    outlineColor: Color = modalityOutlineColor(model.modality, model.modalitiesCsv),
    detailOverride: String? = null,
    detailColor: Color = Color(0xFFAAAAAA),
    detailFontWeight: FontWeight = FontWeight.Normal,
    line1Extra: @Composable (() -> Unit)? = null,
    line2Note: @Composable (() -> Unit)? = null,
    line2Extra: @Composable (() -> Unit)? = null,
    below: @Composable (() -> Unit)? = null,
) {
    val (badgeTitle, badgeColor) = resolveSpokeModalityBadge(model)
    val formatLabel = model.format.ifBlank { "GGUF" }
    val platform = SpeechInCatalog.isPlatformRow(model)
    // Platform rows: no size/tier badge (Lev UX) — privacy detail via (i) info.
    var showPlatformInfo by remember(model.id) { mutableStateOf(false) }
    val platformInfoText = when (model.id) {
        SpeechInCatalog.PLATFORM_STT_ID -> SpeechInCatalog.INFO_PLATFORM_STT
        SpeechInCatalog.PLATFORM_TTS_ID -> SpeechInCatalog.INFO_PLATFORM_TTS
        else -> null
    }
    val effectiveLine2Note: (@Composable () -> Unit)? = when {
        line2Note != null -> line2Note

        platform && platformInfoText != null -> {
            {
                IconButton(
                    onClick = { showPlatformInfo = true },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = "Platform privacy info",
                        tint = Color(0xFFFFB74D),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        else -> null
    }
    BindXModelCard(
        name = model.name,
        detail = detailOverride ?: spokeCardDetail(model),
        formatLabel = formatLabel,
        formatIcon = painterResource(mapFormatToIcon(formatLabel)),
        outlineColor = outlineColor,
        onClick = onClick,
        modifier = modifier,
        selected = isSelected,
        detailColor = detailColor,
        detailFontWeight = detailFontWeight,
        tier = if (platform) "" else model.tier,
        modality = { SpokeModalityBadge(badgeTitle, badgeColor) },
        line1Extra = line1Extra,
        line2Note = effectiveLine2Note,
        line2Extra = line2Extra,
        below = below,
    )
    if (showPlatformInfo && platformInfoText != null) {
        AlertDialog(
            onDismissRequest = { showPlatformInfo = false },
            icon = {
                Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFFFB74D))
            },
            title = { Text("Platform engine") },
            text = { Text(platformInfoText) },
            confirmButton = {
                TextButton(onClick = { showPlatformInfo = false }) {
                    Text("OK")
                }
            },
        )
    }
}

fun spokeCardDetail(model: ModelOption): String {
    if (model.modality == Modality.STT) {
        val modeNote = model.note.ifBlank { SpeechInCatalog.noteForMode(SpeechInCatalog.resolveSttMode(model)) }
        return if (SpeechInCatalog.isPlatformRow(model)) {
            modeNote
        } else {
            modeNote + " • " + model.sizeText
        }
    }
    if (model.id == SpeechInCatalog.PLATFORM_TTS_ID) {
        return model.note
    }
    val ctx = contextSuffix(model)
    return model.sizeText + ctx
}

private fun contextSuffix(model: ModelOption): String {
    if (model.contextWindow <= 0) return ""
    if (model.modality == Modality.STT || model.modality == Modality.TTS) return ""
    val formatted = if (model.contextWindow >= 1024 && model.contextWindow % 1024 == 0) {
        "${model.contextWindow / 1024}K"
    } else {
        "${model.contextWindow}"
    }
    return " • $formatted ctx"
}

@Composable
private fun SpokeModalityBadge(title: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.18f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Icon(
                painter = painterResource(id = resolveSpokeModalityIcon(title)),
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(11.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = title,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = color,
            )
        }
    }
}

internal fun resolveSpokeModalityBadge(model: ModelOption): Pair<String, Color> {
    val mods = model.modalitiesCsv.split(',', ';', '|').map { it.trim().uppercase() }
    val isMultimodal = (mods.contains(Modality.TEXT_LLM) && mods.contains(Modality.VISION)) ||
        mods.contains("MULTIMODAL") ||
        (model.modality == Modality.TEXT_LLM && mods.contains(Modality.VISION)) ||
        (model.modality == Modality.VISION && mods.contains(Modality.TEXT_LLM))

    if (isMultimodal) {
        return "Multimodal" to Color(0xFF8B5CF6)
    }

    return when (model.modality.trim().uppercase()) {
        "TEXT_LLM", "TEXT", "LLM" -> "Text Gen" to Color(0xFFF59E0B)
        "VISION" -> "Vision" to Color(0xFF8B5CF6)
        "TEXT_TO_IMAGE" -> "Img Gen" to Color(0xFFEC4899)
        "TTS" -> "TTS" to Color(0xFF10B981)
        "STT" -> "STT" to Color(0xFF3B82F6)
        else -> model.modality.take(8) to Color(0xFF9E9E9E)
    }
}

internal fun resolveSpokeModalityIcon(title: String): Int = when (title) {
    "Multimodal", "Vision" -> R.drawable.ic_task_vision
    "Text Gen" -> R.drawable.ic_task_text
    "Img Gen" -> R.drawable.ic_task_image
    "TTS" -> R.drawable.ic_task_tts
    "STT" -> R.drawable.ic_task_stt
    else -> R.drawable.ic_task_text
}

internal fun mapFormatToIcon(format: String): Int = when (format.uppercase()) {
    "GGUF" -> R.drawable.ic_fmt_gguf
    "LITERT", "TFLITE" -> R.drawable.ic_fmt_litert
    "ONNX" -> R.drawable.ic_fmt_onnx
    "SAFETENSORS" -> R.drawable.ic_fmt_safetensors
    else -> R.drawable.ic_fmt_bin
}

internal fun resolveTierLevel(tier: String): Int = modelTierLevel(tier)
