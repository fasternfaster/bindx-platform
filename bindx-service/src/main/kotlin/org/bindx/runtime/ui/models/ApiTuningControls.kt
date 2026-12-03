package org.bindx.runtime.ui.models

import android.content.Context
import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.core.AudioMemoryHelper
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.GeneratedImage
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStats
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.common.WebApiModelIds
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.InfoIconButton
import org.bindx.runtime.common.ui.InfoTooltipDialog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.ui.components.ModalityChip

/**
 * Collapsible Capabilities & Modality panel for Web API models (AST-05.10.5, Tier 4).
 * - Modality dropdown to override scanned headers/HF classification, displaying detected multi-tier source.
 * - Standard CompactSwitch toggles for Vision, Audio Input, and Reasoning with ModalityChip badges.
 * - Active on-demand capability probe with '?' (unconfirmed) and 'X' (failed/retry) states.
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
    tts: Boolean = false,
    onTtsChange: ((Boolean) -> Unit)? = null,
    app: BindXApplication? = null,
    canThink: Boolean? = null,
    onCanThinkProbed: ((Boolean?) -> Unit)? = null,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var modalityExpanded by remember { mutableStateOf(false) }

    val initialVisionStatus = remember(model.modelId) {
        ApiModelOverrides.getProbeStatus(context, model.modelId, "VISION")
            ?: if (model.modalitiesCsv.contains("VISION?")) {
                "UNCONFIRMED"
            } else if (model.modalitiesCsv.contains("VISION✗") || model.modalitiesCsv.contains("VISION!")) {
                "FAILED"
            } else if (vision) {
                "CONFIRMED"
            } else {
                "UNCONFIRMED"
            }
    }
    var visionStatus by remember(model.modelId) { mutableStateOf(initialVisionStatus) }
    var probeVisionError by remember(model.modelId) {
        mutableStateOf(ApiModelOverrides.getProbeError(context, model.modelId, "VISION"))
    }
    var isProbingVision by remember { mutableStateOf(false) }

    val initialAudioStatus = remember(model.modelId) {
        ApiModelOverrides.getProbeStatus(context, model.modelId, "STT")
            ?: if (model.modalitiesCsv.contains("STT?") || model.modalitiesCsv.contains("AUDIO?")) {
                "UNCONFIRMED"
            } else if (model.modalitiesCsv.contains("STT✗") || model.modalitiesCsv.contains("AUDIO✗") || model.modalitiesCsv.contains("STT!")) {
                "FAILED"
            } else if (audio) {
                "CONFIRMED"
            } else {
                "UNCONFIRMED"
            }
    }
    var audioStatus by remember(model.modelId) { mutableStateOf(initialAudioStatus) }
    var probeAudioError by remember(model.modelId) {
        mutableStateOf(ApiModelOverrides.getProbeError(context, model.modelId, "STT"))
    }
    var isProbingAudio by remember { mutableStateOf(false) }

    val initialTtsStatus = remember(model.modelId) {
        ApiModelOverrides.getProbeStatus(context, model.modelId, "TTS")
            ?: if (model.modalitiesCsv.contains("TTS?")) {
                "UNCONFIRMED"
            } else if (model.modalitiesCsv.contains("TTS✗") || model.modalitiesCsv.contains("TTS!")) {
                "FAILED"
            } else if (tts) {
                "CONFIRMED"
            } else {
                "UNCONFIRMED"
            }
    }
    var ttsStatus by remember(model.modelId) { mutableStateOf(initialTtsStatus) }
    var probeTtsError by remember(model.modelId) {
        mutableStateOf(ApiModelOverrides.getProbeError(context, model.modelId, "TTS"))
    }
    var isProbingTts by remember { mutableStateOf(false) }

    var isProbingProps by remember(model.modelId) { mutableStateOf(false) }
    var probePropsError by remember(model.modelId) { mutableStateOf<String?>(null) }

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

                    // Extended modalities & capabilities (vision/audio/tts/reasoning for LLMs and Multimodal endpoints)
                    val isDiffusion = selectedModality == Modality.TEXT_TO_IMAGE || selectedModality == Modality.IMAGE_EDIT
                    if (!isDiffusion) {
                        HorizontalDivider(color = Color(0xFF334155))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "Extended Modalities & Capabilities",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                            InfoIconButton(
                                title = "Extended Capabilities",
                                infoText = "Turn on optional modalities supported by this model. For unconfirmed modalities (marked with ?), probe the endpoint to verify companion weights (e.g. mmproj or audio encoder) are loaded.",
                            )
                        }

                        var showVisionExplainer by remember { mutableStateOf(false) }
                        var showAudioExplainer by remember { mutableStateOf(false) }
                        var showTtsExplainer by remember { mutableStateOf(false) }

                        if (showVisionExplainer) {
                            InfoTooltipDialog(
                                title = if (visionStatus == "FAILED") "Vision Capability Failed" else "Unconfirmed Vision Capability",
                                infoText = if (visionStatus == "FAILED") {
                                    "A capability probe was sent to the model server with an image payload, but the server failed or refused the request:\n\n${probeVisionError ?: "Server returned error or does not support vision input."}\n\nIf you add an mmproj file to the server at a later point, you can tap Re-probe to test again."
                                } else {
                                    "Remote Hugging Face model metadata indicates that this model architecture may support vision input, but the server provider has not confirmed whether companion multimodal projector weights (such as an mmproj file) are loaded.\n\nTap 'Probe' to send a 1x1 test image probe to verify if the server can process vision requests."
                                },
                                onDismiss = { showVisionExplainer = false },
                            )
                        }

                        if (showAudioExplainer) {
                            InfoTooltipDialog(
                                title = if (audioStatus == "FAILED") "Audio Input (STT) Failed" else "Unconfirmed Audio Input (STT)",
                                infoText = if (audioStatus == "FAILED") {
                                    "Audio capability probe failed on the model server:\n\n${probeAudioError ?: "Server returned error or does not support audio input."}\n\nIf you add an audio projector or whisper encoder to the server at a later point, you can tap Re-probe to test again."
                                } else {
                                    "Remote model metadata indicates speech-to-text input may be supported, but the server provider has not confirmed whether companion audio projector weights are loaded.\n\nTap 'Probe' to send a short audio clip to verify if the server can process speech."
                                },
                                onDismiss = { showAudioExplainer = false },
                            )
                        }

                        if (showTtsExplainer) {
                            InfoTooltipDialog(
                                title = if (ttsStatus == "FAILED") "TTS Capability Failed" else "Unconfirmed TTS Capability",
                                infoText = if (ttsStatus == "FAILED") {
                                    "Audio speech generation probe failed on the model server:\n\n${probeTtsError ?: "Server returned error or does not support TTS output."}\n\nTap Re-probe to test again."
                                } else {
                                    "Remote model metadata indicates text-to-speech output may be supported, but the server provider has not confirmed whether companion audio generation weights or endpoints are loaded.\n\nTap 'Probe' to send a test text prompt to verify if the server can synthesize audio."
                                },
                                onDismiss = { showTtsExplainer = false },
                            )
                        }

                        // Vision toggle with probe button
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ModalityChip(modality = Modality.VISION, compact = true)
                                    when (visionStatus) {
                                        "UNCONFIRMED" -> {
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = Color(0xFFFFD54F).copy(alpha = 0.2f),
                                                border = BorderStroke(1.dp, Color(0xFFFFD54F)),
                                                modifier = Modifier.clickable { showVisionExplainer = true },
                                            ) {
                                                Text(
                                                    "?",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color(0xFFFFD54F),
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }

                                        "FAILED" -> {
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = Color(0xFFEF5350).copy(alpha = 0.2f),
                                                border = BorderStroke(1.dp, Color(0xFFEF5350)),
                                                modifier = Modifier.clickable { showVisionExplainer = true },
                                            ) {
                                                Text(
                                                    "✗ Failed",
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color(0xFFEF5350),
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                )
                                            }
                                        }

                                        else -> {}
                                    }
                                }

                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (app != null) {
                                        OutlinedButton(
                                            onClick = {
                                                coroutineScope.launch {
                                                    isProbingVision = true
                                                    probeVisionError = null
                                                    val (ok, err) = probeVisionEndpoint(context, app, model)
                                                    isProbingVision = false
                                                    if (ok) {
                                                        onVisionChange(true)
                                                        visionStatus = "CONFIRMED"
                                                        probeVisionError = null
                                                    } else {
                                                        visionStatus = "FAILED"
                                                        probeVisionError = err
                                                    }
                                                }
                                            },
                                            enabled = !isProbingVision,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.height(26.dp),
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                contentColor = if (visionStatus == "FAILED") Color(0xFFEF5350) else Color(0xFF80D8FF),
                                            ),
                                            border = BorderStroke(1.dp, if (visionStatus == "FAILED") Color(0xFFEF5350) else Color(0xFF80D8FF).copy(alpha = 0.5f)),
                                            shape = RoundedCornerShape(6.dp),
                                        ) {
                                            if (isProbingVision) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(10.dp),
                                                    strokeWidth = 1.5.dp,
                                                    color = Color(0xFF80D8FF),
                                                )
                                            } else {
                                                Text(
                                                    if (visionStatus == "FAILED" || visionStatus == "CONFIRMED") "Re-probe" else "Probe",
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                    }
                                    CompactSwitch(
                                        checked = vision,
                                        onCheckedChange = onVisionChange,
                                    )
                                }
                            }
                            if (probeVisionError != null) {
                                Text(
                                    text = "Probe error: $probeVisionError",
                                    fontSize = 10.sp,
                                    color = Color(0xFFEF5350),
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                        }

                        // Audio Input (STT) toggle with probe button
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ModalityChip(modality = Modality.STT, compact = true)
                                    when (audioStatus) {
                                        "UNCONFIRMED" -> {
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = Color(0xFFFFD54F).copy(alpha = 0.2f),
                                                border = BorderStroke(1.dp, Color(0xFFFFD54F)),
                                                modifier = Modifier.clickable { showAudioExplainer = true },
                                            ) {
                                                Text(
                                                    "?",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color(0xFFFFD54F),
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }

                                        "FAILED" -> {
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = Color(0xFFEF5350).copy(alpha = 0.2f),
                                                border = BorderStroke(1.dp, Color(0xFFEF5350)),
                                                modifier = Modifier.clickable { showAudioExplainer = true },
                                            ) {
                                                Text(
                                                    "✗ Failed",
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color(0xFFEF5350),
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                )
                                            }
                                        }

                                        else -> {}
                                    }
                                }

                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (app != null) {
                                        OutlinedButton(
                                            onClick = {
                                                coroutineScope.launch {
                                                    isProbingAudio = true
                                                    probeAudioError = null
                                                    val (ok, err) = probeAudioEndpoint(context, app, model)
                                                    isProbingAudio = false
                                                    if (ok) {
                                                        onAudioChange(true)
                                                        audioStatus = "CONFIRMED"
                                                        probeAudioError = null
                                                    } else {
                                                        audioStatus = "FAILED"
                                                        probeAudioError = err
                                                    }
                                                }
                                            },
                                            enabled = !isProbingAudio,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.height(26.dp),
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                contentColor = if (audioStatus == "FAILED") Color(0xFFEF5350) else Color(0xFF80D8FF),
                                            ),
                                            border = BorderStroke(1.dp, if (audioStatus == "FAILED") Color(0xFFEF5350) else Color(0xFF80D8FF).copy(alpha = 0.5f)),
                                            shape = RoundedCornerShape(6.dp),
                                        ) {
                                            if (isProbingAudio) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(10.dp),
                                                    strokeWidth = 1.5.dp,
                                                    color = Color(0xFF80D8FF),
                                                )
                                            } else {
                                                Text(
                                                    if (audioStatus == "FAILED" || audioStatus == "CONFIRMED") "Re-probe" else "Probe",
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                    }
                                    CompactSwitch(checked = audio, onCheckedChange = onAudioChange)
                                }
                            }
                            if (probeAudioError != null) {
                                Text(
                                    text = "Probe error: $probeAudioError",
                                    fontSize = 10.sp,
                                    color = Color(0xFFEF5350),
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                        }

                        // Speech Output (TTS) toggle with probe button
                        if (onTtsChange != null) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        ModalityChip(modality = Modality.TTS, compact = true)
                                        when (ttsStatus) {
                                            "UNCONFIRMED" -> {
                                                Surface(
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = Color(0xFFFFD54F).copy(alpha = 0.2f),
                                                    border = BorderStroke(1.dp, Color(0xFFFFD54F)),
                                                    modifier = Modifier.clickable { showTtsExplainer = true },
                                                ) {
                                                    Text(
                                                        "?",
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = Color(0xFFFFD54F),
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }

                                            "FAILED" -> {
                                                Surface(
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = Color(0xFFEF5350).copy(alpha = 0.2f),
                                                    border = BorderStroke(1.dp, Color(0xFFEF5350)),
                                                    modifier = Modifier.clickable { showTtsExplainer = true },
                                                ) {
                                                    Text(
                                                        "✗ Failed",
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = Color(0xFFEF5350),
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }

                                            else -> {}
                                        }
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (app != null) {
                                            OutlinedButton(
                                                onClick = {
                                                    coroutineScope.launch {
                                                        isProbingTts = true
                                                        probeTtsError = null
                                                        val (ok, err) = probeTtsEndpoint(context, app, model)
                                                        isProbingTts = false
                                                        if (ok) {
                                                            onTtsChange(true)
                                                            ttsStatus = "CONFIRMED"
                                                            probeTtsError = null
                                                        } else {
                                                            ttsStatus = "FAILED"
                                                            probeTtsError = err
                                                        }
                                                    }
                                                },
                                                enabled = !isProbingTts,
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                modifier = Modifier.height(26.dp),
                                                colors = ButtonDefaults.outlinedButtonColors(
                                                    contentColor = if (ttsStatus == "FAILED") Color(0xFFEF5350) else Color(0xFF80D8FF),
                                                ),
                                                border = BorderStroke(1.dp, if (ttsStatus == "FAILED") Color(0xFFEF5350) else Color(0xFF80D8FF).copy(alpha = 0.5f)),
                                                shape = RoundedCornerShape(6.dp),
                                            ) {
                                                if (isProbingTts) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(10.dp),
                                                        strokeWidth = 1.5.dp,
                                                        color = Color(0xFF80D8FF),
                                                    )
                                                } else {
                                                    Text(
                                                        if (ttsStatus == "FAILED" || ttsStatus == "CONFIRMED") "Re-probe" else "Probe",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                    )
                                                }
                                            }
                                        }
                                        CompactSwitch(checked = tts, onCheckedChange = onTtsChange)
                                    }
                                }
                                if (probeTtsError != null) {
                                    Text(
                                        text = "Probe error: $probeTtsError",
                                        fontSize = 10.sp,
                                        color = Color(0xFFEF5350),
                                        modifier = Modifier.padding(start = 4.dp),
                                    )
                                }
                            }
                        }

                        if (
                            model.apiProtocol.equals("OPENAI_CHAT", ignoreCase = true) ||
                            model.apiProtocol.equals("OPENAI_RESPONSES", ignoreCase = true)
                        ) {
                            val propsStatusText = when (canThink) {
                                true -> "Thinking supported"
                                false -> "No thinking"
                                null -> "Not probed"
                            }
                            val propsStatusColor = when (canThink) {
                                true -> Color(0xFF81C784)
                                false -> Color(0xFF94A3B8)
                                null -> Color(0xFFFFB74D)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Server Props (Thinking)", color = Color.White, fontSize = 12.sp)
                                    Text(propsStatusText, color = propsStatusColor, fontSize = 11.sp)
                                }
                                OutlinedButton(
                                    onClick = {
                                        if (isProbingProps || app == null) return@OutlinedButton
                                        isProbingProps = true
                                        probePropsError = null
                                        coroutineScope.launch {
                                            val (ok, err) = probePropsEndpoint(app, model)
                                            if (ok) {
                                                app.invalidateModelIndex()
                                                val updated = app.syncIndexedModels(force = true)
                                                    .firstOrNull { it.modelId == model.modelId }
                                                onCanThinkProbed?.invoke(updated?.canThink)
                                                probePropsError = null
                                            } else {
                                                probePropsError = err
                                            }
                                            isProbingProps = false
                                        }
                                    },
                                    enabled = !isProbingProps && app != null,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(28.dp),
                                    border = BorderStroke(1.dp, Color(0xFF80D8FF).copy(alpha = 0.5f)),
                                ) {
                                    if (isProbingProps) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(12.dp),
                                            color = Color(0xFF80D8FF),
                                            strokeWidth = 1.5.dp,
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                    }
                                    Text(
                                        if (canThink != null) "Re-probe" else "Probe",
                                        fontSize = 11.sp,
                                        color = Color(0xFF80D8FF),
                                    )
                                }
                            }
                            if (probePropsError != null) {
                                Text(
                                    text = "Probe error: $probePropsError",
                                    fontSize = 10.sp,
                                    color = Color(0xFFEF5350),
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

suspend fun probePropsEndpoint(
    app: BindXApplication?,
    model: LocalModelEntity,
): Pair<Boolean, String?> = withContext(Dispatchers.IO) {
    if (app == null) return@withContext false to "Application unavailable"
    try {
        val result = CompletableDeferred<Pair<Boolean, String?>>()
        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: InferenceStats?) {
                val reason = stats?.finishReason.orEmpty()
                if (reason == "PROPS_NO_TEMPLATE") {
                    result.complete(false to "Server returned no chat_template")
                } else {
                    result.complete(true to null)
                }
            }
            override fun onError(code: Int, message: String?) {
                result.complete(false to (message ?: "Error $code"))
            }
            override fun onStatusUpdate(status: Int, detail: String?, elapsed: Long) {}
            override fun onPrefill(promptTokens: Int, elapsed: Long) {}
            override fun onConsentRequired(consentIntent: android.content.Intent?) {}
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onDiffusionProgress(progress: DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: DiffusionPreview?) {}
            override fun onImageGenerated(image: GeneratedImage?) {}
            override fun onContextTokens(count: Int) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val pfd = app.cloudGatewayBridge.loadModel(
            requestId = "probe-props-" + UUID.randomUUID().toString(),
            modelId = model.modelId,
            modality = "PROPS_PROBE",
            voice = null,
            callback = callback,
        )
        runCatching { pfd?.close() }
        if (pfd == null) {
            return@withContext false to "Cloud gateway service unavailable"
        }

        withTimeoutOrNull(65_000L) { result.await() }
            ?: (false to "Props probe timed out after 65s")
    } catch (e: Exception) {
        false to (e.message ?: "Props probe error")
    }
}

suspend fun probeVisionEndpoint(
    context: Context,
    app: BindXApplication,
    model: LocalModelEntity,
): Pair<Boolean, String?> = withContext(Dispatchers.IO) {
    try {
        val pngBytes = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        )
        val frameInput = FrameMemoryHelper.FrameInput(
            bytes = pngBytes,
            width = 1,
            height = 1,
            format = FrameMemoryHelper.FORMAT_PNG,
        )
        val baseReq = InferenceRequest(
            requestId = "probe-vision-" + UUID.randomUUID().toString(),
            prompt = "What color is this? Answer in one word.",
            preferredModelId = model.modelId,
            modality = Modality.TEXT_LLM,
        )
        val req = FrameMemoryHelper.attachFrames(baseReq, listOf(frameInput))

        var succeeded = false
        var errorMsg: String? = null
        val latch = CountDownLatch(1)

        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: InferenceStats?) {
                succeeded = true
                latch.countDown()
            }
            override fun onError(code: Int, message: String?) {
                errorMsg = message ?: "Error $code"
                succeeded = false
                latch.countDown()
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {
                latch.countDown()
            }
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: DiffusionPreview?) {}
            override fun onImageGenerated(image: GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val pfd = app.cloudGatewayBridge.streamInference(req, callback)
        if (pfd == null) {
            return@withContext Pair(false, "Could not connect to Cloud Gateway Service")
        }

        val readerThread = Thread {
            try {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    val buf = ByteArray(1024)
                    while (input.read(buf) != -1) {
                        // Drain pipe
                    }
                }
            } catch (_: Exception) {}
        }
        readerThread.start()

        val completed = latch.await(45, TimeUnit.SECONDS)
        try {
            pfd.close()
        } catch (_: Exception) {}

        if (!completed) {
            return@withContext Pair(false, "Probe request timed out after 45s")
        }

        if (succeeded && errorMsg == null) {
            ApiModelOverrides.setProbeStatus(context, model.modelId, "VISION", "CONFIRMED")
            Pair(true, null)
        } else {
            val err = errorMsg ?: "Server refused image input"
            ApiModelOverrides.setProbeStatus(context, model.modelId, "VISION", "FAILED", err)
            Pair(false, err)
        }
    } catch (e: Exception) {
        val err = e.message ?: "Probe error"
        ApiModelOverrides.setProbeStatus(context, model.modelId, "VISION", "FAILED", err)
        Pair(false, err)
    }
}

suspend fun probeAudioEndpoint(
    context: Context,
    app: BindXApplication,
    model: LocalModelEntity,
): Pair<Boolean, String?> = withContext(Dispatchers.IO) {
    var req: InferenceRequest? = null
    try {
        val sampleRate = 16000
        val numSamples = 16000
        val samples = FloatArray(numSamples) { i ->
            (0.5 * Math.sin(2.0 * Math.PI * 440.0 * i / sampleRate)).toFloat()
        }
        val audioInput = AudioMemoryHelper.AudioInput(
            samples = samples,
            sampleRate = sampleRate,
            channels = 1,
        )
        val baseReq = InferenceRequest(
            requestId = "probe-stt-" + UUID.randomUUID().toString(),
            prompt = "Transcribe the audio in one word.",
            preferredModelId = model.modelId,
            modality = Modality.TEXT_LLM,
        )
        req = AudioMemoryHelper.attachAudio(baseReq, listOf(audioInput))

        var succeeded = false
        var errorMsg: String? = null
        val latch = CountDownLatch(1)

        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: InferenceStats?) {
                succeeded = true
                latch.countDown()
            }
            override fun onError(code: Int, message: String?) {
                errorMsg = message ?: "Error $code"
                succeeded = false
                latch.countDown()
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {
                latch.countDown()
            }
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: DiffusionPreview?) {}
            override fun onImageGenerated(image: GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val pfd = app.cloudGatewayBridge.streamInference(req, callback)
        if (pfd == null) {
            return@withContext Pair(false, "Could not connect to Cloud Gateway Service")
        }

        val readerThread = Thread {
            try {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    val buf = ByteArray(1024)
                    while (input.read(buf) != -1) {
                        // Drain pipe
                    }
                }
            } catch (_: Exception) {}
        }
        readerThread.start()

        val completed = latch.await(45, TimeUnit.SECONDS)
        try {
            pfd.close()
        } catch (_: Exception) {}

        if (!completed) {
            return@withContext Pair(false, "Probe request timed out after 45s")
        }

        if (succeeded && errorMsg == null) {
            ApiModelOverrides.setProbeStatus(context, model.modelId, "STT", "CONFIRMED")
            Pair(true, null)
        } else {
            val err = errorMsg ?: "Server refused audio input"
            ApiModelOverrides.setProbeStatus(context, model.modelId, "STT", "FAILED", err)
            Pair(false, err)
        }
    } catch (e: Exception) {
        val err = e.message ?: "Probe error"
        ApiModelOverrides.setProbeStatus(context, model.modelId, "STT", "FAILED", err)
        Pair(false, err)
    } finally {
        req?.audioMemories?.forEach { runCatching { it.close() } }
    }
}

suspend fun probeTtsEndpoint(
    context: Context,
    app: BindXApplication,
    model: LocalModelEntity,
): Pair<Boolean, String?> = withContext(Dispatchers.IO) {
    try {
        val req = InferenceRequest(
            requestId = "probe-tts-" + UUID.randomUUID().toString(),
            prompt = "Hello",
            preferredModelId = model.modelId,
            modality = Modality.TTS,
        )

        var succeeded = false
        var errorMsg: String? = null
        val latch = CountDownLatch(1)

        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String?) {}
            override fun onComplete(stats: InferenceStats?) {
                succeeded = true
                latch.countDown()
            }
            override fun onError(code: Int, message: String?) {
                errorMsg = message ?: "Error $code"
                succeeded = false
                latch.countDown()
            }
            override fun onConsentRequired(consentIntent: android.content.Intent?) {
                latch.countDown()
            }
            override fun onParamsAcknowledged(ack: InferenceAck?) {}
            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
            override fun onDiffusionProgress(progress: DiffusionProgress?) {}
            override fun onDiffusionPreview(preview: DiffusionPreview?) {}
            override fun onImageGenerated(image: GeneratedImage?) {}
            override fun onContextTokens(contextTokens: Int) {}
            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
        }

        val pfd = app.cloudGatewayBridge.streamInference(req, callback)
        if (pfd == null) {
            return@withContext Pair(false, "Could not connect to Cloud Gateway Service")
        }

        val readerThread = Thread {
            try {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    val buf = ByteArray(1024)
                    while (input.read(buf) != -1) {
                        // Drain pipe
                    }
                }
            } catch (_: Exception) {}
        }
        readerThread.start()

        val completed = latch.await(45, TimeUnit.SECONDS)
        try {
            pfd.close()
        } catch (_: Exception) {}

        if (!completed) {
            return@withContext Pair(false, "Probe request timed out after 45s")
        }

        if (succeeded && errorMsg == null) {
            ApiModelOverrides.setProbeStatus(context, model.modelId, "TTS", "CONFIRMED")
            Pair(true, null)
        } else {
            val err = errorMsg ?: "Server refused TTS output"
            ApiModelOverrides.setProbeStatus(context, model.modelId, "TTS", "FAILED", err)
            Pair(false, err)
        }
    } catch (e: Exception) {
        val err = e.message ?: "Probe error"
        ApiModelOverrides.setProbeStatus(context, model.modelId, "TTS", "FAILED", err)
        Pair(false, err)
    }
}

internal fun apiModalitiesCsv(
    vision: Boolean,
    audio: Boolean,
    visionStatus: String = "CONFIRMED",
    audioStatus: String = "CONFIRMED",
    tts: Boolean = false,
    ttsStatus: String = "CONFIRMED",
): String = buildList {
    add("TEXT")
    if (vision) {
        val suffix = when (visionStatus) {
            "UNCONFIRMED" -> "?"
            "FAILED" -> "✗"
            else -> ""
        }
        add("VISION$suffix")
    }
    if (audio) {
        val suffix = when (audioStatus) {
            "UNCONFIRMED" -> "?"
            "FAILED" -> "✗"
            else -> ""
        }
        add("STT$suffix")
    }
    if (tts) {
        val suffix = when (ttsStatus) {
            "UNCONFIRMED" -> "?"
            "FAILED" -> "✗"
            else -> ""
        }
        add("TTS$suffix")
    }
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
        tts: Boolean = false,
    ) {
        prefs(context).edit()
            .putString("modality_$modelId", modality)
            .putBoolean("vision_$modelId", vision)
            .putBoolean("audio_$modelId", audio)
            .putBoolean("tts_$modelId", tts)
            .remove("reasoning_$modelId")
            .apply()
    }

    fun setProbeStatus(
        context: Context,
        modelId: String,
        modality: String,
        status: String,
        errorReason: String? = null,
    ) {
        prefs(context).edit()
            .putString("probe_${modality}_$modelId", status)
            .apply {
                if (errorReason != null) {
                    putString("probe_err_${modality}_$modelId", errorReason)
                } else {
                    remove("probe_err_${modality}_$modelId")
                }
            }
            .apply()
    }

    fun getProbeStatus(
        context: Context,
        modelId: String,
        modality: String,
    ): String? = prefs(context).getString("probe_${modality}_$modelId", null)

    fun getProbeError(
        context: Context,
        modelId: String,
        modality: String,
    ): String? = prefs(context).getString("probe_err_${modality}_$modelId", null)

    /** Catalog id first, then the provider model name, so settings saved under the old id still apply. */
    private fun preferenceIds(model: LocalModelEntity): List<String> {
        val catalog = WebApiModelIds.catalogId(model.fileUriString, model.modelId)
        val remoteSource = if (WebApiModelIds.isWebApiUri(model.fileUriString)) model.fileUriString else model.modelId
        val remote = WebApiModelIds.providerModelId(remoteSource)
        return if (remote.isBlank() || remote == catalog) listOf(catalog) else listOf(catalog, remote)
    }

    private fun storedId(prefs: SharedPreferences, ids: List<String>, prefixes: List<String>): String? =
        ids.firstOrNull { candidate -> prefixes.any { prefs.contains("$it$candidate") } }

    fun apply(context: Context, models: List<LocalModelEntity>): List<LocalModelEntity> {
        val p = prefs(context)
        val names = context.getSharedPreferences("bindx_model_display_names", Context.MODE_PRIVATE)
        val disabled = context.getSharedPreferences(
            org.bindx.runtime.storage.SafModelLoader.PREFS_DISABLED_MODELS,
            Context.MODE_PRIVATE,
        )
        return models.map { m ->
            var out = m
            val ids = preferenceIds(m)
            storedId(names, ids, listOf("name_"))?.let { id ->
                names.getString("name_$id", null)?.takeIf { it.isNotBlank() }?.let { out = out.copy(displayName = it) }
            }
            storedId(disabled, ids, listOf(""))?.let { id ->
                out = out.copy(isAvailable = !disabled.getBoolean(id, false))
            }
            val id = storedId(p, ids, listOf("vision_", "modality_", "tts_", "probe_VISION_", "probe_STT_", "probe_TTS_"))
                ?: ids.first()
            val vStatus = getProbeStatus(context, id, "VISION")
            val aStatus = getProbeStatus(context, id, "STT")
            val tStatus = getProbeStatus(context, id, "TTS")

            if (p.contains("vision_$id") || p.contains("modality_$id") || p.contains("tts_$id")) {
                val customMod = p.getString("modality_$id", m.modality) ?: m.modality
                val vision = p.getBoolean("vision_$id", false)
                val audio = p.getBoolean("audio_$id", false)
                val tts = p.getBoolean("tts_$id", false)
                val effVStatus = vStatus ?: if (vision) {
                    if (m.modalitiesCsv.contains("VISION?") || m.modalitiesCsv.contains("IMAGE?")) "UNCONFIRMED" else "CONFIRMED"
                } else {
                    "UNCONFIRMED"
                }
                val effAStatus = aStatus ?: if (audio) {
                    if (m.modalitiesCsv.contains("STT?") || m.modalitiesCsv.contains("AUDIO?")) "UNCONFIRMED" else "CONFIRMED"
                } else {
                    "UNCONFIRMED"
                }
                val effTStatus = tStatus ?: if (tts) {
                    if (m.modalitiesCsv.contains("TTS?")) "UNCONFIRMED" else "CONFIRMED"
                } else {
                    "UNCONFIRMED"
                }
                out = out.copy(
                    modality = customMod,
                    modalitiesCsv = apiModalitiesCsv(vision, audio, effVStatus, effAStatus, tts, effTStatus),
                )
            } else if (m.isCloud) {
                // If no user override yet, apply saved probe status to scanned modalitiesCsv
                if (vStatus != null || aStatus != null || tStatus != null) {
                    val tokens = m.modalitiesCsv.split(',', ';', '|').map { it.trim() }.filter { it.isNotBlank() }.toMutableList()
                    if (vStatus != null) {
                        tokens.removeAll { it.startsWith("VISION", ignoreCase = true) || it.startsWith("IMAGE", ignoreCase = true) }
                        if (vStatus == "CONFIRMED") {
                            tokens.add("VISION")
                        } else if (vStatus == "FAILED") {
                            tokens.add("VISION✗")
                        } else {
                            tokens.add("VISION?")
                        }
                    }
                    if (aStatus != null) {
                        tokens.removeAll { it.startsWith("STT", ignoreCase = true) || it.startsWith("AUDIO", ignoreCase = true) }
                        if (aStatus == "CONFIRMED") {
                            tokens.add("STT")
                        } else if (aStatus == "FAILED") {
                            tokens.add("STT✗")
                        } else {
                            tokens.add("STT?")
                        }
                    }
                    if (tStatus != null) {
                        tokens.removeAll { it.startsWith("TTS", ignoreCase = true) }
                        if (tStatus == "CONFIRMED") {
                            tokens.add("TTS")
                        } else if (tStatus == "FAILED") {
                            tokens.add("TTS✗")
                        } else {
                            tokens.add("TTS?")
                        }
                    }
                    out = out.copy(modalitiesCsv = tokens.joinToString(","))
                }
            }
            out
        }
    }
}
