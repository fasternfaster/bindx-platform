package org.bindx.chat.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.chat.ui.statuschrome.ParkingModality
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.BindXModelCard

enum class PipelineSlot { TEXT, VISION, STT, TTS, IMAGE_GEN }

fun pipelineSlotOutline(slot: PipelineSlot): Color = when (slot) {
    PipelineSlot.TEXT -> ParkingModality.TEXT.tint
    PipelineSlot.VISION -> ParkingModality.VISION.tint
    PipelineSlot.STT -> ParkingModality.STT.tint
    PipelineSlot.TTS -> ParkingModality.TTS.tint
    PipelineSlot.IMAGE_GEN -> ParkingModality.IMAGE.tint
}

@Composable
fun PipelinePanel(
    textModel: ModelOption?,
    visionModel: ModelOption?,
    sttModel: ModelOption?,
    ttsModel: ModelOption?,
    imageModel: ModelOption?,
    visionLinked: Boolean,
    sttLinked: Boolean,
    ttsLinked: Boolean = false,
    onPick: (PipelineSlot) -> Unit,
    onDismiss: () -> Unit,
    showDictationAudioToggle: Boolean = false,
    includeDictationAudio: Boolean = true,
    onIncludeDictationAudioChange: (Boolean) -> Unit = {},
    onTtsOptions: ((ModelOption) -> Unit)? = null,
) {
    BackHandler(onBack = onDismiss)
    val centerSees = textModel?.let { ConversationEngine.seesImages(it) } == true
    val centerHears = textModel?.let { ConversationEngine.canLinkSpeechIn(it) } == true
    val centerSpeaks = textModel?.let { ConversationEngine.canLinkSpeechOut(it) } == true
    val speechLinked = ttsLinked && centerSpeaks
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF121212))
            .windowInsetsPadding(WindowInsets.systemBars)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        ScreenHeader(title = "Models", onBack = onDismiss)
        SectionLabel("Input")
        if (!sttLinked) {
            SlotCard(
                modality = ParkingModality.STT,
                model = sttModel,
                emptyLabel = "No speech-in model",
                linkHint = centerHears && sttModel != null,
                onClick = { onPick(PipelineSlot.STT) },
            )
            Spacer(Modifier.height(12.dp))
        }
        if (!visionLinked) {
            SlotCard(
                modality = ParkingModality.VISION,
                model = visionModel,
                emptyLabel = "No vision model",
                linkHint = centerSees && visionModel != null,
                onClick = { onPick(PipelineSlot.VISION) },
            )
            Spacer(Modifier.height(12.dp))
        }
        SectionLabel("Text and reasoning")
        SlotCard(
            modality = ParkingModality.TEXT,
            model = textModel,
            emptyLabel = "No text model",
            onClick = { onPick(PipelineSlot.TEXT) },
            below = if ((visionLinked && centerSees) || (sttLinked && centerHears) || speechLinked) {
                {
                    Spacer(Modifier.height(4.dp))
                    HorizontalDivider(color = Color(0xFF334155))
                    if (sttLinked && centerHears) {
                        IntegratedRow(ParkingModality.STT, "Integrated speech-in") {
                            onPick(PipelineSlot.STT)
                        }
                    }
                    if (visionLinked && centerSees) {
                        IntegratedRow(ParkingModality.VISION, "Integrated vision") {
                            onPick(PipelineSlot.VISION)
                        }
                    }
                    if (speechLinked) {
                        IntegratedRow(
                            ParkingModality.TTS,
                            "Integrated speech-out",
                            onOptions = textModel?.let { model -> onTtsOptions?.let { open -> { open(model) } } },
                        ) {
                            onPick(PipelineSlot.TTS)
                        }
                    }
                }
            } else {
                null
            },
        )

        if (showDictationAudioToggle) {
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF1E1E1E),
                border = BorderStroke(1.dp, Color(0xFF334155)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Also attach the recording to the message",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "Raw audio on the chat turn, for sounds as well as words (30 s per clip). " +
                                "Integrated speech-in transcribes every recording either way; off sends the transcript alone.",
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp,
                        )
                    }
                    Switch(
                        checked = includeDictationAudio,
                        onCheckedChange = onIncludeDictationAudioChange,
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        SectionLabel("Output")
        if (!speechLinked) {
        SlotCard(
            modality = ParkingModality.TTS,
            model = ttsModel,
            emptyLabel = "No speech-out model",
            linkHint = centerSpeaks && ttsModel != null,
            onClick = { onPick(PipelineSlot.TTS) },
            line2Extra = if (ttsModel != null && !SpeechInCatalog.isPlatformRow(ttsModel) && onTtsOptions != null) {
                {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFF263238),
                        border = BorderStroke(1.dp, Color(0xFF4DD0A7)),
                        modifier = Modifier.clickable { onTtsOptions(ttsModel) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.Tune,
                                contentDescription = "Options",
                                tint = Color(0xFF4DD0A7),
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Options",
                                color = Color(0xFF4DD0A7),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            } else {
                null
            },
        )
        }
        Spacer(Modifier.height(12.dp))
        SlotCard(
            modality = ParkingModality.IMAGE,
            model = imageModel,
            emptyLabel = "No image model",
            onClick = { onPick(PipelineSlot.IMAGE_GEN) },
        )
        Spacer(Modifier.height(12.dp))
        // EPIC_MULTIMODAL_UX: subtle, informational only (never blocks a pick).
        Text(
            text = pipelineHint(textModel, ttsModel),
            color = Color(0xFF78909C),
            fontSize = 11.sp,
            lineHeight = 15.sp,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
        Spacer(Modifier.height(8.dp))
    }
}

internal fun pickListKeys(model: ModelOption) = org.bindx.runtime.common.ui.ModelListKeys(
    org.bindx.runtime.common.ui.ModalityTags.of(model.modality, model.modalitiesCsv),
    model.name,
    model.sizeBytes,
)

/** Pick-list filter + sort; platform rows (system voice / recognizer) stay first, unfiltered. */
internal fun filterPickList(
    models: List<ModelOption>,
    filter: org.bindx.runtime.common.ui.ModalityFilter,
    sort: org.bindx.runtime.common.ui.ModelSort,
): List<ModelOption> {
    val (platform, installed) = models.partition { SpeechInCatalog.isPlatformRow(it) }
    return platform + org.bindx.runtime.common.ui.filterAndSortModels(installed, filter, sort, ::pickListKeys)
}

/**
 * Speech-out is coupled to an LLM when the model's own modality data lists TTS alongside other
 * modalities (an LLM that speaks through its own decoder), unlike a dedicated voice model (TTS only).
 */
internal fun hasLlmCoupledSpeechOut(model: ModelOption): Boolean {
    val tags = org.bindx.runtime.common.ui.ModalityTags.of(model.modality, model.modalitiesCsv)
    return "TTS" in tags && tags.size > 1
}

/**
 * Pipeline hint: coupled modalities (one multimodal model, white border in the parking strip) switch
 * faster; LLM-coupled speech-out is typically slower and less accurate than a dedicated voice model.
 * Driven by modality data only; no model names in code.
 */
internal fun pipelineHint(textModel: ModelOption?, ttsModel: ModelOption?): String {
    val coupling = "Tip: modalities on one model (white border) switch faster, with no reload between them."
    val coupledVoice = listOfNotNull(ttsModel, textModel).firstOrNull { hasLlmCoupledSpeechOut(it) }
    return if (coupledVoice != null) {
        "$coupling ${coupledVoice.name} speech-out is typically slower and less accurate than a dedicated voice model."
    } else {
        coupling
    }
}

@Composable
private fun ScreenHeader(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onBack) {
            Text("Back", color = Color(0xFFB0BEC5), fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = Color(0xFF94A3B8),
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 8.dp, top = 8.dp),
    )
}

