package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.core.Modality
import org.bindx.manager.ui.model.PlaygroundModel

data class PlaygroundTelemetry(
    val ttftMs: Long = 0L,
    val tokPerSec: Double = 0.0,
    val totalTokens: Int = 0,
    val durationMs: Long = 0L,
    val peakRssMb: Long = 0L,
    val isRunning: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TestWorkspaceSection(
    models: List<PlaygroundModel>,
    selectedModel: PlaygroundModel?,
    onSelectModel: (PlaygroundModel) -> Unit,
    telemetry: PlaygroundTelemetry,
    onNavigateToCatalog: () -> Unit,
    modifier: Modifier = Modifier,
    // Slot content for modality harnesses (Tasks 2-6)
    textPlaygroundContent: (@Composable () -> Unit)? = null,
    ttsPlaygroundContent: (@Composable () -> Unit)? = null,
    sttPlaygroundContent: (@Composable () -> Unit)? = null,
    imagePlaygroundContent: (@Composable () -> Unit)? = null,
    visionPlaygroundContent: (@Composable () -> Unit)? = null,
) {
    var expandedDropdown by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Workspace Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "Model Playground",
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    fontSize = 18.sp,
                )
                Text(
                    text = "Interactive Single-Model Validation & Live Telemetry",
                    color = Color(0xFFAAAAAA),
                    fontSize = 12.sp,
                )
            }
        }

        if (models.isEmpty()) {
            // Empty State Card
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF333333)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Science,
                        contentDescription = null,
                        tint = Color(0xFF666666),
                        modifier = Modifier.size(48.dp),
                    )
                    Text(
                        text = "No models installed for testing",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                    )
                    Text(
                        text = "Download a model from the catalog or marketplace to test it interactively in the playground.",
                        color = Color(0xFFAAAAAA),
                        fontSize = 12.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Button(
                        onClick = onNavigateToCatalog,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text("Browse Model Catalog", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }
            return
        }

        // Model Selector Dropdown
        ExposedDropdownMenuBox(
            expanded = expandedDropdown,
            onExpandedChange = { expandedDropdown = !expandedDropdown },
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = selectedModel?.displayName ?: "Select an installed model to test...",
                onValueChange = {},
                readOnly = true,
                label = { Text("Active Test Model", color = Color(0xFF888888)) },
                leadingIcon = {
                    val icon = getModalityIcon(selectedModel?.modality)
                    val tint = getModalityColor(selectedModel?.modality)
                    Icon(imageVector = icon, contentDescription = null, tint = tint)
                },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedDropdown) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color(0xFF00E676),
                    unfocusedBorderColor = Color(0xFF444444),
                    focusedContainerColor = Color(0xFF1E1E1E),
                    unfocusedContainerColor = Color(0xFF1E1E1E),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable),
                shape = RoundedCornerShape(10.dp),
            )

            ExposedDropdownMenu(
                expanded = expandedDropdown,
                onDismissRequest = { expandedDropdown = false },
                modifier = Modifier.background(Color(0xFF242424)),
            ) {
                models.forEach { model ->
                    DropdownMenuItem(
                        text = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = getModalityIcon(model.modality),
                                        contentDescription = null,
                                        tint = getModalityColor(model.modality),
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = model.displayName,
                                            color = Color.White,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 14.sp,
                                        )
                                        Text(
                                            text = "${model.tier} • ${model.sizeMb} MB",
                                            color = Color(0xFFAAAAAA),
                                            fontSize = 11.sp,
                                        )
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = getModalityColor(model.modality).copy(alpha = 0.2f),
                                    border = BorderStroke(1.dp, getModalityColor(model.modality).copy(alpha = 0.5f)),
                                ) {
                                    Text(
                                        text = getModalityLabel(model.modality),
                                        color = getModalityColor(model.modality),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        },
                        onClick = {
                            onSelectModel(model)
                            expandedDropdown = false
                        },
                    )
                }
            }
        }

        // Model Info & Modality Badge Strip
        if (selectedModel != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Color(0xFF333333)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = getModalityColor(selectedModel.modality).copy(alpha = 0.2f),
                            border = BorderStroke(1.dp, getModalityColor(selectedModel.modality).copy(alpha = 0.6f)),
                        ) {
                            Text(
                                text = getModalityLabel(selectedModel.modality),
                                color = getModalityColor(selectedModel.modality),
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                        Text(
                            text = "${selectedModel.tier} Tier",
                            color = Color(0xFFCCCCCC),
                            fontSize = 12.sp,
                        )
                        Text(
                            text = "•",
                            color = Color(0xFF555555),
                            fontSize = 12.sp,
                        )
                        Text(
                            text = "${selectedModel.sizeMb} MB",
                            color = Color(0xFF00E676),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    if (selectedModel.contextWindow > 0) {
                        Text(
                            text = "${selectedModel.contextWindow} ctx",
                            color = Color(0xFF888888),
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }

        // Real-Time Performance Telemetry Pill / Strip
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF181818)),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, Color(0xFF2A2A2A)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TelemetryMetricItem(
                    label = "TTFT",
                    value = if (telemetry.ttftMs > 0) "${telemetry.ttftMs} ms" else "---",
                    highlightColor = Color(0xFF00B0FF),
                )
                TelemetryMetricItem(
                    label = "Throughput",
                    value = if (telemetry.tokPerSec > 0.0) String.format("%.1f t/s", telemetry.tokPerSec) else "---",
                    highlightColor = Color(0xFF00E676),
                )
                TelemetryMetricItem(
                    label = "Tokens",
                    value = if (telemetry.totalTokens > 0) "${telemetry.totalTokens}" else "---",
                    highlightColor = Color(0xFFF59E0B),
                )
                TelemetryMetricItem(
                    label = "Duration",
                    value = if (telemetry.durationMs > 0) "${telemetry.durationMs} ms" else "---",
                    highlightColor = Color(0xFFEC4899),
                )
                TelemetryMetricItem(
                    label = "Peak RSS",
                    value = if (telemetry.peakRssMb > 0) "${telemetry.peakRssMb} MB" else "---",
                    highlightColor = Color(0xFF8B5CF6),
                )
            }
        }

        // Modality-Routed Playground Container
        if (selectedModel != null) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when (selectedModel.modality) {
                    Modality.TEXT_LLM -> {
                        if (textPlaygroundContent != null) {
                            textPlaygroundContent()
                        } else {
                            DefaultModalityPlaceholder(
                                title = "Text / LLM Multi-Turn Playground",
                                description = "Pure autoregressive language generation without autonomous modality chaining or external tool pipelines.",
                                icon = Icons.AutoMirrored.Filled.Chat,
                                tint = Color(0xFFF59E0B),
                            )
                        }
                    }
                    Modality.TTS -> {
                        if (ttsPlaygroundContent != null) {
                            ttsPlaygroundContent()
                        } else {
                            DefaultModalityPlaceholder(
                                title = "Text-to-Speech (TTS) Test Harness",
                                description = "Direct neural speech synthesis execution with instant AudioTrack audio playback.",
                                icon = Icons.AutoMirrored.Filled.VolumeUp,
                                tint = Color(0xFF10B981),
                            )
                        }
                    }
                    Modality.STT -> {
                        if (sttPlaygroundContent != null) {
                            sttPlaygroundContent()
                        } else {
                            DefaultModalityPlaceholder(
                                title = "Speech-to-Text (STT) Test Harness",
                                description = "Live streaming microphone capture, snippet audio recording, or .wav/.m4a audio file transcription.",
                                icon = Icons.Default.Mic,
                                tint = Color(0xFF3B82F6),
                            )
                        }
                    }
                    Modality.TEXT_TO_IMAGE -> {
                        if (imagePlaygroundContent != null) {
                            imagePlaygroundContent()
                        } else {
                            DefaultModalityPlaceholder(
                                title = "Image Generation Playground",
                                description = "Diffusion parameter controls (steps, CFG scale, seed, dimensions) and high-resolution preview.",
                                icon = Icons.Default.Image,
                                tint = Color(0xFFEC4899),
                            )
                        }
                    }
                    Modality.VISION -> {
                        if (visionPlaygroundContent != null) {
                            visionPlaygroundContent()
                        } else {
                            DefaultModalityPlaceholder(
                                title = "Vision Multimodal Playground",
                                description = "Multi-file image attachment picker with visual question-answering evaluation.",
                                icon = Icons.Default.Visibility,
                                tint = Color(0xFF8B5CF6),
                            )
                        }
                    }
                    else -> {
                        DefaultModalityPlaceholder(
                            title = "Unclassified Modality Playground",
                            description = "Selected model does not match a standard modality.",
                            icon = Icons.AutoMirrored.Filled.HelpOutline,
                            tint = Color.Gray,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryMetricItem(
    label: String,
    value: String,
    highlightColor: Color,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            fontSize = 10.sp,
            color = Color(0xFF888888),
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = value,
            fontSize = 12.sp,
            color = highlightColor,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
fun DefaultModalityPlaceholder(
    title: String,
    description: String,
    icon: ImageVector,
    tint: Color,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF222222)),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFF333333)),
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(48.dp),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = title,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                fontSize = 16.sp,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = description,
                color = Color(0xFFAAAAAA),
                fontSize = 12.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

fun getModalityIcon(modality: String?): ImageVector {
    return when (modality) {
        Modality.TEXT_LLM -> Icons.AutoMirrored.Filled.Chat
        Modality.TTS -> Icons.AutoMirrored.Filled.VolumeUp
        Modality.STT -> Icons.Default.Mic
        Modality.TEXT_TO_IMAGE -> Icons.Default.Image
        Modality.VISION -> Icons.Default.Visibility
        else -> Icons.Default.Psychology
    }
}

fun getModalityColor(modality: String?): Color {
    return when (modality) {
        Modality.TEXT_LLM -> Color(0xFFF59E0B) // Amber
        Modality.TTS -> Color(0xFF10B981) // Emerald
        Modality.STT -> Color(0xFF3B82F6) // Blue
        Modality.TEXT_TO_IMAGE -> Color(0xFFEC4899) // Pink
        Modality.VISION -> Color(0xFF8B5CF6) // Purple
        else -> Color(0xFF00E676)
    }
}

fun getModalityLabel(modality: String?): String {
    return when (modality) {
        Modality.TEXT_LLM -> "TEXT LLM"
        Modality.TTS -> "TTS"
        Modality.STT -> "STT"
        Modality.TEXT_TO_IMAGE -> "IMAGE GEN"
        Modality.VISION -> "VISION"
        else -> "UNKNOWN"
    }
}
