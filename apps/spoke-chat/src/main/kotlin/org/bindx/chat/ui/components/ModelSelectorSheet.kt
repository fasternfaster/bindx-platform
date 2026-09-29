package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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
import org.bindx.core.Modality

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
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSelectorSheet(
    currentModelName: String,
    availableModels: List<ModelOption>,
    supportedModalities: List<String>,
    selectedVisionModelId: String? = null,
    selectedSttModelId: String? = null,
    selectedImageGenModelId: String? = null,
    currentVoiceId: String? = null,
    hasLocalTts: Boolean = false,
    hasLocalStt: Boolean = false,
    /** Hub has Whisper (or other STT) installed — drives wishlist/list visibility. */
    hubHasSttCapability: Boolean = false,
    isHubInstalled: Boolean = true,
    onSelectTextModel: (ModelOption) -> Unit = {},
    onSelectVisionModel: (ModelOption) -> Unit = {},
    onSelectSttModel: (ModelOption) -> Unit = {},
    onSelectImageGenModel: (ModelOption) -> Unit = {},
    onSelectModel: (ModelOption) -> Unit = onSelectTextModel,
    onSelectVoice: (String) -> Unit = {},
    onRequestAddModality: (String) -> Unit,
    onInstallHub: () -> Unit = {},
    onOpenBindX: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val chatModels = availableModels.filter {
        it.modality == Modality.TEXT_LLM ||
            it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains(Modality.TEXT_LLM) ||
            it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains("MULTIMODAL")
    }
    val visionModels = availableModels.filter {
        it.modality == Modality.VISION ||
            it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains(Modality.VISION) ||
            it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains("MULTIMODAL")
    }
    val imageModels = availableModels.filter {
        it.modality == Modality.TEXT_TO_IMAGE ||
            it.modalitiesCsv.split(',', ';', '|').map { c -> c.trim().uppercase() }.contains(Modality.TEXT_TO_IMAGE)
    }
    val ttsModels = availableModels.filter { it.modality == Modality.TTS }
    val sttModels = availableModels.filter { it.modality == Modality.STT }
    val hubHasStt = hubHasSttCapability || sttModels.isNotEmpty()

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

            Spacer(modifier = Modifier.height(16.dp))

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
                    // ── 1. Language & Reasoning Models (TEXT_LLM) ──
                    item {
                        Text("LANGUAGE & REASONING (LLM)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    if (chatModels.isEmpty()) {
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
                        items(chatModels) { model ->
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

                    // ── 2. Multimodal & Vision Models (VISION) ──
                    item {
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("MULTIMODAL & VISION", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                            if (visionModels.isNotEmpty()) {
                                Surface(shape = RoundedCornerShape(4.dp), color = Color(0xFF2D1F47)) {
                                    Text("VISION READY", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color(0xFFB388FF), modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    if (visionModels.isEmpty()) {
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
                                        Text("No Vision Model Installed", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color.White)
                                        Text("Image attachment disabled. Install a multimodal model (e.g. Gemma 4 E2B or paired mmproj) in BindX.", fontSize = 11.sp, color = Color(0xFFFFCC80))
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    OutlinedButton(
                                        onClick = { onRequestAddModality(Modality.VISION) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text("+ Wishlist", fontSize = 10.sp, color = Color(0xFF64B5F6))
                                    }
                                }
                            }
                        }
                    } else {
                        items(visionModels) { model ->
                            val isSelected = model.id == selectedVisionModelId || (selectedVisionModelId == null && model == visionModels.first())
                            SpokeModelCard(
                                model = model,
                                isSelected = isSelected,
                                onClick = { onSelectVisionModel(model) },
                            )
                        }
                    }

                    // ── 3. Speech Synthesis Voices (TTS) ──
                    item {
                        Spacer(modifier = Modifier.height(14.dp))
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
                        items(ttsModels) { voice ->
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
                                                    Icons.Default.VolumeUp,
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
                                            Text(
                                                text = "Piper VITS • 22.05 kHz • ${voice.sizeText}",
                                                fontSize = 12.sp,
                                                color = Color(0xFFB0BEC5),
                                            )
                                        }
                                    }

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
                                        ) {
                                            Text("Select", fontSize = 11.sp, color = Color(0xFF81C784))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // ── 4. Speech-to-Text models (STT) ──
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

                    if (sttModels.isEmpty()) {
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
                                        Text("System Dictation Active", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color.White)
                                        Text("No local Whisper or Sherpa models installed. Chat uses Android system voice recognition.", fontSize = 11.sp, color = Color(0xFFFFCC80))
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    OutlinedButton(
                                        onClick = { onRequestAddModality(Modality.STT) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text("+ Wishlist", fontSize = 10.sp, color = Color(0xFF64B5F6))
                                    }
                                }
                            }
                        }
                    } else {
                        items(sttModels, key = { it.id }) { model ->
                            val isSelected = model.id == selectedSttModelId || (selectedSttModelId == null && model == sttModels.first())
                            SpokeModelCard(
                                model = model,
                                isSelected = isSelected,
                                onClick = { onSelectSttModel(model) },
                            )
                        }
                    }

                    // ── 5. Text-to-Image Generation (TEXT_TO_IMAGE) ──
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
                        items(imageModels, key = { it.id }) { model ->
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
    }
}
