package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.core.Modality

data class ModelOption(
    val id: String,
    val name: String,
    val modality: String,
    val tier: String,
    val sizeText: String,
    val isCurrent: Boolean = false,
    val isCloud: Boolean = false,
    val note: String = "100% On-Device ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¢ Private & Offline",
    val sizeBytes: Long = 0L
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSelectorSheet(
    currentModelName: String,
    availableModels: List<ModelOption>,
    supportedModalities: List<String>,
    currentVoiceId: String? = null,
    hasLocalTts: Boolean = false,
    hasLocalStt: Boolean = false,
    /** Hub has Whisper (or other STT) installed ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â drives wishlist/list visibility. */
    hubHasSttCapability: Boolean = false,
    isHubInstalled: Boolean = true,
    onSelectModel: (ModelOption) -> Unit,
    onSelectVoice: (String) -> Unit = {},
    onRequestAddModality: (String) -> Unit,
    onInstallBindX: () -> Unit = {},
    onOpenBindX: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val chatModels = availableModels.filter { it.modality == Modality.TEXT_LLM || it.modality == Modality.TEXT_TO_IMAGE }
    val ttsModels = availableModels.filter { it.modality == Modality.TTS }
    val sttModels = availableModels.filter { it.modality == Modality.STT }
    val hubHasStt = hubHasSttCapability || sttModels.isNotEmpty()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "BindX Models & Modalities",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.Gray)
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Select local neural models and choose your on-device speech synthesis voice.",
                fontSize = 13.sp,
                color = Color(0xFF9E9E9E)
            )

            Spacer(modifier = Modifier.height(16.dp))

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (!isHubInstalled) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF261D1D),
                            border = BorderStroke(1.dp, Color(0xFFE53935).copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFF5252), modifier = Modifier.size(32.dp))
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("BindX Daemon Not Installed", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    "Spoke Chat connects to the BindX engine for private on-device AI. Please install BindX.",
                                    fontSize = 12.sp,
                                    color = Color(0xFFB0BEC5),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    onClick = onInstallBindX,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)),
                                    shape = RoundedCornerShape(8.dp)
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
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(Icons.Default.Storage, contentDescription = null, tint = Color(0xFFFFB74D), modifier = Modifier.size(32.dp))
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("No Models Installed", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    "BindX is running, but no local models were found in device storage. Open BindX to configure model storage or import local models.",
                                    fontSize = 12.sp,
                                    color = Color(0xFFB0BEC5),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    onClick = onOpenBindX,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFA000)),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.Black)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Open BindX", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color.Black)
                                }
                            }
                        }
                    }
                } else {
                    // ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ 1. Language & Reasoning Models ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬
                    item {
                        Text("LANGUAGE & REASONING (LLM)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    items(chatModels) { model ->
                        val isSelected = model.isCurrent || model.name == currentModelName || model.id == currentModelName
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) Color(0xFF1B2A3A) else Color(0xFF262626),
                            border = if (isSelected) BorderStroke(1.dp, Color(0xFF2196F3)) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectModel(model) }
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = model.name,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = if (model.isCloud) Color(0xFF3E2723) else Color(0xFF1B3828),
                                            modifier = Modifier.size(18.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    if (model.isCloud) Icons.Default.Cloud else Icons.Default.Shield,
                                                    contentDescription = if (model.isCloud) "Cloud" else "On-Device",
                                                    tint = if (model.isCloud) Color(0xFFFFB74D) else Color(0xFF81C784),
                                                    modifier = Modifier.size(11.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = Color(0xFF37474F)
                                        ) {
                                            Text(
                                                text = model.tier,
                                                fontSize = 10.sp,
                                                color = Color(0xFF80D8FF),
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "${model.modality} ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¢ ${model.sizeText}",
                                        fontSize = 12.sp,
                                        color = Color(0xFFB0BEC5)
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = model.note,
                                        fontSize = 11.sp,
                                        color = if (model.isCloud) Color(0xFFFFCC80) else Color(0xFF81C784)
                                    )
                                }

                                if (isSelected) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = "Selected",
                                        tint = Color(0xFF2196F3),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }

                    // ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ 2. Speech Synthesis Voices (TTS) ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬
                    item {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("VOICE & SPEECH SYNTHESIS (TTS)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                            if (ttsModels.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF1B3828)
                                ) {
                                    Text(
                                        text = "100% ON-DEVICE",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF81C784),
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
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
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFFB74D), modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Text("System Speech Synthesis Active", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color.White)
                                        Text("No local Piper ONNX voices detected. Falling back to system TTS.", fontSize = 11.sp, color = Color(0xFFFFCC80))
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
                                    .clickable { onSelectVoice(voice.id) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (isVoiceSelected) Color(0xFF00E676).copy(alpha = 0.2f) else Color(0xFF333333),
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    Icons.Default.VolumeUp,
                                                    contentDescription = "Voice",
                                                    tint = if (isVoiceSelected) Color(0xFF00E676) else Color.Gray,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column {
                                            Text(
                                                text = voice.name,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                fontSize = 14.sp
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = "Piper VITS ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¢ 22.05 kHz ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¢ ${voice.sizeText}",
                                                fontSize = 12.sp,
                                                color = Color(0xFFB0BEC5)
                                            )
                                        }
                                    }

                                    if (isVoiceSelected) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = Color(0xFF00E676).copy(alpha = 0.2f)
                                        ) {
                                            Text(
                                                text = "ACTIVE",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color(0xFF00E676),
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = { onSelectVoice(voice.id) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                        ) {
                                            Text("Select", fontSize = 11.sp, color = Color(0xFF81C784))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ 3. Speech-to-Text models on Hub ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬
                if (sttModels.isNotEmpty()) {
                    item {
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("SPEECH-TO-TEXT (STT)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (hasLocalStt) "Chat routes dictation through Hub STT."
                            else "Installed on Hub. Chat voice uses Android system dictation until streaming on-device STT (Sprint 2).",
                            fontSize = 11.sp,
                            color = Color(0xFF9E9E9E)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    items(sttModels, key = { it.id }) { model ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF232323),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(model.name, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
                                    Text(model.note, fontSize = 11.sp, color = Color.Gray)
                                }
                                Text(model.sizeText, fontSize = 11.sp, color = Color(0xFF81C784))
                            }
                        }
                    }
                }

                // ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ 4. Additional System Modalities ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬ÃƒÂ¢Ã¢â‚¬ÂÃ¢â€šÂ¬
                item {
                    Spacer(modifier = Modifier.height(16.dp))
                    Text("SYSTEM MODALITIES & CAPABILITIES", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF757575))
                    Spacer(modifier = Modifier.height(8.dp))

                    val modalitiesWithStatus = listOf(
                        Triple(
                            Modality.TTS,
                            "Neural Speech Synthesis (Piper)",
                            if (hasLocalTts) "Active (${ttsModels.size} Local Voice${if (ttsModels.size > 1) "s" else ""})" else "System TTS (Fallback)"
                        ),
                        Triple(
                            Modality.STT,
                            "Neural Speech-to-Text (Whisper)",
                            when {
                                hasLocalStt -> "Active (On-Device)"
                                hubHasStt -> "On Hub (${sttModels.size.coerceAtLeast(1)}) ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â Chat uses system STT for now"
                                else -> "Not Installed"
                            }
                        ),
                        Triple(
                            Modality.TEXT_TO_IMAGE,
                            "Text-to-Image (Nano Banana / Diffusion)",
                            if (supportedModalities.contains(Modality.TEXT_TO_IMAGE)) "Active" else "Not Installed"
                        ),
                        Triple(
                            Modality.VISION,
                            "Vision (Image & Document Analysis)",
                            if (supportedModalities.contains(Modality.VISION)) "Active" else "Not Installed"
                        )
                    )

                    for ((mod, desc, statusText) in modalitiesWithStatus) {
                        // Wishlist only when Hub truly lacks the modality (STT: Hub Whisper counts).
                        val isLocalActive = statusText.startsWith("Active") || statusText.startsWith("On Hub")
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF232323),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(mod, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
                                    Text(desc, fontSize = 11.sp, color = Color.Gray)
                                }

                                if (isLocalActive) {
                                    Text(statusText, fontSize = 11.sp, color = Color(0xFF81C784), fontWeight = FontWeight.Bold)
                                } else {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(statusText, fontSize = 11.sp, color = Color(0xFFFFB74D), fontWeight = FontWeight.Medium)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        OutlinedButton(
                                            onClick = { onRequestAddModality(mod) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Text("+ Wishlist", fontSize = 10.sp, color = Color(0xFF64B5F6))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF16221A),
                        border = BorderStroke(1.dp, Color(0xFF203E28)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Security, contentDescription = null, tint = Color(0xFF81C784), modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "ÃƒÂ°Ã…Â¸Ã¢â‚¬ÂÃ¢â‚¬â„¢ BindX operates with zero internet permissions. All Piper neural voices synthesize 100% locally on-device.",
                                fontSize = 11.sp,
                                color = Color(0xFFA5D6A7),
                                lineHeight = 15.sp
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }
}