@Composable
private fun SlotCard(
    modality: ParkingModality,
    model: ModelOption?,
    emptyLabel: String,
    onClick: () -> Unit,
    linkHint: Boolean = false,
    line1Extra: @Composable (() -> Unit)? = null,
    line2Extra: @Composable (() -> Unit)? = null,
    below: @Composable (() -> Unit)? = null,
) {
    val hint: @Composable (() -> Unit)? = if (linkHint) {
        {
            Text(
                text = "Use multimodal link?",
                color = Color(0xFFFFB74D),
                fontSize = 11.sp,
                fontStyle = FontStyle.Italic,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    } else {
        null
    }
    if (model == null) {
        BindXModelCard(
            name = emptyLabel,
            detail = "Install one in BindX",
            formatLabel = "",
            formatIcon = null,
            outlineColor = modality.tint,
            selected = true,
            onClick = onClick,
            below = below,
        )
        return
    }
    SpokeModelCard(
        model = model,
        isSelected = true,
        onClick = onClick,
        outlineColor = modality.tint,
        line1Extra = line1Extra,
        line2Note = hint,
        line2Extra = line2Extra,
        below = below,
    )
}

@Composable
private fun IntegratedRow(
    modality: ParkingModality,
    label: String,
    onOptions: (() -> Unit)? = null,
    onDecouple: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(modality.iconRes),
            contentDescription = null,
            tint = modality.tint,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(text = label, color = Color(0xFFCBD5E1), fontSize = 13.sp, modifier = Modifier.weight(1f))
        if (onOptions != null) {
            LinkPill("Options", Color(0xFF4DD0A7), onOptions)
            Spacer(Modifier.width(8.dp))
        }
        LinkPill("Decouple", modality.tint, onDecouple)
    }
}

@Composable
private fun LinkPill(label: String, color: Color, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.18f),
        border = BorderStroke(1.dp, color),
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
fun PipelinePickList(
    title: String,
    models: List<ModelOption>,
    selectedId: String?,
    outlineColor: Color,
    includedModelId: String?,
    onSelect: (ModelOption) -> Unit,
    onDismiss: () -> Unit,
    onTtsOptions: ((ModelOption) -> Unit)? = null,
) {
    BackHandler(onBack = onDismiss)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF121212))
            .windowInsetsPadding(WindowInsets.systemBars)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ScreenHeader(title = title, onBack = onDismiss)
        if (models.isEmpty()) {
            Text("Nothing installed for this slot.", color = Color(0xFF94A3B8), fontSize = 13.sp)
        }
        // EPIC_MULTIMODAL_UX: same modality filter / sort bar as the Hub (shown from 4 models up).
        val filterState = org.bindx.runtime.common.ui.rememberModalityListState()
        val available = org.bindx.runtime.common.ui.availableModalityFilters(models.map { pickListKeys(it).tags })
        org.bindx.runtime.common.ui.ModalityFilterBar(state = filterState, available = available, modelCount = models.size)
        filterPickList(models, filterState.filterIn(available), filterState.sort).forEach { model ->
            val selected = model.id == selectedId || model.name == selectedId
            val included = includedModelId != null && model.id == includedModelId
            val showOptions = onTtsOptions != null && !SpeechInCatalog.isPlatformRow(model) &&
                (model.modality == Modality.TTS || title.equals("Speech out", ignoreCase = true))
            SpokeModelCard(
                model = model,
                isSelected = selected,
                outlineColor = outlineColor,
                detailOverride = if (included) {
                    ConversationEngine.includedModalityDetail(model.contextWindow)
                } else {
                    null
                },
                detailColor = if (included) outlineColor else Color(0xFFAAAAAA),
                detailFontWeight = if (included) FontWeight.SemiBold else FontWeight.Normal,
                line2Extra = if (showOptions) {
                    {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFF263238),
                            border = BorderStroke(1.dp, Color(0xFF4DD0A7)),
                            modifier = Modifier.clickable { onTtsOptions(model) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Default.Tune,
                                    contentDescription = "Options",
                                    tint = Color(0xFF4DD0A7),
                                    modifier = Modifier.size(13.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "Options",
                                    color = Color(0xFF4DD0A7),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                } else {
                    null
                },
                onClick = { onSelect(model) },
            )
        }
    }
}

