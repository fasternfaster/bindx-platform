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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.bindx.core.Modality
import org.bindx.manager.R
import org.bindx.manager.ui.components.playground.PlaygroundMetricsPanel
import org.bindx.manager.ui.components.playground.SpeechRtf
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.manager.ui.model.playgroundSurface
import org.bindx.runtime.common.stats.TurnMetrics
import org.bindx.runtime.common.stats.TurnPhase
import org.bindx.runtime.common.ui.BindXModelCard
import org.bindx.runtime.common.ui.FavoriteCardMark
import org.bindx.runtime.common.ui.InfoTooltipDialog
import org.bindx.runtime.common.ui.rtfExplainer
import org.bindx.runtime.common.ui.favoriteModalitiesShown
import org.bindx.runtime.common.ui.ModalityFilterBar
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.ModelListKeys
import org.bindx.runtime.common.ui.MultimodalWhite
import org.bindx.runtime.common.ui.ToolCapabilityGlyph
import org.bindx.runtime.common.ui.ToolCallCapability
import org.bindx.runtime.common.ui.availableModalityFiltersOf
import org.bindx.runtime.common.ui.chat.ContextSpeedometerGauge
import org.bindx.runtime.common.ui.filterAndSortModels
import org.bindx.runtime.common.ui.modalityOutlineColor
import org.bindx.runtime.common.ui.rememberModalityListState
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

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
    /** TTS / STT: RTF from generation time, with the total time beside it. Null for other modalities. */
    val speech: SpeechRtf? = null,
)

