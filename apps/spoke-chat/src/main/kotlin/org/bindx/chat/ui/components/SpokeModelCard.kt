package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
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
import org.bindx.chat.ui.theme.LocalSpokeColors
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.BindXModelCard
import org.bindx.runtime.common.ui.FavoriteCardMark
import org.bindx.runtime.common.ui.ToolCallCapability
import org.bindx.runtime.common.ui.ToolCapabilityGlyph
import org.bindx.runtime.common.ui.favoriteModalitiesShown
import org.bindx.runtime.common.ui.modalityOutlineColor
import org.bindx.runtime.common.ui.modelTierLevel

fun resolveSpokeCloudBadge(model: ModelOption): Pair<String, Color> {
    val isChecking = model.classificationError?.startsWith("Connectivity check", ignoreCase = true) == true
    val isInaccessible = (!model.isAvailable || model.classificationError != null) && !isChecking
    val text = when {
        isInaccessible -> "☁️❌ API"
        isChecking -> "☁️⏳ API"
        else -> "☁️ API"
    }
    val color = when {
        isInaccessible -> Color(0xFFFF5252)
        isChecking -> Color(0xFFFFB74D)
        else -> Color(0xFF80D8FF)
    }
    return text to color
}

@Composable
fun SpokeModelCard(
    model: ModelOption,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    activeModality: org.bindx.chat.ui.statuschrome.ParkingModality? = null,
    activeModalities: Set<org.bindx.chat.ui.statuschrome.ParkingModality>? = null,
    outlineColor: Color = modalityOutlineColor(model.modality, model.modalitiesCsv),
    detailOverride: String? = null,
    detailColor: Color = LocalSpokeColors.current.textMuted,
    detailFontWeight: FontWeight = FontWeight.Normal,
    line1Extra: @Composable (() -> Unit)? = null,
    line2Note: @Composable (() -> Unit)? = null,
    line2Extra: @Composable (() -> Unit)? = null,
    below: @Composable (() -> Unit)? = null,
) {
    val (badgeTitle, badgeColor) = resolveSpokeModalityBadge(model)
    val favoriteTags = favoriteModalitiesShown(model.favoriteModalities, model.modality, model.modalitiesCsv)
    val formatLabel = if (model.isCloud) "" else model.format.ifBlank { "GGUF" }
    val platform = SpeechInCatalog.isPlatformRow(model)
    // Platform rows: no size/tier badge (Lev UX) — privacy detail via (i) info.
    var showPlatformInfo by remember(model.id) { mutableStateOf(false) }
    var showCloudErrorTooltip by remember(model.id) { mutableStateOf(false) }
    val platformInfoText = when (model.id) {
        SpeechInCatalog.PLATFORM_STT_ID -> SpeechInCatalog.INFO_PLATFORM_STT
        SpeechInCatalog.PLATFORM_TTS_ID -> SpeechInCatalog.INFO_PLATFORM_TTS
        else -> null
    }
    val effectiveLine2Note: (@Composable () -> Unit)? = when {
        line2Note != null && platform && platformInfoText != null -> {
            {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    line2Note()
                    IconButton(
                        onClick = { showPlatformInfo = true },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            Icons.Default.Info,
                            contentDescription = "Platform privacy info",
                            tint = LocalSpokeColors.current.accentAmber,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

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
    val isChecking = model.classificationError?.startsWith("Connectivity check", ignoreCase = true) == true
    val isDisconnected = (!model.isAvailable || model.classificationError != null) && !isChecking
    val effectiveOutlineColor = when {
        isDisconnected -> Color(0xFFFF5252)
        isChecking -> Color(0xFFFFB74D)
        else -> outlineColor
    }

    val cloudBadgeContent: (@Composable () -> Unit)? = if (model.isCloud) {
        {
            val spoke = LocalSpokeColors.current
            val (text, darkColor) = resolveSpokeCloudBadge(model)
            val isConnected = model.isAvailable && model.classificationError == null
            val (badgeBg, badgeBorder, badgeInk) = if (spoke.isDark) {
                Triple(
                    if (isConnected) spoke.accentBlueContainer else darkColor.copy(alpha = 0.15f),
                    darkColor.copy(alpha = 0.5f),
                    darkColor,
                )
            } else {
                val style = lightTintedBadgeStyle(darkColor)
                Triple(style.bg, style.border, style.ink)
            }
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = badgeBg,
                border = BorderStroke(1.dp, badgeBorder),
                modifier = Modifier.clickable { showCloudErrorTooltip = true },
            ) {
                Text(
                    text = text,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeInk,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
        }
    } else {
        null
    }

    val effectiveLine2Extra: (@Composable () -> Unit)? = when {
        line2Extra != null && cloudBadgeContent != null -> {
            {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    cloudBadgeContent()
                    line2Extra()
                }
            }
        }

        line2Extra != null -> line2Extra

        else -> cloudBadgeContent
    }

    BindXModelCard(
        name = model.name,
        detail = detailOverride ?: spokeCardDetail(model),
        formatLabel = formatLabel,
        formatIcon = if (model.isCloud || formatLabel.isBlank()) null else painterResource(mapFormatToIcon(formatLabel)),
        outlineColor = effectiveOutlineColor,
        onClick = onClick,
        modifier = modifier,
        selected = isSelected,
        detailColor = detailColor,
        detailFontWeight = detailFontWeight,
        tier = if (platform || model.isCloud) "" else model.tier,
        leading = if (favoriteTags.isEmpty()) {
            null
        } else {
            { FavoriteCardMark(favoriteTags) }
        },
        modality = {
            SpokeModalityBadge(
                badgeTitle,
                badgeColor,
                spokeModalityTags(model),
                activeModality,
                activeModalities,
                callsTools = ToolCallCapability.publish(model.canCallTools, model.format, "", model.isCloud) == true,
            )
        },
        line1Extra = line1Extra,
        line2Note = effectiveLine2Note,
        line2Extra = effectiveLine2Extra,
        below = below,
    )
    if (showCloudErrorTooltip) {
        val title = when {
            isDisconnected -> "Web API Disconnected"
            isChecking -> "Checking Connectivity"
            else -> "Web API Model"
        }
        val infoText = when {
            isDisconnected -> {
                val err = model.classificationError?.takeIf { it.isNotBlank() } ?: "Endpoint server is unreachable or timed out."
                "Failed to communicate with remote endpoint:\n\n$err\n\nPlease check that your server is running and accessible."
            }

            isChecking -> {
                "Connectivity check in progress for ${model.name}. Verifying endpoint reachability and model availability..."
            }

            else -> {
                "This model is hosted remotely on ${model.name} and accessed over Web API."
            }
        }
        AlertDialog(
            onDismissRequest = { showCloudErrorTooltip = false },
            icon = {
                Icon(
                    when {
                        isDisconnected -> Icons.Default.Warning
                        isChecking -> Icons.Default.Info
                        else -> Icons.Default.Info
                    },
                    contentDescription = null,
                    tint = when {
                        isDisconnected -> Color(0xFFFF5252)
                        isChecking -> Color(0xFFFFB74D)
                        else -> Color(0xFF80D8FF)
                    },
                )
            },
            title = { Text(title) },
            text = { Text(infoText) },
            confirmButton = {
                TextButton(onClick = { showCloudErrorTooltip = false }) {
                    Text("OK")
                }
            },
        )
    }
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
    if (model.isCloud) {
        val note = model.note.ifBlank { "☁️ Web API" }
        val ctx = contextSuffix(model)
        return note + ctx
    }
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

private data class LightBadgeStyle(val bg: Color, val border: Color, val ink: Color)

private fun lightTintedBadgeStyle(color: Color): LightBadgeStyle = when (color) {
    Color(0xFFF59E0B), Color(0xFFFFB74D) -> LightBadgeStyle(Color(0xFFFEF3C7), Color(0xFFF59E0B), Color(0xFF92400E))
    Color(0xFF8B5CF6), Color(0xFFB39DDB) -> LightBadgeStyle(Color(0xFFEDE9FE), Color(0xFFA78BFA), Color(0xFF5B21B6))
    Color(0xFF3B82F6), Color(0xFF64B5F6) -> LightBadgeStyle(Color(0xFFDBEAFE), Color(0xFF60A5FA), Color(0xFF1E40AF))
    Color(0xFF10B981), Color(0xFF4DD0A7) -> LightBadgeStyle(Color(0xFFD1FAE5), Color(0xFF34D399), Color(0xFF065F46))
    Color(0xFFEC4899), Color(0xFFF06292) -> LightBadgeStyle(Color(0xFFFCE7F3), Color(0xFFF472B6), Color(0xFF9D174D))
    Color(0xFFF97316), Color(0xFFFF8A65) -> LightBadgeStyle(Color(0xFFFFEDD5), Color(0xFFFB923C), Color(0xFF9A3412))
    Color(0xFF80D8FF), Color(0xFF38BDF8) -> LightBadgeStyle(Color(0xFFE0F2FE), Color(0xFF38BDF8), Color(0xFF075985))
    Color(0xFFFF5252) -> LightBadgeStyle(Color(0xFFFEE2E2), Color(0xFFF87171), Color(0xFF991B1B))
    else -> LightBadgeStyle(Color(0xFFE8EEF5), Color(0xFF94A3B8), Color(0xFF1E293B))
}

private fun vividLightSpokeJewel(color: Color): Color = when (color) {
    Color(0xFFF59E0B) -> Color(0xFFD97706)
    Color(0xFF8B5CF6) -> Color(0xFF7C3AED)
    Color(0xFFEC4899) -> Color(0xFFDB2777)
    Color(0xFF10B981) -> Color(0xFF059669)
    Color(0xFF3B82F6) -> Color(0xFF2563EB)
    Color(0xFFF97316) -> Color(0xFFEA580C)
    else -> Color(0xFF475569)
}

@Composable
private fun SpokeModalityBadge(
    title: String,
    color: Color,
    tags: List<String>,
    activeModality: org.bindx.chat.ui.statuschrome.ParkingModality? = null,
    activeModalities: Set<org.bindx.chat.ui.statuschrome.ParkingModality>? = null,
    callsTools: Boolean = false,
) {
    val spoke = LocalSpokeColors.current
    val multimodal = tags.size > 1
    var showModalityInfo by remember { mutableStateOf(false) }
    val lightStyle = if (!spoke.isDark && !multimodal) lightTintedBadgeStyle(color) else null
    val pillBg = when {
        spoke.isDark -> color.copy(alpha = 0.18f)
        multimodal -> Color(0xFFE8EEF5)
        else -> lightStyle!!.bg
    }
    val pillBorder = when {
        spoke.isDark -> BorderStroke(1.dp, color.copy(alpha = 0.45f))
        multimodal -> BorderStroke(1.dp, Color(0xFF64748B))
        else -> BorderStroke(1.dp, lightStyle!!.border)
    }
    val labelColor = when {
        spoke.isDark -> color
        multimodal -> Color(0xFF0F172A)
        else -> lightStyle!!.ink
    }
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = pillBg,
        border = pillBorder,
        modifier = Modifier.clickable { showModalityInfo = true },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            if (!multimodal) {
                Icon(
                    painter = painterResource(id = resolveSpokeModalityIcon(title)),
                    contentDescription = null,
                    tint = labelColor,
                    modifier = Modifier.size(11.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = title,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = labelColor,
            )
            if (multimodal) {
                // One icon per modality. When activeModality is routed, inactive icons are greyed out.
                Spacer(modifier = Modifier.width(3.dp))
                tags.forEach { tag ->
                    val (t, c) = spokeSingleBadge(tag)
                    val naturalTint = if (spoke.isDark) c else vividLightSpokeJewel(c)
                    val iconColor = resolveSpokeTagIconColor(tag, naturalTint, activeModality, activeModalities)
                    Icon(
                        painter = painterResource(id = resolveSpokeModalityIcon(t)),
                        contentDescription = t,
                        tint = iconColor,
                        modifier = Modifier.padding(horizontal = 1.dp).size(11.dp),
                    )
                }
            }
            if (callsTools) {
                Spacer(modifier = Modifier.width(3.dp))
                ToolCapabilityGlyph(tint = if (!spoke.isDark && !multimodal) labelColor else null)
            }
        }
    }
    if (showModalityInfo) {
        val (mTitle, mDesc) = modalityExplainer(title, tags)
        org.bindx.runtime.common.ui.InfoTooltipDialog(
            title = mTitle,
            infoText = mDesc,
            onDismiss = { showModalityInfo = false },
        )
    }
}

fun modalityExplainer(title: String, tags: List<String>): Pair<String, String> {
    if (tags.size > 1) {
        val labels = tags.map { tag ->
            when (tag.uppercase()) {
                "TEXT_LLM", "TEXT", "LLM" -> "Text generation"
                "VISION", "VIDEO" -> "Vision understanding"
                "STT" -> "Speech-to-text"
                "TTS" -> "Text-to-speech"
                "TEXT_TO_IMAGE", "IMAGE" -> "Image generation"
                else -> tag
            }
        }.distinct().joinToString(", ")
        return "Multimodal Model" to "This model natively supports multiple modalities: $labels. Coupled modalities switch instantaneously with zero weight reload."
    }
    return when (title) {
        "Text Gen" -> "Text Generation (LLM)" to "Generates text responses, conversational reasoning, and summaries using local on-device autoregressive generation."
        "Vision" -> "Vision Model" to "Processes images and video frames to understand scene context, extract text, and answer visual questions."
        "TTS" -> "Speech Output (TTS)" to "Synthesizes natural-sounding speech audio from text tokens in real time."
        "STT" -> "Speech Input (STT)" to "Transcribes spoken voice audio into text on-device for live dictation and voice commands."
        "Img Gen" -> "Image Generation" to "Generates images from descriptive text prompts directly on your device."
        else -> "$title Modality" to "Provides on-device $title processing capabilities."
    }
}

/** Inactive modality icon colour inside a multimodal badge when routed to a specific slot (Sprint 24 Task 3). */
internal val SpokeInactiveModalityColor = Color(0xFF64748B)

internal fun resolveSpokeTagIconColor(
    tag: String,
    naturalColor: Color,
    activeModality: org.bindx.chat.ui.statuschrome.ParkingModality?,
    activeModalities: Set<org.bindx.chat.ui.statuschrome.ParkingModality>? = null,
): Color {
    if (activeModalities != null) {
        val matches = activeModalities.any { spokeTagMatchesParkingModality(tag, it) }
        return if (matches) naturalColor else SpokeInactiveModalityColor
    }
    if (activeModality == null) return naturalColor
    return if (spokeTagMatchesParkingModality(tag, activeModality)) naturalColor else SpokeInactiveModalityColor
}

internal fun spokeTagMatchesParkingModality(
    tag: String,
    modality: org.bindx.chat.ui.statuschrome.ParkingModality,
): Boolean {
    val norm = tag.trim().uppercase()
    return when (modality) {
        org.bindx.chat.ui.statuschrome.ParkingModality.TEXT -> norm in setOf("TEXT_LLM", "TEXT", "LLM")
        org.bindx.chat.ui.statuschrome.ParkingModality.VISION -> norm in setOf("VISION", "VIDEO")
        org.bindx.chat.ui.statuschrome.ParkingModality.STT -> norm == "STT"
        org.bindx.chat.ui.statuschrome.ParkingModality.TTS -> norm == "TTS"
        org.bindx.chat.ui.statuschrome.ParkingModality.IMAGE -> norm in setOf("IMAGE", "IMAGE_GEN", "TEXT_TO_IMAGE")
    }
}

/** White: the multimodal badge colour, never a single modality's colour (Lev, EPIC_MULTIMODAL_UX). */
internal val SpokeMultimodalColor = Color(0xFFF5F5F5)

private val SPOKE_TAG_ORDER = listOf(Modality.TEXT_LLM, Modality.VISION, "VIDEO", Modality.STT, Modality.TTS, Modality.TEXT_TO_IMAGE)

/** Every modality the model serves, in badge order; a bare MULTIMODAL tag means text + vision. */
internal fun spokeModalityTags(model: ModelOption): List<String> {
    val parts = (listOf(model.modality) + model.modalitiesCsv.split(',', ';', '|'))
        .map { it.trim().uppercase() }
        .filter { it.isNotBlank() }
    val expanded = if (parts.isNotEmpty() && parts.all { it == "MULTIMODAL" }) {
        listOf(Modality.TEXT_LLM, Modality.VISION)
    } else {
        parts.filterNot { it == "MULTIMODAL" }
    }
    val raw = expanded
        .map { if (it == "TEXT" || it == "LLM") Modality.TEXT_LLM else it }
        .distinct()
    return raw.sortedBy { SPOKE_TAG_ORDER.indexOf(it).let { i -> if (i < 0) SPOKE_TAG_ORDER.size else i } }
}

internal fun resolveSpokeModalityBadge(model: ModelOption): Pair<String, Color> {
    if (spokeModalityTags(model).size > 1) {
        return "Multimodal" to SpokeMultimodalColor
    }
    return spokeSingleBadge(model.modality)
}

private fun spokeSingleBadge(modality: String): Pair<String, Color> = when (modality.trim().uppercase()) {
    "TEXT_LLM", "TEXT", "LLM" -> "Text Gen" to Color(0xFFF59E0B)
    "VISION" -> "Vision" to Color(0xFF8B5CF6)
    "TEXT_TO_IMAGE" -> "Img Gen" to Color(0xFFEC4899)
    "TTS" -> "TTS" to Color(0xFF10B981)
    "STT" -> "STT" to Color(0xFF3B82F6)
    "VIDEO" -> "Video" to Color(0xFFF97316)
    else -> modality.take(8) to Color(0xFF9E9E9E)
}

internal fun resolveSpokeModalityIcon(title: String): Int = when (title) {
    "Multimodal", "Vision", "Video" -> R.drawable.ic_task_vision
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
