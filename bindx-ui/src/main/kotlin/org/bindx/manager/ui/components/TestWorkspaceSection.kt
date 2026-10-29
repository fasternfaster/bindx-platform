package org.bindx.manager.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.core.Modality
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.manager.ui.components.playground.PlaygroundMetricsPanel
import org.bindx.runtime.common.stats.TurnMetrics
import org.bindx.runtime.common.stats.TurnPhase
import org.bindx.runtime.common.ui.chat.ContextSpeedometerGauge
import org.bindx.runtime.common.ui.ModalityFilterBar
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.ModelListKeys
import org.bindx.runtime.common.ui.availableModalityFilters
import org.bindx.runtime.common.ui.filterAndSortModels
import org.bindx.runtime.common.ui.rememberModalityListState

data class PlaygroundTelemetry(
    val ttftMs: Long = 0L,
    val tokPerSec: Double = 0.0,
    val totalTokens: Int = 0,
    val durationMs: Long = 0L,
    val peakRssMb: Long = 0L,
    val isRunning: Boolean = false,
    val contextTokens: Int = 0,
    /** Every phase number the runtime reported for the turn. Set when the turn finishes, null for a modality that has none. */
    val metrics: TurnMetrics? = null,
    /** Phase the running turn is in, null when idle. */
    val phase: TurnPhase? = null,
    /** Metrics of every finished turn in the session, for the panel's averages. Null leaves the last list showing. */
    val sessionTurns: List<TurnMetrics>? = null,
)

