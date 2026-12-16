package org.bindx.chat.ui.components

import org.bindx.chat.ui.theme.LocalSpokeColors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.chat.engine.TextModelPick
import org.bindx.chat.ui.statuschrome.ParkingModality
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.BindXModelCard
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

enum class PipelineSlot { TEXT, VISION, STT, TTS, IMAGE_GEN }

fun pipelineSlotParkingModality(slot: PipelineSlot): ParkingModality = when (slot) {
    PipelineSlot.TEXT -> ParkingModality.TEXT
    PipelineSlot.VISION -> ParkingModality.VISION
    PipelineSlot.STT -> ParkingModality.STT
    PipelineSlot.TTS -> ParkingModality.TTS
    PipelineSlot.IMAGE_GEN -> ParkingModality.IMAGE
}

fun pipelineSlotOutline(slot: PipelineSlot): Color = pipelineSlotParkingModality(slot).tint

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
    onTextOptions: ((ModelOption) -> Unit)? = null,
) {
    BackHandler(onBack = onDismiss)
    val centerSees = textModel?.let { ConversationEngine.seesImages(it) } == true
    val centerHears = textModel?.let { ConversationEngine.canLinkSpeechIn(it) } == true
    val centerSpeaks = textModel?.let { ConversationEngine.canLinkSpeechOut(it) } == true
    val speechLinked = ttsLinked && centerSpeaks
    val spoke = LocalSpokeColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(spoke.surfaceSheet)
            .windowInsetsPadding(WindowInsets.systemBars)
            .verticalScrollWithIndicator(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        ScreenHeader(title = "Models", onBack = onDismiss)
        val inputEmpty = sttLinked && visionLinked
        val outputEmpty = speechLinked && imageModel == null
        val textSectionTitle = when {
            inputEmpty && outputEmpty -> "Input, text reasoning and output"
            inputEmpty -> "Input and text reasoning"
            else -> "Text and reasoning"
        }

        if (!inputEmpty) {
            SectionLabel("Input")
            if (!sttLinked) {
                val sttConcurrency = androidx.compose.runtime.remember(textModel, sttModel) {
                    org.bindx.chat.audio.PipelineConcurrencyGovernor.evaluateStt(
                        textModel = textModel,
                        sttModel = sttModel,
                    )
                }
                SlotCard(
                    modality = ParkingModality.STT,
                    model = sttModel,
                    emptyLabel = "No speech-in model",
                    linkHint = centerHears && sttModel != null,
                    onClick = { onPick(PipelineSlot.STT) },
                    concurrencyBadge = if (sttConcurrency.mode == org.bindx.chat.audio.PipelineExecutionMode.SERIAL) {
                        { PipelineExecutionBadge(decision = sttConcurrency) }
                    } else {
                        null
                    },
                )
                Spacer(Modifier.height(12.dp))
            }
            if (!visionLinked) {
                val visionConcurrency = androidx.compose.runtime.remember(textModel, visionModel) {
                    org.bindx.chat.audio.PipelineConcurrencyGovernor.evaluateVision(
                        textModel = textModel,
                        visionModel = visionModel,
                    )
                }
                SlotCard(
                    modality = ParkingModality.VISION,
                    model = visionModel,
                    emptyLabel = "No vision model",
                    linkHint = centerSees && visionModel != null,
                    onClick = { onPick(PipelineSlot.VISION) },
                    concurrencyBadge = if (visionConcurrency.mode == org.bindx.chat.audio.PipelineExecutionMode.SERIAL) {
                        { PipelineExecutionBadge(decision = visionConcurrency) }
                    } else {
                        null
                    },
                )
                Spacer(Modifier.height(12.dp))
            }
        }
        SectionLabel(textSectionTitle)
        val textActiveModalities = androidx.compose.runtime.remember(sttLinked, centerHears, visionLinked, centerSees, speechLinked) {
            buildSet {
                add(ParkingModality.TEXT)
                if (sttLinked && centerHears) add(ParkingModality.STT)
                if (visionLinked && centerSees) add(ParkingModality.VISION)
                if (speechLinked) add(ParkingModality.TTS)
            }
        }
        SlotCard(
            modality = ParkingModality.TEXT,
            model = textModel,
            activeModalities = textActiveModalities,
            emptyLabel = "No text model",
            onClick = { onPick(PipelineSlot.TEXT) },
            line2Extra = if (textModel != null && textModel.canThink != false && !textModel.hubThinkingLockedOff && onTextOptions != null) {
                {
                    PipelineOptionsChip(ParkingModality.TEXT.tint) { onTextOptions(textModel) }
                }
            } else {
                null
            },
            below = if ((visionLinked && centerSees) || (sttLinked && centerHears) || speechLinked) {
                {
                    Spacer(Modifier.height(4.dp))
                    HorizontalDivider(color = spoke.borderSubtle)
                    Spacer(Modifier.height(2.dp))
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
            var showDictationInfo by remember { mutableStateOf(false) }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = spoke.surfaceCard,
                border = BorderStroke(1.dp, spoke.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showDictationInfo = true }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Also attach the recording to the message",
                            color = spoke.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "Attach recording info",
                            tint = spoke.iconMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    CompactSwitch(
                        checked = includeDictationAudio,
                        onCheckedChange = onIncludeDictationAudioChange,
                    )
                }
            }
            if (showDictationInfo) {
                org.bindx.runtime.common.ui.InfoTooltipDialog(
                    title = "Attach Audio Recording",
                    infoText = "Raw audio on the chat turn, for sounds as well as words (30 s per clip). " +
                        "Integrated speech-in transcribes every recording either way; off sends the transcript alone.",
                    onDismiss = { showDictationInfo = false },
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        SectionLabel("Output")
        if (!speechLinked) {
            val ttsContext = androidx.compose.ui.platform.LocalContext.current
            val ttsConcurrency = androidx.compose.runtime.remember(textModel, ttsModel) {
                val am = ttsContext.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                val mi = android.app.ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                org.bindx.chat.audio.PipelineConcurrencyGovernor.evaluate(
                    textModel = textModel,
                    ttsModel = ttsModel,
                    availMemBytes = mi.availMem,
                    totalMemBytes = mi.totalMem,
                    lowMemory = mi.lowMemory,
                )
            }
            SlotCard(
                modality = ParkingModality.TTS,
                model = ttsModel,
                emptyLabel = "No speech-out model",
                linkHint = centerSpeaks && ttsModel != null,
                onClick = { onPick(PipelineSlot.TTS) },
                concurrencyBadge = if (ttsConcurrency.mode == org.bindx.chat.audio.PipelineExecutionMode.SERIAL || ttsConcurrency.mode == org.bindx.chat.audio.PipelineExecutionMode.PARALLEL) {
                    {
                        PipelineExecutionBadge(decision = ttsConcurrency)
                    }
                } else {
                    null
                },
                line2Extra = if (ttsModel != null && !SpeechInCatalog.isPlatformRow(ttsModel) && onTtsOptions != null) {
                    {
                        PipelineOptionsChip(Color(0xFF4DD0A7)) { onTtsOptions(ttsModel) }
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
        Spacer(Modifier.height(8.dp))
    }
}

internal fun pickListKeys(model: ModelOption) = org.bindx.runtime.common.ui.ModelListKeys(
    org.bindx.runtime.common.ui.ModalityTags.of(model.modality, model.modalitiesCsv),
    model.name,
    model.sizeBytes,
    model.format.ifBlank { "GGUF" },
    org.bindx.runtime.common.ui.detectHardwareBackendTags(model.id, model.modality, model.format.ifBlank { "GGUF" }, model.acceleration),
    model.tier,
    org.bindx.runtime.common.ui.resolveDefaultCurrentAccel(model.id, model.modality, model.format.ifBlank { "GGUF" }, model.acceleration),
    isWebApi = model.isCloud,
    webApiConnected = model.isCloud && org.bindx.runtime.common.ui.webApiLivenessSucceeded(model.isAvailable, model.classificationError),
    canCallTools = org.bindx.runtime.common.ui.ToolCallCapability.publish(
        model.canCallTools,
        model.format.ifBlank { "GGUF" },
        "",
        model.isCloud,
    ),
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

internal fun filterPickList(
    models: List<ModelOption>,
    state: org.bindx.runtime.common.ui.ModalityListState,
    availableModalities: List<org.bindx.runtime.common.ui.ModalityFilter>? = null,
): List<ModelOption> {
    val (platform, installed) = models.partition { SpeechInCatalog.isPlatformRow(it) }
    val namedPlatform = platform.filter { model ->
        val keys = pickListKeys(model)
        org.bindx.runtime.common.ui.matchesNameQuery(keys.nameHaystack(), state.nameQuery) &&
            org.bindx.runtime.common.ui.matchesOriginCycle(state.origin, keys.isWebApi, keys.webApiConnected)
    }
    return namedPlatform + org.bindx.runtime.common.ui.filterAndSortModels(installed, state, ::pickListKeys, availableModalities)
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
    val spoke = LocalSpokeColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            color = spoke.textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onBack) {
            Text("Back", color = spoke.textSecondary, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = LocalSpokeColors.current.textMuted,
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
    activeModalities: Set<ParkingModality>? = null,
    concurrencyBadge: @Composable (() -> Unit)? = null,
    line1Extra: @Composable (() -> Unit)? = null,
    line2Extra: @Composable (() -> Unit)? = null,
    below: @Composable (() -> Unit)? = null,
) {
    val isChecking = model?.classificationError?.startsWith("Connectivity check", ignoreCase = true) == true
    val isDisconnected = model != null && (!model.isAvailable || model.classificationError != null) && !isChecking
    val hint: @Composable (() -> Unit)? = if (linkHint) {
        {
            Text(
                text = "Use multimodal link?",
                color = LocalSpokeColors.current.accentAmber,
                fontSize = 11.sp,
                fontStyle = FontStyle.Italic,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    } else {
        null
    }
    val effectiveLine2Note: (@Composable () -> Unit)? = concurrencyBadge
    val effectiveBelow: (@Composable () -> Unit)? = when {
        hint != null && below != null -> {
            {
                Spacer(Modifier.height(4.dp))
                hint()
                below()
            }
        }

        hint != null -> {
            {
                Spacer(Modifier.height(4.dp))
                hint()
            }
        }

        else -> below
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
            below = effectiveBelow,
        )
        return
    }
    SpokeModelCard(
        model = model,
        isSelected = true,
        onClick = onClick,
        activeModality = modality,
        activeModalities = activeModalities,
        outlineColor = when {
            isDisconnected -> Color(0xFFFF5252)
            isChecking -> Color(0xFFFFB74D)
            else -> modality.tint
        },
        line1Extra = line1Extra,
        line2Note = effectiveLine2Note,
        line2Extra = line2Extra,
        below = effectiveBelow,
    )
}

private fun adaptSlotTintForLight(tint: Color, isDark: Boolean): Color {
    if (isDark) return tint
    return when (tint) {
        Color(0xFFFFB74D) -> Color(0xFFD97706)
        Color(0xFFB39DDB) -> Color(0xFF7C3AED)
        Color(0xFF64B5F6) -> Color(0xFF2563EB)
        Color(0xFF4DD0A7) -> Color(0xFF059669)
        Color(0xFFF06292) -> Color(0xFFDB2777)
        else -> {
            val lum = tint.luminance()
            if (lum > 0.45f) Color(tint.red * 0.65f, tint.green * 0.65f, tint.blue * 0.65f, 1f) else tint
        }
    }
}

@Composable
private fun PipelineOptionsChip(tint: Color, onClick: () -> Unit) {
    val spoke = LocalSpokeColors.current
    val resolvedTint = adaptSlotTintForLight(tint, spoke.isDark)
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (spoke.isDark) spoke.surfaceChip else Color(0xFFE8EEF5),
        border = BorderStroke(1.dp, resolvedTint),
        modifier = Modifier
            .size(30.dp)
            .clickable { onClick() },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize(),
        ) {
            Icon(
                Icons.Default.Tune,
                contentDescription = "Options",
                tint = resolvedTint,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun IntegratedRow(
    modality: ParkingModality,
    label: String,
    onOptions: (() -> Unit)? = null,
    onDecouple: () -> Unit,
) {
    val spoke = LocalSpokeColors.current
    val iconTint = adaptSlotTintForLight(modality.tint, spoke.isDark)
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(modality.iconRes),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(text = label, color = spoke.textPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
        if (onOptions != null) {
            PipelineOptionsChip(if (spoke.isDark) spoke.accentGreen else Color(0xFF4DD0A7), onOptions)
            Spacer(Modifier.width(8.dp))
        }
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = if (spoke.isDark) spoke.surfaceChip else Color(0xFFE8EEF5),
            border = BorderStroke(1.dp, iconTint),
            modifier = Modifier
                .height(30.dp)
                .clickable { onDecouple() },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Decouple",
                    color = iconTint,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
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
    activeModality: ParkingModality? = null,
    referenceTextModel: ModelOption? = null,
    selectedTtsModelId: String? = null,
    selectedSttModelId: String? = null,
    selectedVisionModelId: String? = null,
    sttLinked: Boolean = false,
    visionLinked: Boolean = false,
    speechLinked: Boolean = false,
) {
    BackHandler(onBack = onDismiss)
    val spoke = LocalSpokeColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(spoke.surfaceSheet)
            .windowInsetsPadding(WindowInsets.systemBars)
            .verticalScrollWithIndicator(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val filterState = org.bindx.runtime.common.ui.rememberModalityListState()
        val keyedModels = remember(models) { models.map(::pickListKeys) }
        val available = remember(keyedModels) {
            org.bindx.runtime.common.ui.availableModalityFiltersOf(keyedModels)
        }
        val isTtsPicker = activeModality == ParkingModality.TTS || title.equals("Speech out", ignoreCase = true)
        val isSttPicker = activeModality == ParkingModality.STT || title.equals("Speech in", ignoreCase = true)
        val isVisionPicker = activeModality == ParkingModality.VISION || title.equals("Vision", ignoreCase = true)
        val isTextPicker = activeModality == ParkingModality.TEXT || title.equals("Text engine", ignoreCase = true) || title.equals("Text & reasoning", ignoreCase = true)
        val availableFilters = when {
            isSttPicker -> available.filter { it == org.bindx.runtime.common.ui.ModalityFilter.ALL || it == org.bindx.runtime.common.ui.ModalityFilter.MULTIMODAL || it == org.bindx.runtime.common.ui.ModalityFilter.STT || it == org.bindx.runtime.common.ui.ModalityFilter.TOOLS }
            isTtsPicker -> available.filter { it == org.bindx.runtime.common.ui.ModalityFilter.ALL || it == org.bindx.runtime.common.ui.ModalityFilter.MULTIMODAL || it == org.bindx.runtime.common.ui.ModalityFilter.TTS || it == org.bindx.runtime.common.ui.ModalityFilter.TOOLS }
            isVisionPicker -> available.filter { it == org.bindx.runtime.common.ui.ModalityFilter.ALL || it == org.bindx.runtime.common.ui.ModalityFilter.MULTIMODAL || it == org.bindx.runtime.common.ui.ModalityFilter.VISION || it == org.bindx.runtime.common.ui.ModalityFilter.TOOLS }
            else -> available
        }
        val shownModels = filterPickList(models, filterState, availableFilters)
        ScreenHeader(
            title = org.bindx.runtime.common.ui.formatModelListCount(
                title,
                models.size,
                shownModels.size,
                filterState.nameQuery,
                filterState.hasNarrowingChip(),
                filterState.isOriginNarrowed(),
            ),
            onBack = onDismiss,
        )
        if (models.isEmpty()) {
            Text("Nothing installed for this slot.", color = spoke.textMuted, fontSize = 13.sp)
        }
        // EPIC_MULTIMODAL_UX: same modality filter / sort bar as the Hub (shown from 4 models up).
        val pickListOpenedAt = remember { System.currentTimeMillis() }
        org.bindx.runtime.common.ui.ModalityFilterBar(
            state = filterState,
            available = available,
            modelCount = models.size,
            shownCount = shownModels.size,
            originNarrowed = filterState.isOriginNarrowed(),
            keyedModels = keyedModels,
        )
        val pickListContext = androidx.compose.ui.platform.LocalContext.current
        val pickListMemInfo = if (isTtsPicker && referenceTextModel != null) {
            val am = pickListContext.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val mi = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            mi
        } else {
            null
        }
        shownModels.forEach { model ->
            val isCurrentTextModel = referenceTextModel != null && model.id == referenceTextModel.id
            val candidateActiveModalities: Set<ParkingModality>? = when {
                isTextPicker -> buildSet {
                    add(ParkingModality.TEXT)
                    val canSpeak = ConversationEngine.canLinkSpeechOut(model) || hasLlmCoupledSpeechOut(model)
                    val wouldCoupleTts = canSpeak && ConversationEngine.linksSpeechOut(model, selectedTtsModelId, speechLinked)
                    if (wouldCoupleTts) add(ParkingModality.TTS)

                    val canHear = ConversationEngine.canLinkSpeechIn(model)
                    val wouldCoupleStt = canHear && (sttLinked || (selectedSttModelId != null && (selectedSttModelId.equals(model.id, ignoreCase = true) || selectedSttModelId.equals(model.name, ignoreCase = true))))
                    if (wouldCoupleStt) add(ParkingModality.STT)

                    val canSee = ConversationEngine.seesImages(model)
                    val wouldCoupleVision = canSee && (visionLinked || (selectedVisionModelId != null && (selectedVisionModelId.equals(model.id, ignoreCase = true) || selectedVisionModelId.equals(model.name, ignoreCase = true))))
                    if (wouldCoupleVision) add(ParkingModality.VISION)
                }

                isCurrentTextModel -> buildSet {
                    add(ParkingModality.TEXT)
                    if (isSttPicker || (sttLinked && ConversationEngine.canLinkSpeechIn(referenceTextModel))) {
                        add(ParkingModality.STT)
                    }
                    if (isTtsPicker || (speechLinked && ConversationEngine.canLinkSpeechOut(referenceTextModel))) {
                        add(ParkingModality.TTS)
                    }
                    if (activeModality == ParkingModality.VISION || (visionLinked && ConversationEngine.seesImages(referenceTextModel))) {
                        add(ParkingModality.VISION)
                    }
                }

                else -> null
            }
            val ttsConcurrency = if (isTtsPicker && referenceTextModel != null && pickListMemInfo != null) {
                org.bindx.chat.audio.PipelineConcurrencyGovernor.evaluate(
                    textModel = referenceTextModel,
                    ttsModel = model,
                    availMemBytes = pickListMemInfo.availMem,
                    totalMemBytes = pickListMemInfo.totalMem,
                    lowMemory = pickListMemInfo.lowMemory,
                )
            } else {
                null
            }
            val sttConcurrency = if (isSttPicker && referenceTextModel != null) {
                org.bindx.chat.audio.PipelineConcurrencyGovernor.evaluateStt(
                    textModel = referenceTextModel,
                    sttModel = model,
                )
            } else {
                null
            }
            val visionConcurrency = if (isVisionPicker && referenceTextModel != null) {
                org.bindx.chat.audio.PipelineConcurrencyGovernor.evaluateVision(
                    textModel = referenceTextModel,
                    visionModel = model,
                )
            } else {
                null
            }
            val selected = TextModelPick.rowSelected(model, selectedId, models)
            val included = includedModelId != null && model.id == includedModelId
            val concurrencyBadge: (@Composable () -> Unit)? = when {
                ttsConcurrency?.mode == org.bindx.chat.audio.PipelineExecutionMode.SERIAL || ttsConcurrency?.mode == org.bindx.chat.audio.PipelineExecutionMode.PARALLEL -> {
                    { PipelineExecutionBadge(ttsConcurrency) }
                }

                sttConcurrency?.mode == org.bindx.chat.audio.PipelineExecutionMode.SERIAL -> {
                    { PipelineExecutionBadge(sttConcurrency) }
                }

                visionConcurrency?.mode == org.bindx.chat.audio.PipelineExecutionMode.SERIAL -> {
                    { PipelineExecutionBadge(visionConcurrency) }
                }

                else -> null
            }
            SpokeModelCard(
                model = model,
                isSelected = selected,
                activeModality = if (isTextPicker || isCurrentTextModel) null else activeModality,
                activeModalities = candidateActiveModalities,
                outlineColor = outlineColor,
                line2Note = concurrencyBadge,
                detailOverride = if (included) {
                    ConversationEngine.includedModalityDetail(model.contextWindow)
                } else {
                    null
                },
                detailColor = if (included) outlineColor else Color(0xFFAAAAAA),
                detailFontWeight = if (included) FontWeight.SemiBold else FontWeight.Normal,
                onClick = {
                    if (System.currentTimeMillis() - pickListOpenedAt >= 250L) {
                        onSelect(model)
                    }
                },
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
            .background(LocalSpokeColors.current.surfaceSheet)
            .windowInsetsPadding(WindowInsets.systemBars)
            .verticalScrollWithIndicator(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ScreenHeader(title = "Speech in", onBack = onDismiss)
        if (included != null) {
            SectionLabel("Included with text engine")
            SpokeModelCard(
                model = included,
                isSelected = selectedId == included.id,
                activeModality = ParkingModality.STT,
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
                    activeModality = ParkingModality.STT,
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
                    activeModality = ParkingModality.STT,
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
