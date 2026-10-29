package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.R
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.ModalityFilterBar
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.ModelListKeys
import org.bindx.runtime.common.ui.TtsOptionsDialog
import org.bindx.runtime.common.ui.availableModalityFilters
import org.bindx.runtime.common.ui.filterAndSortModels
import org.bindx.runtime.common.ui.rememberModalityListState

data class ModelOption(
    val id: String,
    val name: String,
    val modality: String,
    val tier: String,
    val sizeText: String,
    val isCurrent: Boolean = false,
    val isCloud: Boolean = false,
    val note: String = "100% On-Device • Private & Offline",
    val sizeBytes: Long = 0L,
    val contextWindow: Int = 0,
    val format: String = "",
    val modalitiesCsv: String = "",
    val maxImageEdge: Int = 1024,
    /** For STT: streaming | batch | empty (platform). */
    val sttMode: String = "",
    val voices: List<String> = emptyList(),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSelectorSheet(
    currentModelName: String,
    availableModels: List<ModelOption>,
    supportedModalities: List<String>,
    selectedSttModelId: String? = null,
    selectedImageGenModelId: String? = null,
    currentVoiceId: String? = null,
    hasLocalTts: Boolean = false,
    hasLocalStt: Boolean = false,
    /** Hub has Whisper (or other STT) installed — drives wishlist/list visibility. */
    hubHasSttCapability: Boolean = false,
    isHubInstalled: Boolean = true,
    onSelectTextModel: (ModelOption) -> Unit = {},
    onSelectSttModel: (ModelOption) -> Unit = {},
    onSelectImageGenModel: (ModelOption) -> Unit = {},
    onSelectModel: (ModelOption) -> Unit = onSelectTextModel,
    onSelectVoice: (String) -> Unit = {},
    onRequestAddModality: (String) -> Unit,
    onInstallHub: () -> Unit = {},
    onOpenBindX: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val allInOne = availableModels.filter { ConversationEngine.isAllInOne(it) }
    val textOnly = availableModels.filter { ConversationEngine.isTextOnly(it) }
    val imageModels = availableModels.filter {
        it.modality == Modality.TEXT_TO_IMAGE ||
            it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains(Modality.TEXT_TO_IMAGE)
    }
    val ttsModels = availableModels.filter { it.modality == Modality.TTS }
    val sttModels = availableModels.filter { it.modality == Modality.STT }
    val hubHasStt = hubHasSttCapability || sttModels.isNotEmpty()
    var tuningVoice by remember { mutableStateOf<ModelOption?>(null) }
    // EPIC_MULTIMODAL_UX: modality filter / sort narrows each section; empty-state warnings use the full lists.
    val filterState = rememberModalityListState()
    val optionKeys = { m: ModelOption -> ModelListKeys(ModalityTags.of(m.modality, m.modalitiesCsv), m.name, m.sizeBytes) }
    val availableFilters = availableModalityFilters(availableModels.map { optionKeys(it).tags })
    val activeFilter = filterState.filterIn(availableFilters)
    fun List<ModelOption>.shown(): List<ModelOption> = filterAndSortModels(this, activeFilter, filterState.sort, optionKeys)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "BindX Models & Modalities",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.Gray)
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Select active neural models for each modality. App features degrade gracefully when models are missing.",
                fontSize = 13.sp,
                color = Color(0xFF9E9E9E),
            )

            Spacer(modifier = Modifier.height(10.dp))
            if (isHubInstalled) {
                ModalityFilterBar(state = filterState, available = availableFilters, modelCount = availableModels.size)
                Spacer(modifier = Modifier.height(6.dp))
            }

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (!isHubInstalled) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF261D1D),
                            border = BorderStroke(1.dp, Color(0xFFE53935).copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFF5252), modifier = Modifier.size(32.dp))
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("BindX Daemon Not Installed", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    "Spoke Chat connects to the BindX engine for private on-device AI. Please install BindX.",
                                    fontSize = 12.sp,
                                    color = Color(0xFFB0BEC5),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    onClick = onInstallHub,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)),
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Install BindX", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                } else if (availableModels.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF26231D),
                            border = BorderStroke(1.dp, Color(0xFFFFA000).copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(Icons.Default.Storage, contentDescription = null, tint = Color(0xFFFFB74D), modifier = Modifier.size(32.dp))
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("No Models Installed", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    "BindX is running, but no local models were found in device storage. Open BindX to configure model storage or import local models.",
                                    fontSize = 12.sp,
                                    color = Color(0xFFB0BEC5),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    onClick = onOpenBindX,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFA000)),
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.Black)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Open BindX", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color.Black)
                                }
                            }
                        }
                    }
                } else {
                    // ── 1. All-in-one engines (text and vision) ──
                    item {
                        Text("ALL-IN-ONE", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    if (allInOne.isEmpty() && textOnly.isEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF262016),
                                border = BorderStroke(1.dp, Color(0xFFFFA000).copy(alpha = 0.5f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFFB74D), modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("No Language Model Installed", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color.White)
                                        Text("Chat reasoning is unavailable. Install a text LLM in BindX.", fontSize = 11.sp, color = Color(0xFFFFCC80))
                                    }
                                    OutlinedButton(
                                        onClick = { onRequestAddModality(Modality.TEXT_LLM) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text("+ Wishlist", fontSize = 10.sp, color = Color(0xFF64B5F6))
                                    }
                                }
                            }
                        }
                    } else {
                        items(allInOne.shown()) { model ->
                            val isSelected = model.isCurrent || model.name == currentModelName || model.id == currentModelName
                            SpokeModelCard(
                                model = model,
                                isSelected = isSelected,
                                onClick = {
                                    onSelectTextModel(model)
                                    onSelectModel(model)
                                },
                            )
                        }
                    }

                    // ── 2. Text-only engines ──
                    item {
                        Spacer(modifier = Modifier.height(14.dp))
                        Text("TEXT", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    items(textOnly.shown()) { model ->
                        val isSelected = model.isCurrent || model.name == currentModelName || model.id == currentModelName
                        SpokeModelCard(
                            model = model,
                            isSelected = isSelected,
                            onClick = {
                                onSelectTextModel(model)
                                onSelectModel(model)
                            },
                        )
                    }

                    // ── 3. Tools: speech, listen, image generation ──
                    item {
                        Spacer(modifier = Modifier.height(14.dp))
                        Text("TOOLS", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("VOICE & SPEECH SYNTHESIS (TTS)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                            if (ttsModels.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF1B3828),
                                ) {
                                    Text(
                                        text = "100% ON-DEVICE",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF81C784),
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    if (ttsModels.isEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF262016),
                                border = BorderStroke(1.dp, Color(0xFFFFA000).copy(alpha = 0.5f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFFB74D), modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("System Speech Synthesis Active", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color.White)
                                        Text("No local Piper ONNX voices detected. Falling back to system TTS.", fontSize = 11.sp, color = Color(0xFFFFCC80))
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    OutlinedButton(
                                        onClick = { onRequestAddModality(Modality.TTS) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text("+ Wishlist", fontSize = 10.sp, color = Color(0xFF64B5F6))
                                    }
                                }
                            }
                        }
                    } else {
                        items(ttsModels.shown()) { voice ->
                            val isVoiceSelected = if (currentVoiceId != null) {
                                voice.id.equals(currentVoiceId, ignoreCase = true) ||
                                    voice.id.contains(currentVoiceId, ignoreCase = true) ||
                                    currentVoiceId.contains(voice.id, ignoreCase = true)
                            } else {
                                voice == ttsModels.first()
                            }

                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isVoiceSelected) Color(0xFF1B2F23) else Color(0xFF262626),
                                border = if (isVoiceSelected) BorderStroke(1.dp, Color(0xFF00E676)) else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectVoice(voice.id) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (isVoiceSelected) Color(0xFF00E676).copy(alpha = 0.2f) else Color(0xFF333333),
                                            modifier = Modifier.size(36.dp),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    Icons.AutoMirrored.Filled.VolumeUp,
                                                    contentDescription = "Voice",
                                                    tint = if (isVoiceSelected) Color(0xFF00E676) else Color.Gray,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column {
                                            Text(
                                                text = voice.name,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                fontSize = 14.sp,
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            val engineLabel = if (voice.id.contains("phonon", ignoreCase = true)) {
                                                "Phonon Flow-Matching • 24 kHz • ${voice.sizeText}"
                                            } else {
                                                "Piper VITS • 22.05 kHz • ${voice.sizeText}"
                                            }
                                            Text(
                                                text = engineLabel,
                                                fontSize = 12.sp,
                                                color = Color(0xFFB0BEC5),
                                            )
                                        }
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        OutlinedButton(
                                            onClick = { tuningVoice = voice },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.height(28.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Tune,
                                                contentDescription = "Options",
                                                tint = Color(0xFF4DD0A7),
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Options", fontSize = 10.sp, color = Color(0xFF4DD0A7))
                                        }
                                        Spacer(modifier = Modifier.width(6.dp))
                                        if (isVoiceSelected) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = Color(0xFF00E676).copy(alpha = 0.2f),
                                            ) {
                                                Text(
                                                    text = "ACTIVE",
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color(0xFF00E676),
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                )
                                            }
                                        } else {
                                            OutlinedButton(
                                                onClick = { onSelectVoice(voice.id) },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                                modifier = Modifier.height(28.dp),
                                            ) {
                                                Text("Select", fontSize = 11.sp, color = Color(0xFF81C784))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // ── 4. Speech-to-Text models (STT) ──
                    item {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("PLATFORM VOICE", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF90A4AE))
                        Spacer(modifier = Modifier.height(4.dp))
                        val platformVoice = SpeechInCatalog.platformTtsOption()
                        val platformSelected = SpeechInCatalog.isPlatformTts(currentVoiceId) ||
                            (currentVoiceId == null && ttsModels.isEmpty())
                        SpokeModelCard(
                            model = platformVoice,
                            isSelected = platformSelected,
                            outlineColor = Color(0xFFFFB74D),
                            onClick = { onSelectVoice(platformVoice.id) },
                        )
                    }

                    item {
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("SPEECH-TO-TEXT (STT)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                            if (sttModels.isNotEmpty()) {
                                Surface(shape = RoundedCornerShape(4.dp), color = Color(0xFF1B2838)) {
                                    Text("ON-DEVICE STT", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color(0xFF64B5F6), modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    val streamingStt = SpeechInCatalog.streamingModels(availableModels)
                    val batchStt = SpeechInCatalog.batchModels(availableModels)

                    item {
                        Text("STREAMING STT", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF90A4AE))
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    if (streamingStt.isEmpty()) {
                        item {
                            Text("No Sherpa streaming packs installed.", fontSize = 11.sp, color = Color(0xFF757575))
                        }
                    } else {
                        items(streamingStt.shown(), key = { "stream-" + it.id }) { model ->
                            SpokeModelCard(
                                model = model,
                                isSelected = model.id == selectedSttModelId,
                                onClick = { onSelectSttModel(model) },
                            )
                        }
                    }
                    item {
                        // Platform recognizer lives under Streaming (not a separate odd column).
                        Spacer(modifier = Modifier.height(4.dp))
                        val platform = SpeechInCatalog.platformSttOption()
                        SpokeModelCard(
                            model = platform,
                            isSelected = SpeechInCatalog.isPlatformStt(selectedSttModelId),
                            outlineColor = Color(0xFFFFB74D),
                            onClick = { onSelectSttModel(platform) },
                        )
                    }

                    item {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("BATCH STT", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF90A4AE))
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    if (batchStt.isEmpty()) {
                        item {
                            Text("No Whisper batch packs installed.", fontSize = 11.sp, color = Color(0xFF757575))
                        }
                    } else {
                        items(batchStt.shown(), key = { "batch-" + it.id }) { model ->
                            SpokeModelCard(
                                model = model,
                                isSelected = model.id == selectedSttModelId,
                                onClick = { onSelectSttModel(model) },
                            )
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("TEXT-TO-IMAGE GENERATION", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                            if (imageModels.isNotEmpty()) {
                                Surface(shape = RoundedCornerShape(4.dp), color = Color(0xFF381B28)) {
                                    Text("DIFFUSION READY", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color(0xFFF48FB1), modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    if (imageModels.isEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF262016),
                                border = BorderStroke(1.dp, Color(0xFFFFA000).copy(alpha = 0.5f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFFB74D), modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Image Generation Unavailable", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color.White)
                                        Text("/image and /draw prompts are disabled until a Text-to-Image model is installed.", fontSize = 11.sp, color = Color(0xFFFFCC80))
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    OutlinedButton(
                                        onClick = { onRequestAddModality(Modality.TEXT_TO_IMAGE) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text("+ Wishlist", fontSize = 10.sp, color = Color(0xFF64B5F6))
                                    }
                                }
                            }
                        }
                    } else {
                        items(imageModels.shown(), key = { it.id }) { model ->
                            val isSelected = model.id == selectedImageGenModelId || (selectedImageGenModelId == null && model == imageModels.first())
                            SpokeModelCard(
                                model = model,
                                isSelected = isSelected,
                                onClick = { onSelectImageGenModel(model) },
                            )
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.height(16.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF16221A),
                            border = BorderStroke(1.dp, Color(0xFF203E28)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.Security, contentDescription = null, tint = Color(0xFF81C784), modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "🔒 BindX operates with zero internet permissions. All neural models and voices run 100% locally on-device.",
                                    fontSize = 11.sp,
                                    color = Color(0xFFA5D6A7),
                                    lineHeight = 15.sp,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }
        }

        if (tuningVoice != null) {
            val v = tuningVoice!!
            TtsOptionsDialog(
                context = androidx.compose.ui.platform.LocalContext.current,
                modelId = v.id,
                modelDisplayName = v.name,
                availableVoicePrompts = v.voices.ifEmpty { listOf("Default (US)") },
                isPhononModel = v.id.contains("phonon", ignoreCase = true),
                onDismiss = { tuningVoice = null },
            )
        }
    }
}