@Composable
fun TestWorkspaceSection(
    models: List<PlaygroundModel>,
    selectedModel: PlaygroundModel?,
    onSelectModel: (PlaygroundModel) -> Unit,
    telemetry: PlaygroundTelemetry,
    onNavigateToCatalog: () -> Unit,
    modifier: Modifier = Modifier,
    onClearContext: (() -> Unit)? = null,
    textPlaygroundContent: (@Composable () -> Unit)? = null,
    ttsPlaygroundContent: (@Composable () -> Unit)? = null,
    sttPlaygroundContent: (@Composable () -> Unit)? = null,
    imagePlaygroundContent: (@Composable () -> Unit)? = null,
    visionPlaygroundContent: (@Composable () -> Unit)? = null,
) {
    var expandedDropdown by remember { mutableStateOf(false) }
    val pgFilterState = rememberModalityListState()
    var isTelemetryExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (models.isEmpty()) {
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

        // Top Control Row: Small Model Selector on Left + Context Speedometer & Metrics Toggle on Right
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Model Selector Button
            Box {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF212121),
                    border = BorderStroke(1.dp, Color(0xFF333333)),
                    modifier = Modifier
                        .widthIn(max = 225.dp)
                        .clickable { expandedDropdown = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = getModalityIcon(selectedModel?.modality),
                            contentDescription = null,
                            tint = getModalityColor(selectedModel?.modality),
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = selectedModel?.displayName ?: "Select Model",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = null,
                            tint = Color.Gray,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                DropdownMenu(
                    expanded = expandedDropdown,
                    onDismissRequest = { expandedDropdown = false },
                    modifier = Modifier
                        .fillMaxWidth(0.96f)
                        .heightIn(max = 520.dp)
                        .background(Color(0xFF242424)),
                ) {
                    // EPIC_MULTIMODAL_UX: filter / sort the playground selector by modality.
                    val pgKeys = { m: PlaygroundModel -> ModelListKeys(ModalityTags.of(m.modality, m.modalitiesCsv), m.displayName, m.sizeBytes) }
                    val pgFilters = availableModalityFilters(models.map { pgKeys(it).tags })
                    ModalityFilterBar(
                        sortFirst = true,
                        state = pgFilterState,
                        available = pgFilters,
                        modelCount = models.size,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    filterAndSortModels(models, pgFilterState.filterIn(pgFilters), pgFilterState.sort, pgKeys).forEach { model ->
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
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column {
                                            Text(
                                                text = model.displayName,
                                                color = Color.White,
                                                fontWeight = FontWeight.Medium,
                                                fontSize = 13.sp,
                                            )
                                            Text(
                                                text = "${model.tier} • ${model.sizeMb} MB",
                                                color = Color(0xFFAAAAAA),
                                                fontSize = 11.sp,
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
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

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (selectedModel?.modality == Modality.TEXT_LLM || selectedModel?.modality == Modality.VISION) {
                    ContextSpeedometerGauge(
                        usedTokens = telemetry.contextTokens,
                        maxContextTokens = selectedModel.contextWindow.takeIf { it > 0 } ?: 2048,
                        modelName = selectedModel.displayName,
                        onCompressContext = onClearContext,
                        actionLabel = "Clear Conversation Context",
                        modifier = Modifier.size(34.dp),
                    )
                }

                // Right-aligned Collapsible Performance Metrics Drawer Button
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (isTelemetryExpanded) Color(0xFF1B3828) else Color(0xFF212121),
                    border = BorderStroke(1.dp, if (isTelemetryExpanded) Color(0xFF00E676) else Color(0xFF333333)),
                    modifier = Modifier.clickable { isTelemetryExpanded = !isTelemetryExpanded },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Speed,
                            contentDescription = "Telemetry",
                            tint = if (telemetry.isRunning) Color(0xFF00E676) else Color(0xFF888888),
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Metrics",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (telemetry.isRunning) Color(0xFF00E676) else Color(0xFFCCCCCC),
                        )
                        Icon(
                            imageVector = if (isTelemetryExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = Color(0xFF888888),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }

        // Collapsible Performance Metrics Row (2 Lines: Label above Value)
        AnimatedVisibility(
            visible = isTelemetryExpanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF181818)),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Color(0xFF2A2A2A)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (selectedModel?.modality == Modality.TEXT_LLM || selectedModel?.modality == Modality.VISION) {
                    PlaygroundMetricsPanel(telemetry = telemetry)
                } else Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceAround,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TelemetryMetricItem(
                        label = "TTFT",
                        value = if (telemetry.ttftMs > 0) String.format(java.util.Locale.US, "%.2fs", telemetry.ttftMs / 1000.0) else "---",
                        highlightColor = Color(0xFF00B0FF),
                    )
                    TelemetryMetricItem(
                        label = "Throughput",
                        value = if (telemetry.tokPerSec > 0.0) String.format(java.util.Locale.US, "%.1f t/s", telemetry.tokPerSec) else "---",
                        highlightColor = Color(0xFF00E676),
                    )
                    TelemetryMetricItem(
                        label = "Tokens",
                        value = if (telemetry.totalTokens > 0) "${telemetry.totalTokens}" else "---",
                        highlightColor = Color(0xFFF59E0B),
                    )
                    TelemetryMetricItem(
                        label = "Duration",
                        value = if (telemetry.durationMs > 0) String.format(java.util.Locale.US, "%.2fs", telemetry.durationMs / 1000.0) else "---",
                        highlightColor = Color(0xFFEC4899),
                    )
                    TelemetryMetricItem(
                        label = "Peak RSS",
                        value = if (telemetry.peakRssMb > 0) "${telemetry.peakRssMb} MB" else "---",
                        highlightColor = Color(0xFF8B5CF6),
                    )
                }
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
                                description = "Direct neural speech synthesis execution with instant MediaPlayer audio playback.",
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
            fontFamily = FontFamily.Monospace,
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

fun getModalityIcon(modality: String?): ImageVector = when (modality) {
    Modality.TEXT_LLM -> Icons.AutoMirrored.Filled.Chat
    Modality.TTS -> Icons.AutoMirrored.Filled.VolumeUp
    Modality.STT -> Icons.Default.Mic
    Modality.TEXT_TO_IMAGE -> Icons.Default.Image
    Modality.VISION -> Icons.Default.Visibility
    else -> Icons.Default.Psychology
}

fun getModalityColor(modality: String?): Color = when (modality) {
    Modality.TEXT_LLM -> Color(0xFFF59E0B)

    // Amber
    Modality.TTS -> Color(0xFF10B981)

    // Emerald
    Modality.STT -> Color(0xFF3B82F6)

    // Blue
    Modality.TEXT_TO_IMAGE -> Color(0xFFEC4899)

    // Pink
    Modality.VISION -> Color(0xFF8B5CF6)

    // Purple
    else -> Color(0xFF00E676)
}

fun getModalityLabel(modality: String?): String = when (modality) {
    Modality.TEXT_LLM -> "TEXT LLM"
    Modality.TTS -> "TTS"
    Modality.STT -> "STT"
    Modality.TEXT_TO_IMAGE -> "IMAGE GEN"
    Modality.VISION -> "VISION"
    else -> "UNKNOWN"
}
