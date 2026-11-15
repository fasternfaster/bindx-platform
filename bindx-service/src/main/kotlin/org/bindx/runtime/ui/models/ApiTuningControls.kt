package org.bindx.runtime.ui.models

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.InfoIconButton
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.ui.components.ModalityChip

/**
 * Collapsible Capabilities & Modality panel for Web API models (AST-05.10.5, Tier 4).
 * - Modality dropdown to override scanned headers/HF classification, displaying detected multi-tier source.
 * - Standard CompactSwitch toggles for Vision, Audio Input, and Reasoning with ModalityChip badges.
 * - Modality-aware filtering: vision/reasoning toggles are hidden for dedicated audio/diffusion endpoints (STT/TTS).
 * - (i) InfoIconButton for clean help dialogs with zero form-field prose clutter.
 */
@Composable
internal fun ApiCapabilitiesSection(
    model: LocalModelEntity,
    selectedModality: String,
    onModalityChange: (String) -> Unit,
    vision: Boolean,
    onVisionChange: (Boolean) -> Unit,
    audio: Boolean,
    onAudioChange: (Boolean) -> Unit,
    reasoning: Boolean,
    onReasoningChange: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var modalityExpanded by remember { mutableStateOf(false) }

    val detectedSourceLabel = when (model.modalitySource) {
        "API_SCHEMA" -> "Tier 1: Upstream API Schema"
        "HF_HUB" -> "Tier 2: Hugging Face Model Hub"
        "KNOWN_REGISTRY" -> "Tier 2: Static Model Registry"
        "USER_OVERRIDE" -> "Tier 4: User Override"
        else -> "Tier 3: Honest Default (Text Only)"
    }
    val detectedModalityName = when (model.modality) {
        Modality.VISION -> "Vision & Image Analysis"
        Modality.STT -> "Speech-to-Text (STT)"
        Modality.TTS -> "Text-to-Speech (TTS)"
        Modality.TEXT_TO_IMAGE -> "Image Generation (Diffusion)"
        else -> "Text Generation (LLM)"
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2836)),
        border = BorderStroke(1.dp, Color(0xFF80D8FF).copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Capabilities & Modality",
                        color = Color(0xFF80D8FF),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    InfoIconButton(
                        title = "Web API Capabilities",
                        infoText = "Configure the routing capability and input modalities for this external model. BindX only advertises enabled capabilities to Spoke apps, preventing unsupported requests from failing upstream.",
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) "Collapse capabilities" else "Expand capabilities",
                    tint = Color(0xFF80D8FF),
                    modifier = Modifier.size(20.dp),
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 4.dp)) {
                    // Modality dropdown with detection info
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ModelModalityField(
                            selectedModality = selectedModality,
                            expanded = modalityExpanded,
                            onExpandedChange = { modalityExpanded = it },
                            onModalitySelected = onModalityChange,
                        )
                        Text(
                            text = "Detected by Model Manager: $detectedModalityName ($detectedSourceLabel)",
                            fontSize = 11.sp,
                            color = Color(0xFF90A4AE),
                        )
                    }

                    // Modality-aware extended capability toggles (vision/reasoning only make sense for Text/Vision endpoints)
                    val isTextOrVision = selectedModality == Modality.TEXT_LLM || selectedModality == Modality.VISION || selectedModality.isBlank()
                    if (isTextOrVision) {
                        HorizontalDivider(color = Color(0xFF334155))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "Extended Inputs & Reasoning",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                            InfoIconButton(
                                title = "Extended Capabilities",
                                infoText = "Turn on optional modalities supported by this model. Toggling Reasoning displays the thinking budget slider in Core Generation.",
                            )
                        }

                        // Vision toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ModalityChip(modality = Modality.VISION, compact = true)
                                Text("Vision / Image Input", fontSize = 13.sp, color = Color.White)
                            }
                            CompactSwitch(checked = vision, onCheckedChange = onVisionChange)
                        }

                        // Audio Input toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ModalityChip(modality = Modality.STT, compact = true)
                                Text("Audio Input", fontSize = 13.sp, color = Color.White)
                            }
                            CompactSwitch(checked = audio, onCheckedChange = onAudioChange)
                        }

                        // Reasoning toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF7E57C2).copy(alpha = 0.2f),
                                    border = BorderStroke(1.dp, Color(0xFFB39DDB)),
                                ) {
                                    Text(
                                        "Thinking",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFD1C4E9),
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                                Text("Reasoning / Thinking", fontSize = 13.sp, color = Color.White)
                            }
                            CompactSwitch(checked = reasoning, onCheckedChange = onReasoningChange)
                        }
                    }
                }
            }
        }
    }
}

internal fun apiModalitiesCsv(vision: Boolean, audio: Boolean): String =
    buildList {
        add("TEXT")
        if (vision) add("IMAGE")
        if (audio) add("AUDIO")
    }.joinToString(",")

/**
 * Hub-owned Web API tuning. The Model Manager only supplies the connection and the model list;
 * everything the user edits in the tuning sheet lives here and is re-applied on every catalog sync.
 */
internal object ApiModelOverrides {
    private const val PREFS = "bindx_api_overrides"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun setCapabilities(
        context: Context,
        modelId: String,
        modality: String,
        vision: Boolean,
        audio: Boolean,
        reasoning: Boolean,
    ) {
        prefs(context).edit()
            .putString("modality_$modelId", modality)
            .putBoolean("vision_$modelId", vision)
            .putBoolean("audio_$modelId", audio)
            .putBoolean("reasoning_$modelId", reasoning)
            .apply()
    }

    fun apply(context: Context, models: List<LocalModelEntity>): List<LocalModelEntity> {
        val p = prefs(context)
        val names = context.getSharedPreferences("bindx_model_display_names", Context.MODE_PRIVATE)
        val disabled = context.getSharedPreferences(
            org.bindx.runtime.storage.SafModelLoader.PREFS_DISABLED_MODELS,
            Context.MODE_PRIVATE,
        )
        return models.map { m ->
            var out = m
            names.getString("name_${m.modelId}", null)?.takeIf { it.isNotBlank() }?.let { out = out.copy(displayName = it) }
            if (disabled.contains(m.modelId)) out = out.copy(isAvailable = !disabled.getBoolean(m.modelId, false))
            val id = m.modelId
            if (p.contains("vision_$id") || p.contains("modality_$id")) {
                val customMod = p.getString("modality_$id", m.modality) ?: m.modality
                val vision = p.getBoolean("vision_$id", false)
                val audio = p.getBoolean("audio_$id", false)
                out = out.copy(
                    modality = customMod,
                    modalitiesCsv = apiModalitiesCsv(vision, audio),
                    supportsReasoning = p.getBoolean("reasoning_$id", false),
                )
            }
            out
        }
    }
}