@Composable
fun SpeechInPickList(
    models: List<ModelOption>,
    selectedId: String?,
    outlineColor: Color,
    includedModelId: String?,
    onSelect: (ModelOption) -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val streaming = SpeechInCatalog.streamingModels(models)
    val batch = SpeechInCatalog.batchModels(models)
    val platform = SpeechInCatalog.platformSttOption()
    val included = includedModelId?.let { id -> models.find { it.id == id } }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF121212))
            .windowInsetsPadding(WindowInsets.systemBars)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ScreenHeader(title = "Speech in", onBack = onDismiss)
        if (included != null) {
            SectionLabel("Included with text engine")
            SpokeModelCard(
                model = included,
                isSelected = selectedId == included.id,
                outlineColor = outlineColor,
                detailOverride = ConversationEngine.includedModalityDetail(included.contextWindow),
                detailColor = outlineColor,
                detailFontWeight = FontWeight.SemiBold,
                onClick = { onSelect(included) },
            )
        }
        SectionLabel("Streaming STT")
        if (streaming.isEmpty()) {
            Text("No Sherpa streaming packs installed.", color = Color(0xFF94A3B8), fontSize = 13.sp)
        } else {
            streaming.forEach { model ->
                SpokeModelCard(
                    model = model,
                    isSelected = model.id == selectedId,
                    outlineColor = outlineColor,
                    onClick = { onSelect(model) },
                )
            }
        }
        SectionLabel("Batch STT")
        if (batch.isEmpty()) {
            Text("No Whisper batch packs installed.", color = Color(0xFF94A3B8), fontSize = 13.sp)
        } else {
            batch.forEach { model ->
                SpokeModelCard(
                    model = model,
                    isSelected = model.id == selectedId,
                    outlineColor = outlineColor,
                    onClick = { onSelect(model) },
                )
            }
        }
        SectionLabel("Platform")
        SpokeModelCard(
            model = platform,
            isSelected = SpeechInCatalog.isPlatformStt(selectedId),
            outlineColor = Color(0xFFFFB74D),
            onClick = { onSelect(platform) },
        )
    }
}