@OptIn(ExperimentalLayoutApi::class)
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
    val testTags = selectedModel?.testModalities().orEmpty()
    val multimodal = testTags.size > 1
    var chooserOpen by remember(selectedModel?.id) { mutableStateOf(multimodal) }
    val surface = playgroundSurface(selectedModel?.modality)
    val showContext = surface == "text" || surface == "vision"
    val tutorial = rememberTutorialState(FeatureTutorials.PLAYGROUND)

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FeatureTutorialCard(tutorial)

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

        // Model dropdown, then the modality being tested, then the context gauge and Metrics.
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val density = LocalDensity.current
                val view = LocalView.current
                val windowHeightPx = view.rootView.height
                val windowWidthPx = view.rootView.width
                val navBottomPx = ViewCompat.getRootWindowInsets(view)
                    ?.getInsets(WindowInsetsCompat.Type.navigationBars())
                    ?.bottom
                    ?: 0
                var anchorBottomPx by remember { mutableIntStateOf(0) }
                val menuHeight = with(density) {
                    playgroundMenuHeightPx(windowHeightPx, anchorBottomPx, navBottomPx).toDp()
                }
                val menuWidth = with(density) { (windowWidthPx - 16.dp.roundToPx()).coerceAtLeast(0).toDp() }
                // Model dropdown with the tutorial (i) right after it.
                Row(modifier = Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .onGloballyPositioned { anchorBottomPx = it.boundsInWindow().bottom.toInt() },
                    ) {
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
                                if (!multimodal) {
                                    Icon(
                                        imageVector = getModalityIcon(selectedModel?.modality),
                                        contentDescription = null,
                                        tint = getModalityColor(selectedModel?.modality),
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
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

                        if (expandedDropdown && anchorBottomPx > 0 && menuHeight > 0.dp) {
                            Popup(
                                popupPositionProvider = remember { centeredBelowAnchorPopup() },
                                onDismissRequest = { expandedDropdown = false },
                                properties = PopupProperties(focusable = true),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .width(menuWidth)
                                        .height(menuHeight)
                                        .background(Color(0xFF141414), RoundedCornerShape(12.dp))
                                        .verticalScrollWithIndicator(rememberScrollState())
                                        .padding(end = 8.dp),
                                ) {
                                    val pgKeys = PlaygroundModel::toModelListKeys
                                    val pgFilters = availableModalityFiltersOf(models.map { pgKeys(it) })
                                    val shownModels = filterAndSortModels(models, pgFilterState, pgKeys, pgFilters)
                                    ModalityFilterBar(
                                        sortFirst = true,
                                        state = pgFilterState,
                                        available = pgFilters,
                                        modelCount = models.size,
                                        shownCount = shownModels.size,
                                        originNarrowed = pgFilterState.isOriginNarrowed(),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        keyedModels = models.map(pgKeys),
                                    )
                                    shownModels.forEach { model ->
                                        val favoriteTags = favoriteModalitiesShown(model.favoriteModalities, model.modality, model.modalitiesCsv)
                                        BindXModelCard(
                                            name = model.displayName,
                                            detail = playgroundDetail(model),
                                            formatLabel = if (model.isCloud) "" else model.format,
                                            formatIcon = null,
                                            outlineColor = modalityOutlineColor(model.modality, model.modalitiesCsv),
                                            onClick = {
                                                onSelectModel(model)
                                                chooserOpen = model.testModalities().size > 1
                                                expandedDropdown = false
                                            },
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            selected = model.id == selectedModel?.id,
                                            tier = if (model.isCloud) "" else model.tier,
                                            leading = if (favoriteTags.isEmpty()) null else {
                                                { FavoriteCardMark(favoriteTags) }
                                            },
                                            modality = { PlaygroundListBadge(model) },
                                            line2Extra = if (model.isCloud) {
                                                {
                                                    Surface(
                                                        shape = RoundedCornerShape(4.dp),
                                                        color = Color(0xFF10283A),
                                                        border = BorderStroke(1.dp, Color(0xFF80D8FF).copy(alpha = 0.5f)),
                                                    ) {
                                                        Text(
                                                            text = "☁️ API",
                                                            fontSize = 10.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = Color(0xFF80D8FF),
                                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                        )
                                                    }
                                                }
                                            } else {
                                                null
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    TutorialInfoButton(tutorial)
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (multimodal && !chooserOpen) {
                        val face = modalityFace(selectedModel?.modality)
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = face.color.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, face.color.copy(alpha = 0.7f)),
                            modifier = Modifier
                                .size(34.dp)
                                .semantics { contentDescription = "Test modality ${face.label}. Tap to change." }
                                .clickable { chooserOpen = true },
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                Icon(
                                    painter = painterResource(face.iconRes),
                                    contentDescription = null,
                                    tint = face.color,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                    if (showContext && selectedModel != null) {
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

            AnimatedVisibility(
                visible = multimodal && chooserOpen && selectedModel != null,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .clickable { chooserOpen = false },
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    testTags.forEach { tag ->
                        PlaygroundTestBadge(
                            tag = tag,
                            selected = tag.equals(selectedModel?.modality, ignoreCase = true),
                            onClick = {
                                selectedModel?.let { onSelectModel(it.copy(modality = tag)) }
                                chooserOpen = false
                            },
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
                val speech = telemetry.speech
                if (showContext) {
                    PlaygroundMetricsPanel(telemetry = telemetry)
                } else if (speech != null) {
                    var showRtfInfo by remember { mutableStateOf(false) }
                    if (showRtfInfo) {
                        val (title, desc) = rtfExplainer()
                        InfoTooltipDialog(title = title, infoText = desc, onDismiss = { showRtfInfo = false })
                    }
                    Row(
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
                            label = speech.label,
                            value = speech.rtfText,
                            highlightColor = Color(0xFF00E676),
                            onClick = { showRtfInfo = true },
                        )
                        if (!speech.wallClock) {
                            TelemetryMetricItem(
                                label = "Gen",
                                value = if (speech.generationMs > 0) String.format(java.util.Locale.US, "%.2fs", speech.generationMs / 1000.0) else "n/a",
                                highlightColor = Color(0xFFF59E0B),
                            )
                        }
                        TelemetryMetricItem(
                            label = "Total",
                            value = if (speech.totalMs > 0) String.format(java.util.Locale.US, "%.2fs", speech.totalMs / 1000.0) else "---",
                            highlightColor = Color(0xFFEC4899),
                        )
                        TelemetryMetricItem(
                            label = "Peak RSS",
                            value = if (telemetry.peakRssMb > 0) "${telemetry.peakRssMb} MB" else "---",
                            highlightColor = Color(0xFF8B5CF6),
                        )
                    }
                } else {
                    Row(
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
        }

        // Modality-Routed Playground Container
        if (selectedModel != null) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when (surface) {
                    "text" -> {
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

                    "tts" -> {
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

                    "stt" -> {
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

                    "image" -> {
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

                    "image-edit" -> {
                        DefaultModalityPlaceholder(
                            title = "Image Edit",
                            description = "This model edits a source image. It is not part of the text-to-image playground or the image benchmark.",
                            icon = Icons.Default.Image,
                            tint = Color(0xFFFF8A65),
                        )
                    }

                    "vision" -> {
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
    onClick: (() -> Unit)? = null,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    ) {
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

/** Height of the model menu: from the bottom of the model button to the top of the navigation bar. */
internal fun playgroundMenuHeightPx(
    windowHeightPx: Int,
    anchorBottomPx: Int,
    navBottomPx: Int,
): Int = (windowHeightPx - anchorBottomPx - navBottomPx).coerceAtLeast(0)

internal data class ModalityFace(val label: String, val color: Color, val iconRes: Int)

internal fun modalityFace(tag: String?): ModalityFace = when (tag?.trim()?.uppercase()) {
    "TEXT_LLM", "TEXT", "LLM", "TEXT_GENERATION" -> ModalityFace("Text Gen", Color(0xFFF59E0B), R.drawable.ic_task_text)
    "VISION" -> ModalityFace("Vision", Color(0xFF8B5CF6), R.drawable.ic_task_vision)
    "VIDEO" -> ModalityFace("Video", Color(0xFFF97316), R.drawable.ic_task_vision)
    "STT" -> ModalityFace("STT", Color(0xFF3B82F6), R.drawable.ic_task_stt)
    "TTS" -> ModalityFace("TTS", Color(0xFF10B981), R.drawable.ic_task_tts)
    "TEXT_TO_IMAGE", "IMAGE_GENERATION" -> ModalityFace("Img Gen", Color(0xFFEC4899), R.drawable.ic_task_image)
    "IMAGE_EDIT", "INPAINT" -> ModalityFace("Img Edit", Color(0xFFFF8A65), R.drawable.ic_task_image)
    else -> ModalityFace("Model", Color(0xFF00E676), R.drawable.ic_task_text)
}

internal fun playgroundDetail(model: PlaygroundModel): String = when {
    model.isCloud -> if (model.providerName.isNotBlank()) model.providerName else "Web API"
    model.sizeBytes > 0L -> "${model.sizeMb} MB"
    model.format == "PLATFORM" -> "System"
    else -> ""
}

/** The list badge: one white multimodal badge, or one chip when the model has a single modality. */
@Composable
internal fun PlaygroundListBadge(model: PlaygroundModel) {
    val tags = model.testModalities()
    if (tags.size > 1) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MultimodalWhite.copy(alpha = 0.10f),
            border = BorderStroke(1.dp, MultimodalWhite.copy(alpha = 0.85f)),
            modifier = Modifier.semantics {
                contentDescription = "Multimodal: " + tags.joinToString(", ") { modalityFace(it).label }
            },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = "Multimodal",
                    color = MultimodalWhite,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    maxLines = 1,
                )
                Spacer(modifier = Modifier.width(4.dp))
                tags.forEach { tag ->
                    val face = modalityFace(tag)
                    Icon(
                        painter = painterResource(face.iconRes),
                        contentDescription = face.label,
                        tint = face.color,
                        modifier = Modifier.padding(horizontal = 1.dp).size(12.dp),
                    )
                }
                if (playgroundCallsTools(model)) {
                    Spacer(modifier = Modifier.width(3.dp))
                    ToolCapabilityGlyph(size = 12.dp)
                }
            }
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlaygroundTestBadge(tag = tags.firstOrNull() ?: model.modality, selected = false, onClick = null)
            if (playgroundCallsTools(model)) {
                Spacer(modifier = Modifier.width(3.dp))
                ToolCapabilityGlyph(size = 12.dp)
            }
        }
    }
}

private fun playgroundCallsTools(model: PlaygroundModel): Boolean =
    ToolCallCapability.publish(model.canCallTools, model.format, "", model.isCloud) == true

/** One tappable modality. A null [onClick] draws the chip on a list row, where the card handles the tap. */
@Composable
internal fun PlaygroundTestBadge(tag: String, selected: Boolean, onClick: (() -> Unit)?) {
    val face = modalityFace(tag)
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = face.color.copy(alpha = if (selected) 0.28f else 0.12f),
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, face.color.copy(alpha = if (selected) 0.95f else 0.45f)),
        modifier = Modifier
            .semantics { contentDescription = face.label }
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
        ) {
            Icon(
                painter = painterResource(face.iconRes),
                contentDescription = null,
                tint = face.color,
                modifier = Modifier.size(12.dp),
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = face.label,
                color = face.color,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}
