package org.bindx.runtime.ui.models

import android.content.Context
import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import kotlin.math.roundToInt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.common.ModalityFavorites
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.TtsOptionsContent
import org.bindx.runtime.common.ui.TtsOptionsPrefs
import org.bindx.runtime.common.ui.TtsRuleOptions
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.AccelerationPreference
import org.bindx.runtime.engine.HardwareAssetMatrix
import org.bindx.runtime.engine.LlamaGpuSupport
import org.bindx.runtime.engine.LoadAccelerator
import org.bindx.runtime.engine.OptimizationTier
import org.bindx.runtime.storage.Lfm3DepthManifest
import org.bindx.runtime.storage.LiteRtModelCache
import org.bindx.runtime.storage.LiteRtPeakCache
import org.bindx.runtime.storage.ModelFileDigest
import org.bindx.runtime.storage.ModelOrigin
import org.bindx.runtime.storage.ModelWeightHeader
import org.bindx.runtime.storage.SafModelLoader

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ModelTuningSheet(
    app: BindXApplication,
    model: LocalModelEntity,
    focusControl: String? = null,
    onDismiss: () -> Unit,
    onRename: ((LocalModelEntity) -> Unit)? = null,
    onDelete: ((LocalModelEntity) -> Unit)? = null,
    onToggleEnabled: ((LocalModelEntity, Boolean) -> Unit)? = null,
) {
    val context = LocalContext.current
    val isCloud = model.isCloud || model.fileUriString.startsWith("webapi://")
    val detectedCanThink by produceState<Boolean?>(initialValue = null, model.modelId, model.fileUriString, isCloud) {
        value = withContext(Dispatchers.IO) {
            org.bindx.runtime.storage.localModelCanThink(context, model)
        }
    }
    var hasProbedCanThink by remember(model.modelId) { mutableStateOf(false) }
    var probedCanThink by remember(model.modelId) { mutableStateOf<Boolean?>(null) }
    val canThink: Boolean? = if (hasProbedCanThink) probedCanThink else detectedCanThink
    val detectedCanCallTools by produceState<Boolean?>(initialValue = null, model.modelId, model.fileUriString, isCloud) {
        value = withContext(Dispatchers.IO) {
            org.bindx.runtime.storage.detectedLocalModelCanCallTools(context, model)
        }
    }
    LaunchedEffect(model.modelId) {
        if (!isCloud) {
            ModelFileDigest.schedule(app, listOf(model))
        }
    }
    val prefs = ModelTuningPrefs.prefs(app)
    var canCallToolsOverride by remember(model.modelId) {
        mutableStateOf(ModelTuningPrefs.canCallToolsOverride(prefs, model.modelId))
    }
    var loopGuardMode by remember(model.modelId) {
        mutableStateOf(ModelTuningPrefs.resolveLoopGuard(prefs, model.modelId))
    }
    val favoriteTags = remember(model.modelId, model.modality, model.modalitiesCsv) {
        ModalityTags.of(model.modality, model.modalitiesCsv)
    }
    val favoriteSource = remember(model.modelId, model.fileUriString, isCloud) {
        ModalityFavorites.sourceKey(model.modelId, model.fileUriString, isCloud)
    }
    var favoriteBook by remember(model.modelId) { mutableStateOf(ModalityFavoriteStore.read(prefs)) }
    var favoriteDialog by remember(model.modelId) { mutableStateOf(false) }
    val favoriteChecked = favoriteTags.filter { favoriteBook.modelId(it, favoriteSource) == model.modelId }.toSet()
    val onFavoriteClick: () -> Unit = {
        when {
            favoriteTags.isEmpty() -> Unit
            favoriteTags.size == 1 -> {
                val tag = favoriteTags.first()
                val next = if (tag in favoriteChecked) {
                    favoriteBook.clear(tag, favoriteSource)
                } else {
                    favoriteBook.set(tag, favoriteSource, model.modelId)
                }
                ModalityFavoriteStore.write(prefs, next)
                favoriteBook = next
            }
            else -> favoriteDialog = true
        }
    }
    val deviceDefaultThreads = remember { defaultCpuThreads() }
    val maxThreads = remember { Runtime.getRuntime().availableProcessors().coerceAtLeast(1) }

    var selectedModality by remember {
        mutableStateOf(if (Modality.isUsable(model.modality)) model.modality else "")
    }
    var isModelEnabled by remember(model.modelId, model.isAvailable) {
        mutableStateOf(model.isAvailable)
    }
    var modalityMenuExpanded by remember { mutableStateOf(false) }
    val apiCsvTokens = remember(model.modalitiesCsv) {
        model.modalitiesCsv.split(',', ';', '|').map { it.trim().uppercase() }
    }
    var apiVision by remember(model.modelId) {
        mutableStateOf(apiCsvTokens.any { it.startsWith("IMAGE") || it.startsWith("VISION") } || model.modality == Modality.VISION)
    }
    var apiAudio by remember(model.modelId) {
        mutableStateOf(apiCsvTokens.any { it.startsWith("AUDIO") || it.startsWith("STT") } || model.modality == Modality.STT)
    }
    var apiTts by remember(model.modelId) {
        mutableStateOf(apiCsvTokens.any { it.startsWith("TTS") || it.startsWith("TEXT_TO_SPEECH") } || model.modality == Modality.TTS)
    }
    val unclassified = !Modality.isUsable(model.modality)

    val cloudContextMax = if (isCloud) {
        maxOf(TEXT_CONTEXT_TYPED_MAX, model.contextWindow).coerceAtMost(CLOUD_CONTEXT_MAX)
    } else {
        TEXT_CONTEXT_TYPED_MAX
    }
    val presetModality = selectedModality.ifBlank { model.modality }
    val linearContext = usesLinearContextSlider(presetModality)
    val (contextSteps, recommendedContext) = remember(presetModality, model.contextWindow, model.hasSidecar, cloudContextMax) {
        contextPresetsForModality(presetModality, model.contextWindow, model.hasSidecar, maxBound = cloudContextMax)
    }
    val savedContextRaw = if (prefs.contains(ModelTuningPrefs.ctxKey(model.modelId))) {
        prefs.getInt(ModelTuningPrefs.ctxKey(model.modelId), recommendedContext)
    } else {
        recommendedContext
    }
    val initialContext = initialContextSelection(linearContext, savedContextRaw, contextSteps, maxBound = cloudContextMax)

    val savedThreads = if (prefs.contains(ModelTuningPrefs.threadsKey(model.modelId))) {
        prefs.getInt(ModelTuningPrefs.threadsKey(model.modelId), deviceDefaultThreads)
            .coerceIn(1, maxThreads)
    } else {
        deviceDefaultThreads.coerceIn(1, maxThreads)
    }

    val scope = rememberCoroutineScope()

    var contextSize by remember(model.modelId, linearContext, contextSteps) {
        mutableIntStateOf(initialContext)
    }
    var threadCount by remember { mutableFloatStateOf(savedThreads.toFloat()) }

    val isTextLikeSampling = remember(selectedModality, model.modality) {
        val m = selectedModality.ifBlank { model.modality }.uppercase()
        m == Modality.TEXT_LLM || m == Modality.VISION || m.isBlank()
    }

    val isTextToImage = remember(selectedModality, model.modality) {
        val m = selectedModality.ifBlank { model.modality }.uppercase()
        m == Modality.TEXT_TO_IMAGE
    }

    val isVision = remember(selectedModality, model.modality, model.modalitiesCsv) {
        val m = selectedModality.ifBlank { model.modality }.uppercase()
        m == Modality.VISION || model.modalitiesCsv.split(',', ';', '|').any { it.trim().uppercase() == Modality.VISION }
    }

    val isPhononModelPack = remember(model.modelId, model.fileUriString) {
        org.bindx.runtime.engine.PhononTtsEngine.isPhononModel(
            model.modelId,
            runCatching { android.net.Uri.parse(model.fileUriString) }.getOrNull(),
        )
    }

    val isTts = remember(selectedModality, model.modality, isPhononModelPack) {
        val m = selectedModality.ifBlank { model.modality }.uppercase()
        m == Modality.TTS || m == "TEXT_TO_SPEECH" || isPhononModelPack
    }
    var ttsOptions by remember(model.modelId) {
        mutableStateOf(TtsOptionsPrefs.load(app, model.modelId))
    }

    val globalVisionMaxEdge = remember { ModelTuningPrefs.resolveGlobalVisionMaxEdge(prefs) }
    val globalVisionTokenBudget = remember { ModelTuningPrefs.resolveGlobalVisionTokenBudget(prefs) }

    var visionGeometry by remember(model.modelId) {
        mutableStateOf<org.bindx.runtime.storage.GgufVisionCaps.VisionGeometry?>(null)
    }
    LaunchedEffect(model.modelId, isVision) {
        if (isVision) {
            visionGeometry = withContext(Dispatchers.IO) {
                org.bindx.runtime.storage.GgufVisionCaps.inspect(app, model)
            }
        }
    }

    var visionMaxEdge by remember {
        mutableIntStateOf(
            prefs.getInt(ModelTuningPrefs.visionMaxEdgeKey(model.modelId), globalVisionMaxEdge),
        )
    }
    var visionMaxEdgeImportant by remember {
        mutableStateOf(
            prefs.getBoolean(ModelTuningPrefs.visionMaxEdgeImportantKey(model.modelId), false),
        )
    }
    var visionTokenBudget by remember(model.modelId) {
        mutableIntStateOf(
            prefs.getInt(ModelTuningPrefs.visionTokenBudgetKey(model.modelId), globalVisionTokenBudget),
        )
    }
    var visionTokenBudgetImportant by remember(model.modelId) {
        mutableStateOf(
            prefs.getBoolean(ModelTuningPrefs.visionTokenBudgetImportantKey(model.modelId), false),
        )
    }

    val defaultSteps = ModelTuningPrefs.defaultStepsForModel(model.modelId)
    val defaultCfg = ModelTuningPrefs.defaultCfgForModel(model.modelId)

    val savedSteps = if (prefs.contains(ModelTuningPrefs.diffusionStepsKey(model.modelId))) {
        prefs.getInt(ModelTuningPrefs.diffusionStepsKey(model.modelId), defaultSteps)
            .coerceIn(ModelTuningPrefs.DIFFUSION_STEPS_MIN, ModelTuningPrefs.DIFFUSION_STEPS_MAX)
    } else {
        defaultSteps
    }
    val savedCfg = if (prefs.contains(ModelTuningPrefs.diffusionCfgKey(model.modelId))) {
        prefs.getFloat(ModelTuningPrefs.diffusionCfgKey(model.modelId), defaultCfg)
            .coerceIn(ModelTuningPrefs.DIFFUSION_CFG_MIN, ModelTuningPrefs.DIFFUSION_CFG_MAX)
    } else {
        defaultCfg
    }
    val savedSeed = if (prefs.contains(ModelTuningPrefs.diffusionSeedKey(model.modelId))) {
        prefs.getLong(ModelTuningPrefs.diffusionSeedKey(model.modelId), ModelTuningPrefs.DEFAULT_DIFFUSION_SEED)
    } else {
        ModelTuningPrefs.DEFAULT_DIFFUSION_SEED
    }
    val savedNeg = if (prefs.contains(ModelTuningPrefs.negativePromptKey(model.modelId))) {
        prefs.getString(ModelTuningPrefs.negativePromptKey(model.modelId), ModelTuningPrefs.DEFAULT_NEGATIVE_PROMPT)
            ?: ModelTuningPrefs.DEFAULT_NEGATIVE_PROMPT
    } else {
        ModelTuningPrefs.DEFAULT_NEGATIVE_PROMPT
    }

    var diffusionSteps by remember { mutableFloatStateOf(savedSteps.toFloat()) }
    var diffusionCfg by remember { mutableFloatStateOf(savedCfg) }
    var diffusionSeed by remember { mutableLongStateOf(savedSeed) }
    var negativePrompt by remember { mutableStateOf(savedNeg) }
    var stepsImportant by remember {
        mutableStateOf(prefs.getBoolean(ModelTuningPrefs.diffusionStepsImportantKey(model.modelId), false))
    }
    var cfgImportant by remember {
        mutableStateOf(prefs.getBoolean(ModelTuningPrefs.diffusionCfgImportantKey(model.modelId), false))
    }
    var seedImportant by remember {
        mutableStateOf(prefs.getBoolean(ModelTuningPrefs.diffusionSeedImportantKey(model.modelId), false))
    }
    var negativeImportant by remember {
        mutableStateOf(prefs.getBoolean(ModelTuningPrefs.negativePromptImportantKey(model.modelId), false))
    }
    var inspectAllSteps by remember {
        mutableStateOf(prefs.getBoolean(ModelTuningPrefs.inspectAllStepsKey(model.modelId), false))
    }

    val maxTokensCeiling = remember(model.modelId, isCloud) {
        if (isCloud) ModelTuningPrefs.maxTokensUpperBound(model.modelId) else ModelTuningPrefs.MAX_TOKENS_MAX
    }
    val savedMaxTokens = if (prefs.contains(ModelTuningPrefs.maxTokensKey(model.modelId))) {
        prefs.getInt(ModelTuningPrefs.maxTokensKey(model.modelId), ModelTuningPrefs.DEFAULT_MAX_TOKENS)
            .coerceIn(ModelTuningPrefs.MAX_TOKENS_MIN, maxTokensCeiling)
    } else {
        ModelTuningPrefs.DEFAULT_MAX_TOKENS
    }
    // The model's own sampling (GGUF general.sampling.*) is the default when the hub has none saved.
    val defaultTopK = model.defaultTopK?.coerceIn(ModelTuningPrefs.TOP_K_MIN, ModelTuningPrefs.TOP_K_MAX) ?: ModelTuningPrefs.DEFAULT_TOP_K
    val defaultTemperature =
        model.defaultTemperature?.coerceIn(ModelTuningPrefs.TEMP_MIN, ModelTuningPrefs.TEMP_MAX) ?: ModelTuningPrefs.DEFAULT_TEMPERATURE
    val savedTopK = if (prefs.contains(ModelTuningPrefs.topKKey(model.modelId))) {
        prefs.getInt(ModelTuningPrefs.topKKey(model.modelId), ModelTuningPrefs.DEFAULT_TOP_K)
            .coerceIn(ModelTuningPrefs.TOP_K_MIN, ModelTuningPrefs.TOP_K_MAX)
    } else {
        defaultTopK
    }
    val savedTopP = if (prefs.contains(ModelTuningPrefs.topPKey(model.modelId))) {
        prefs.getFloat(ModelTuningPrefs.topPKey(model.modelId), ModelTuningPrefs.DEFAULT_TOP_P)
            .coerceIn(0f, 1f)
    } else {
        ModelTuningPrefs.DEFAULT_TOP_P
    }
    val savedTemp = if (prefs.contains(ModelTuningPrefs.tempKey(model.modelId))) {
        prefs.getFloat(ModelTuningPrefs.tempKey(model.modelId), ModelTuningPrefs.DEFAULT_TEMPERATURE)
            .coerceIn(ModelTuningPrefs.TEMP_MIN, ModelTuningPrefs.TEMP_MAX)
    } else {
        defaultTemperature
    }
    val supportedEfforts = remember(model.modelId, isCloud) {
        if (isCloud) org.bindx.runtime.cloud.CloudGatewayBridge.supportedReasoningEffortsFor(model.modelId) else emptyList()
    }
    val supportedTiers = remember(supportedEfforts) {
        supportedEfforts.mapNotNull { ThinkingTier.fromStored(it) }
    }
    if (supportedEfforts.isNotEmpty()) {
        ModelTuningPrefs.reconcileSupportedReasoningEfforts(prefs, model.modelId, supportedEfforts)
    }
    val savedThinking = ModelTuningPrefs.loadThinkingChoice(prefs, model.modelId)
    val initialThinkingTier = if (supportedTiers.isNotEmpty() && savedThinking.tier !in supportedTiers) {
        supportedTiers.first()
    } else {
        savedThinking.tier
    }

    var maxTokens by remember { mutableFloatStateOf(savedMaxTokens.toFloat()) }
    var topK by remember { mutableFloatStateOf(savedTopK.toFloat()) }
    var topP by remember { mutableFloatStateOf(savedTopP) }
    var temperature by remember { mutableFloatStateOf(savedTemp) }
    var thinkingTier by remember { mutableStateOf(initialThinkingTier) }
    var thinkingCustom by remember { mutableIntStateOf(savedThinking.customTokens) }
    var maxTokensImportant by remember {
        mutableStateOf(prefs.getBoolean(ModelTuningPrefs.maxTokensImportantKey(model.modelId), false))
    }
    var temperatureImportant by remember {
        mutableStateOf(prefs.getBoolean(ModelTuningPrefs.tempImportantKey(model.modelId), false))
    }
    var maxThoughtTokensImportant by remember {
        mutableStateOf(prefs.getBoolean(ModelTuningPrefs.maxThoughtTokensImportantKey(model.modelId), false))
    }
    val modelFormat = remember(model.fileUriString, model.modality) {
        detectModelFormat(model.fileUriString, model.modality)
    }
    // GGUF GPU = an OpenCL device registered by the native llama.cpp build on this phone.
    val ggufGpuAvailable = remember(modelFormat) {
        modelFormat.equals("GGUF", ignoreCase = true) && LlamaGpuSupport.isAvailable()
    }
    val savedAccel = remember(model.modelId) {
        ModelTuningPrefs.resolveAccelerationPreference(prefs, model.modelId)
    }
    var selectedAccel by remember(model.modelId, modelFormat) {
        mutableStateOf(clampAccelerationForFormat(savedAccel, modelFormat, ggufGpuAvailable))
    }
    var selectedVisionAccel by remember(model.modelId, modelFormat) {
        mutableStateOf(
            ModelTuningPrefs.resolveVisionAccelerationPreference(prefs, model.modelId, modelFormat, ggufGpuAvailable),
        )
    }
    val hasPairedMtp = !model.pairedDraftModelUriString.isNullOrBlank() &&
        modelFormat.equals("GGUF", ignoreCase = true)
    var mtpDraftFollowsAccel by remember(model.modelId) {
        mutableStateOf(!prefs.contains(ModelTuningPrefs.mtpDraftKey(model.modelId)))
    }
    var mtpDraft by remember(model.modelId) {
        mutableStateOf(
            ModelTuningPrefs.resolveMtpDraft(prefs, model.modelId, selectedAccel, model.pairedDraftModelUriString),
        )
    }
    LaunchedEffect(selectedAccel, mtpDraftFollowsAccel) {
        if (mtpDraftFollowsAccel) {
            mtpDraft = ModelTuningPrefs.mtpDraftDefault(selectedAccel, model.pairedDraftModelUriString)
        }
    }
    val socModel = remember { HardwareAssetMatrix.getSocModel() }
    val ttsDefault = remember(model.fileUriString, socModel) {
        Lfm3DepthManifest.peek(model.fileUriString, socModel, context)
    }
    val savedTts = remember(model.modelId) { ModelTuningPrefs.ttsBackendOverride(prefs, model.modelId) }
    var selectedTts by remember(model.modelId) {
        mutableStateOf(savedTts ?: "")
    }
    var coreExpanded by remember {
        mutableStateOf(tuningSectionExpandedByDefault(TuningSheetSection.CORE))
    }
    var samplingExpanded by remember {
        mutableStateOf(tuningSectionExpandedByDefault(TuningSheetSection.SAMPLING))
    }
    var hardwareExpanded by remember {
        mutableStateOf(tuningSectionExpandedByDefault(TuningSheetSection.HARDWARE))
    }
    var metadataExpanded by remember(model.modelId) { mutableStateOf(false) }
    var visionResExpanded by remember { mutableStateOf(false) }

    val tuningBudget = remember { readTuningMemoryBudget(app) }
    val accelerator = contextLoadAccelerator(model.fileUriString, selectedAccel)
    val cacheRevision = rememberModelCacheRevision()
    var localCacheOpRevision by remember { mutableIntStateOf(0) }
    val cachedBinaryBytes = remember(model.modelId, model.fileUriString, accelerator, cacheRevision, localCacheOpRevision) {
        val uri = model.fileUriString.lowercase()
        if (!uri.endsWith(".litertlm") && !uri.endsWith(".tflite")) {
            0L
        } else {
            val cache = when (accelerator) {
                LoadAccelerator.CPU -> LiteRtPeakCache.CPU
                LoadAccelerator.NPU -> LiteRtPeakCache.NPU
                else -> LiteRtPeakCache.GPU
            }
            runCatching { LiteRtModelCache.sizeBytes(app, model, cache) }.getOrDefault(0L)
        }
    }
    val unusedCacheBytes = remember(model.modelId, model.fileUriString, accelerator, cacheRevision, localCacheOpRevision) {
        runCatching {
            LiteRtModelCache.unusedCacheSizeBytes(app, model, accelerator)
        }.getOrDefault(0L)
    }
    val ggufIsMoe by androidx.compose.runtime.produceState(
        initialValue = false,
        key1 = model.fileUriString,
        key2 = modelFormat,
    ) {
        value = if (modelFormat == "GGUF") {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                org.bindx.runtime.storage.WeightFileInspector.inspectGgufUri(app, model.fileUriString)?.isMoe == true
            }
        } else {
            false
        }
    }
    var moeStreaming by remember(model.modelId) {
        mutableStateOf(ModelTuningPrefs.resolveMoeStreaming(prefs, model.modelId))
    }
    LaunchedEffect(ggufIsMoe, model.modelId) {
        if (ggufIsMoe && !prefs.contains(ModelTuningPrefs.moeStreamingKey(model.modelId))) {
            moeStreaming = true
        }
    }
    var moeCacheMib by remember(model.modelId) { mutableIntStateOf(ModelTuningPrefs.resolveMoeCacheMib(prefs, model.modelId)) }
    var tfFastMode by remember(model.modelId) { mutableStateOf(ModelTuningPrefs.resolveTfFastMode(prefs, model.modelId)) }
    var tfExpBits by remember(model.modelId) { mutableIntStateOf(ModelTuningPrefs.resolveTfExpBits(prefs, model.modelId)) }
    var tfQ2Pack by remember(model.modelId) { mutableStateOf(ModelTuningPrefs.resolveTfQ2Pack(prefs, model.modelId)) }
    var q2PackBytes by remember(model.modelId) { mutableStateOf(org.bindx.runtime.storage.SafTensorFoldBridge.q2PackSizeBytes(app, model.modelId)) }
    var tfMtpEnabled by remember(model.modelId) { mutableStateOf(ModelTuningPrefs.resolveTfMtp(prefs, model.modelId)) }
    var tfPrefillChunk by remember(model.modelId) { mutableIntStateOf(ModelTuningPrefs.resolveTfPrefillChunk(app, prefs, model.modelId)) }
    val moeCacheBytes = if (modelFormat == "TensorFold" || (moeStreaming && modelFormat == "GGUF")) {
        moeCacheMib * 1024L * 1024L
    } else {
        0L
    }
    val contextBudget = if (linearContext && !isCloud) {
        ContextBudget.assess(
            nCtx = contextSize,
            weightBytes = model.sizeBytes,
            accelerator = accelerator,
            budget = tuningBudget,
            hasProjector = contextHasProjector(model.fileUriString, model.pairedProjectorUriString),
            cachedBinaryBytes = cachedBinaryBytes,
            moeCacheBytes = moeCacheBytes,
        )
    } else {
        null
    }
    val ram = if (contextBudget != null) {
        peakRamEstimate(contextBudget.peak, tuningBudget, contextSize)
    } else {
        estimateModelRam(app, model.sizeBytes, contextSize)
    }
    val lmkdNote = if (linearContext) {
        ModelTuningPrefs.lmkdContext(prefs, model.modelId)?.let {
            ContextBudget.lmkdMessage(it.rejected, it.loaded)
        }
    } else {
        null
    }

    val formatLabel = remember(model.fileUriString, model.modality) {
        detectModelFormat(model.fileUriString, model.modality)
    }
    val missingMeta = remember(model.hasSidecar, model.modality, model.modalitiesCsv, model.contextWindow, model.fileUriString, isCloud) {
        if (isCloud) emptyList() else missingRequiredMetadata(model.hasSidecar, model.modality, model.modalitiesCsv, model.contextWindow, model.fileUriString)
    }
    val isSidecarRequired = !isCloud && (unclassified || missingMeta.isNotEmpty())
    val folderSummary by produceState<org.bindx.runtime.storage.ModelFolderSummary?>(
        initialValue = null,
        model.modelId,
        model.fileUriString,
        model.pairedProjectorUriString,
        model.pairedDraftModelUriString,
        model.hasSidecar,
        isSidecarRequired,
        socModel,
    ) {
        value = withContext(Dispatchers.IO) {
            org.bindx.runtime.storage.ModelFolderInspector.inspect(
                context = app,
                model = model,
                isSidecarRequired = isSidecarRequired,
                socModel = socModel,
            )
        }
    }
    val filePath = SafModelLoader.formatDisplayPath(model.fileUriString)

    val scrollState = rememberScrollState()
    val maxTokensFocused = focusControl == org.bindx.client.BindXClient.TUNE_FOCUS_MAX_TOKENS
    val maxTokensBring = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    var maxTokensHighlight by remember { mutableStateOf(maxTokensFocused) }
    androidx.compose.runtime.LaunchedEffect(maxTokensFocused) {
        if (maxTokensFocused) {
            coreExpanded = true
            kotlinx.coroutines.delay(400)
            maxTokensBring.bringIntoView()
            kotlinx.coroutines.delay(3000)
            maxTokensHighlight = false
        }
    }
    val thinkingFocused = focusControl == org.bindx.client.BindXClient.TUNE_FOCUS_THINKING
    val thinkingBring = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    var thinkingHighlight by remember { mutableStateOf(thinkingFocused) }
    androidx.compose.runtime.LaunchedEffect(thinkingFocused) {
        if (thinkingFocused) {
            coreExpanded = true
            kotlinx.coroutines.delay(400)
            thinkingBring.bringIntoView()
            kotlinx.coroutines.delay(3000)
            thinkingHighlight = false
        }
    }
    val canScrollDown by remember { derivedStateOf { scrollState.canScrollForward } }

    androidx.activity.compose.BackHandler(onBack = onDismiss)
    Surface(
        color = Color(0xFF121212),
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
                val headerSubtitle = if (isCloud) {
                    val provider = if (model.providerName.isNotBlank()) model.providerName else "Web API"
                    val protocol = when (model.apiProtocol) {
                        "OPENAI_CHAT" -> "OpenAI Chat"
                        "OPENAI_RESPONSES" -> "OpenAI Responses"
                        "ANTHROPIC_MESSAGES" -> "Anthropic Messages"
                        "GEMINI" -> "Gemini"
                        else -> model.apiProtocol
                    }
                    if (protocol.isNotBlank()) "$provider • $protocol" else provider
                } else {
                    ""
                }
                ModelTuningHeader(
                    displayName = model.displayName,
                    subtitle = headerSubtitle,
                    enabled = isModelEnabled,
                    onEnabledChange = { checked ->
                        isModelEnabled = checked
                        onToggleEnabled?.invoke(model, checked)
                    },
                    onRename = onRename?.let { rename ->
                        {
                            onDismiss()
                            rename(model)
                        }
                    },
                    onDelete = onDelete?.let { delete ->
                        {
                            onDismiss()
                            delete(model)
                        }
                    },
                    isCloud = isCloud,
                    onFavorite = if (favoriteTags.isEmpty()) null else onFavoriteClick,
                    favoriteSet = favoriteChecked.isNotEmpty(),
                    onOpenDetails = {
                        scope.launch {
                            val digests = ModelFileDigest.digestsFor(app, model)
                            if (!ModelFileDigest.isSettled(app, model)) {
                                ModelFileDigest.schedule(app, listOf(model))
                            }
                            val origin = withContext(Dispatchers.IO) {
                                ModelOrigin.read(app, model.fileUriString)
                            }
                            val opened = BindXClient.openModelDetails(
                                context,
                                model.modelId,
                                digests,
                                displayName = model.displayName,
                                modality = model.modality,
                                tier = model.tier,
                                sizeBytes = model.sizeBytes,
                                format = detectModelFormat(model.fileUriString, model.modality),
                                contextWindow = model.contextWindow,
                                modalitiesCsv = model.modalitiesCsv,
                                hfRepo = origin.hfRepo,
                                downloadUrl = origin.downloadUrl,
                                fileName = origin.fileName.ifBlank { ModelOrigin.leafName(model.fileUriString) },
                            )
                            if (!opened) BindXClient.openManagerInstallPage(context)
                        }
                    },
                )

                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = Color(0xFF333333))
                Spacer(modifier = Modifier.height(12.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScrollWithIndicator(scrollState)
                            .padding(end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // Modality graphic updates immediately when capabilities or selections change.
                        val dynamicModalities = remember(isCloud, selectedModality, model.modality, model.modalitiesCsv, apiVision, apiAudio, apiTts) {
                            if (isCloud) {
                                val list = mutableListOf("TEXT_LLM")
                                if (apiVision) list.add("VISION")
                                if (apiAudio) list.add("STT")
                                if (apiTts) list.add("TTS")
                                if (Modality.isUsable(selectedModality)) {
                                    val canon = org.bindx.runtime.common.ui.ModalityTags.canonical(selectedModality) ?: selectedModality
                                    if (!list.contains(canon)) list.add(0, canon)
                                }
                                org.bindx.runtime.ui.components.resolveDisplayModalities(
                                    primaryModality = selectedModality.ifBlank { model.modality },
                                    modalitiesCsv = list.distinct().joinToString(","),
                                )
                            } else {
                                org.bindx.runtime.ui.components.resolveDisplayModalities(
                                    primaryModality = selectedModality.ifBlank { model.modality },
                                    modalitiesCsv = model.modalitiesCsv.ifBlank { null },
                                )
                            }
                        }
                        if (dynamicModalities.isNotEmpty()) {
                            org.bindx.runtime.ui.components.ModalityFlowGraphic(
                                tags = dynamicModalities,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        val optReport = remember(model.fileUriString, model.hasSidecar, model.modality, selectedAccel) {
                            HardwareAssetMatrix.evaluate(
                                modelUriOrPath = model.fileUriString,
                                hasSidecar = model.hasSidecar,
                                modality = model.modality,
                                preference = selectedAccel,
                            )
                        }
                        val compatibility = optReport.takeIf {
                            !isCloud && it.tier == OptimizationTier.SUB_OPTIMAL_FALLBACK
                        }
                        if (compatibility != null) {
                            ModelCompatibilityNotice(
                                badge = compatibility.badge,
                                message = compatibility.userMessage,
                            )
                        }
                        if (!isCloud) {
                            ModelClassificationNotice(
                                unclassified = unclassified,
                                missingValues = missingMeta,
                                onGenerateSidecar = {
                                    val targetMod = if (Modality.isUsable(selectedModality)) selectedModality else "TEXT_LLM"
                                    val targetCtx = if (contextSize > 0) contextSize else 2048
                                    val res = org.bindx.runtime.storage.SidecarGenerator.generateSidecar(
                                        context = app,
                                        fileUriString = model.fileUriString,
                                        modality = targetMod,
                                        contextWindow = targetCtx,
                                        tier = model.tier,
                                    )
                                    if (res.success) {
                                        Toast.makeText(app, "Sidecar JSON generated. Rescan folder to index.", Toast.LENGTH_LONG).show()
                                    } else {
                                        Toast.makeText(app, "Error generating sidecar: ${res.error}", Toast.LENGTH_LONG).show()
                                    }
                                },
                            )
                        }
                        if (isCloud) {
                            ApiCapabilitiesSection(
                                model = model,
                                selectedModality = selectedModality,
                                onModalityChange = { selectedModality = it },
                                vision = apiVision,
                                onVisionChange = { apiVision = it },
                                audio = apiAudio,
                                onAudioChange = { apiAudio = it },
                                tts = apiTts,
                                onTtsChange = { apiTts = it },
                                app = app,
                                canThink = canThink,
                                onCanThinkProbed = {
                                    hasProbedCanThink = true
                                    probedCanThink = it
                                },
                            )
                        } else {
                            ModelModalityField(
                                selectedModality = selectedModality,
                                expanded = modalityMenuExpanded,
                                onExpandedChange = { modalityMenuExpanded = it },
                                onModalitySelected = { selectedModality = it },
                            )
                        }
                        ModelMetadataCard(
                            modelId = model.modelId,
                            modality = model.modality,
                            modalitiesCsv = model.modalitiesCsv,
                            tier = model.tier,
                            formatLabel = formatLabel,
                            family = model.family,
                            sizeBytes = model.sizeBytes,
                            filePath = filePath,
                            contextWindow = model.contextWindow,
                            folderSummary = folderSummary,
                            isCloud = isCloud,
                            providerName = model.providerName,
                            apiProtocol = model.apiProtocol,
                            expanded = metadataExpanded,
                            onExpandedChange = { metadataExpanded = it },
                        )
                        val sections = tuningSheetSections(
                            textLikeSampling = isTextLikeSampling,
                            textToImage = isTextToImage,
                            tts = isTts,
                        )
                        if (TuningSheetSection.CORE in sections) {
                            TuningSection(
                                title = tuningSectionTitle(TuningSheetSection.CORE),
                                expanded = coreExpanded,
                                onExpandedChange = { coreExpanded = it },
                            ) {
                                if (isTextLikeSampling) {
                                    val geminiMajor = if (isCloud && model.apiProtocol.equals("GEMINI", ignoreCase = true)) {
                                        Regex("""gemini-(\d+)""").find(model.modelId.lowercase())?.groupValues?.get(1)?.toIntOrNull() ?: 0
                                    } else {
                                        0
                                    }
                                    val usesThinkingLevel = geminiMajor >= 3
                                    val supportsXHigh = geminiMajor >= 4
                                    ModelCoreGenerationKnobs(
                                        maxTokens = maxTokens,
                                        onMaxTokensChange = { maxTokens = it },
                                        maxTokensModifier = Modifier
                                            .then(
                                                if (maxTokensHighlight) {
                                                    Modifier
                                                        .border(1.5.dp, Color(0xFFFFB74D), RoundedCornerShape(10.dp))
                                                        .padding(6.dp)
                                                } else {
                                                    Modifier
                                                },
                                            )
                                            .bringIntoViewRequester(maxTokensBring),
                                        thinkingModifier = Modifier
                                            .then(
                                                if (thinkingHighlight) {
                                                    Modifier
                                                        .border(1.5.dp, Color(0xFFFFB74D), RoundedCornerShape(10.dp))
                                                        .padding(6.dp)
                                                } else {
                                                    Modifier
                                                },
                                            )
                                            .bringIntoViewRequester(thinkingBring),
                                        maxTokensImportant = maxTokensImportant,
                                        onMaxTokensImportantChange = { maxTokensImportant = it },
                                        thinkingTier = thinkingTier,
                                        onThinkingTierChange = {
                                            thinkingTier = it
                                            if (!usesThinkingLevel) {
                                                val b = ThinkingBudget.effective(it, contextSize, 0, thinkingCustom)
                                                if (b > 0 && maxTokens < b) maxTokens = b.toFloat()
                                            }
                                        },
                                        thinkingCustom = thinkingCustom,
                                        onThinkingCustomChange = {
                                            thinkingCustom = it
                                            if (!usesThinkingLevel) {
                                                val b = ThinkingBudget.effective(thinkingTier, contextSize, 0, it)
                                                if (b > 0 && maxTokens < b) maxTokens = b.toFloat()
                                            }
                                        },
                                        contextTokens = contextSize,
                                        showThinking = canThink != false,
                                        maxTokensCeiling = maxTokensCeiling,
                                        usesThinkingLevel = usesThinkingLevel,
                                        supportsXHigh = supportsXHigh,
                                        supportedTiers = supportedTiers,
                                        thinkingImportant = maxThoughtTokensImportant,
                                        onThinkingImportantChange = { maxThoughtTokensImportant = it },
                                    )
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    text = "Tool Calling",
                                                    color = Color.White,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                                org.bindx.runtime.common.ui.InfoIconButton(
                                                    title = "Tool Calling",
                                                    infoText = "Overrides whether apps treat this model as tool-capable. Turning it off hides the Tools badge and stops apps from sending tool schemas. Enabling it on a model that cannot handle tools will not grant it that ability — it only shows the badge and allows apps to send tool schemas.",
                                                )
                                            }
                                            Text(
                                                text = when {
                                                    canCallToolsOverride != null -> "Manual override"
                                                    detectedCanCallTools == true -> "Detected from model template"
                                                    else -> "Not detected"
                                                },
                                                fontSize = 11.sp,
                                                color = Color(0xFF9E9E9E),
                                            )
                                        }
                                        CompactSwitch(
                                            checked = canCallToolsOverride ?: (detectedCanCallTools == true),
                                            onCheckedChange = { next ->
                                                canCallToolsOverride = if (next == (detectedCanCallTools == true)) null else next
                                            },
                                        )
                                    }
                                    CompactKnobHeader(
                                        title = "Loop guard",
                                        infoText = "Detects stuck reasoning or output loops and recovers cleanly. If triggered inside thinking, it terminates thinking immediately and adds a brief pause due to KV cache invalidation and re-prefilling before generating the final answer; if triggered in the answer, it stops cleanly.\n\n• Off: No loop detection.\n• Balanced (default): Checks every 16 tokens for 8+ token cycles (3 repeats, or 2 repeats for long 32+ token cycles) plus periodic fuzzy checks. Ignores short stutters and formatting.\n• Strict: Checks every 8 tokens for 6+ token cycles (2 repeats for 16+ token cycles) with tighter fuzzy thresholds to cut off loops sooner.",
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        listOf(
                                            org.bindx.runtime.common.LoopGuardMode.OFF to "Off",
                                            org.bindx.runtime.common.LoopGuardMode.BALANCED to "Balanced",
                                            org.bindx.runtime.common.LoopGuardMode.STRICT to "Strict",
                                        ).forEach { (mode, label) ->
                                            FilterChip(
                                                selected = loopGuardMode == mode,
                                                onClick = { loopGuardMode = mode },
                                                label = { Text(label) },
                                            )
                                        }
                                    }
                                }
                                if (isTextToImage) {
                                    ModelDiffusionKnobs(
                                        steps = diffusionSteps,
                                        onStepsChange = { diffusionSteps = it },
                                        stepsImportant = stepsImportant,
                                        onStepsImportantChange = { stepsImportant = it },
                                        cfgScale = diffusionCfg,
                                        onCfgScaleChange = { diffusionCfg = it },
                                        cfgImportant = cfgImportant,
                                        onCfgImportantChange = { cfgImportant = it },
                                        seed = diffusionSeed,
                                        onSeedChange = { diffusionSeed = it },
                                        seedImportant = seedImportant,
                                        onSeedImportantChange = { seedImportant = it },
                                        negativePrompt = negativePrompt,
                                        onNegativePromptChange = { negativePrompt = it },
                                        negativeImportant = negativeImportant,
                                        onNegativeImportantChange = { negativeImportant = it },
                                        inspectAllSteps = inspectAllSteps,
                                        onInspectAllStepsChange = { inspectAllSteps = it },
                                        defaultSteps = defaultSteps,
                                        defaultCfg = defaultCfg,
                                    )
                                }
                                if (isTts) {
                                    val availableVoices = remember(model.modelId) {
                                        val discovered = org.bindx.runtime.storage.ManifestPackGrouper.getOrResolveVoices(model.modelId, model.fileUriString, context)
                                        val rawVoices = discovered.ifEmpty {
                                            if (org.bindx.runtime.service.SpeechOutGate.speaksThroughLlama(model)) {
                                                org.bindx.runtime.engine.worker.Lfm3Voice.PICKER_LABELS
                                            } else {
                                                emptyList()
                                            }
                                        }
                                        org.bindx.runtime.common.ui.VoiceNames.normalizeAndGroup(rawVoices)
                                    }
                                    TtsOptionsContent(
                                        options = ttsOptions,
                                        onOptionsChanged = { ttsOptions = it },
                                        availableVoicePrompts = availableVoices,
                                        isPhononModel = isPhononModelPack,
                                        supportsMixedAudio = org.bindx.runtime.service.SpeechOutGate.speaksThroughLlama(model),
                                    )
                                }
                            }
                        }
                        if (TuningSheetSection.SAMPLING in sections) {
                            TuningSection(
                                title = tuningSectionTitle(TuningSheetSection.SAMPLING),
                                expanded = samplingExpanded,
                                onExpandedChange = { samplingExpanded = it },
                            ) {
                                ModelSamplingParameterKnobs(
                                    temperature = temperature,
                                    onTemperatureChange = { temperature = it },
                                    temperatureImportant = temperatureImportant,
                                    onTemperatureImportantChange = { temperatureImportant = it },
                                    topK = topK,
                                    onTopKChange = { topK = it },
                                    defaultTemperature = defaultTemperature,
                                    defaultTopK = defaultTopK,
                                    defaultsFromModel = model.defaultTemperature != null || model.defaultTopK != null,
                                    topP = topP,
                                    onTopPChange = { topP = it },
                                    showTopK = apiProtocolSupportsTopK(model.apiProtocol),
                                )
                            }
                        }
                        if (TuningSheetSection.HARDWARE in sections) {
                            TuningSection(
                                title = tuningSectionTitle(TuningSheetSection.HARDWARE),
                                expanded = hardwareExpanded,
                                onExpandedChange = { hardwareExpanded = it },
                            ) {
                                if (isCloud) {
                                    ReadOnlyContextRow(
                                        contextSize = model.contextWindow.takeIf { it > 0 } ?: ModelTuningPrefs.DEFAULT_N_CTX,
                                    )
                                } else if (!isTextToImage && !isTts) {
                                    val weightHeader = remember(model.fileUriString) {
                                        ModelWeightHeader.read(model.fileUriString, context)
                                    }
                                    val contextSliderMax = if (linearContext) {
                                        val weights = weightHeader.weightBytes.takeIf { it > 0L } ?: model.sizeBytes
                                        val declared = maxOf(model.contextWindow, weightHeader.declaredContext)
                                        maxContextSliderTokens(
                                            weightBytes = weights,
                                            totalRamBytes = tuningBudget.totalMemBytes,
                                            layout = weightHeader.layout,
                                            declaredContext = declared,
                                            accelerator = accelerator,
                                            hasProjector = contextHasProjector(model.fileUriString, model.pairedProjectorUriString),
                                            cachedBinaryBytes = cachedBinaryBytes,
                                            moeCacheBytes = moeCacheBytes,
                                        )
                                    } else {
                                        TEXT_CONTEXT_SLIDER_MAX
                                    }
                                    ModelContextKnob(
                                        contextSize = contextSize,
                                        onContextSizeChange = { contextSize = it },
                                        contextSteps = contextSteps,
                                        linear = linearContext,
                                        recommendedContext = recommendedContext,
                                        recommendedSource = ModelTuningPrefs.contextSourceLabel(model.contextWindow, model.hasSidecar),
                                        budgetWarning = contextBudget?.warning,
                                        lmkdNote = lmkdNote,
                                        sliderMax = contextSliderMax,
                                        coResidencyNote = contextBudget?.coResidencyNote,
                                    )
                                    val isTensorFold = modelFormat == "TensorFold"
                                    val isMoeEligible = isTensorFold || (modelFormat == "GGUF" && (ggufIsMoe || moeStreaming))
                                    if (isMoeEligible) {
                                        if (!isTensorFold) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Box(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                                    CompactKnobHeader(
                                                        title = "MoE expert streaming",
                                                        infoText = "Lazy-mmap routed experts & Engram on storage; cache hot experts in GPU RAM (Vulkan).",
                                                    )
                                                }
                                                CompactSwitch(
                                                    checked = moeStreaming,
                                                    onCheckedChange = { moeStreaming = it },
                                                )
                                            }
                                        }
                                        if (moeStreaming || isTensorFold) {
                                            val moeEntry = rememberExactEntry()
                                            CompactKnobHeader(
                                                title = "MoE expert cache",
                                                infoText = "How much GPU RAM is reserved to cache the most frequently used experts (512–4096 MiB). Larger caches reduce storage reads and speed up replies, but leave less memory for Android.",
                                                valueText = "$moeCacheMib MiB",
                                                onValueClick = {
                                                    val raw = moeEntry.takeBadgeTap(moeCacheMib.toString())
                                                    if (raw != null) {
                                                        parseExactInt(
                                                            raw,
                                                            ModelTuningPrefs.MOE_CACHE_MIB_MIN,
                                                            ModelTuningPrefs.MOE_CACHE_MIB_MAX,
                                                        )?.let { moeCacheMib = ((it / 256f).roundToInt() * 256).coerceIn(ModelTuningPrefs.MOE_CACHE_MIB_MIN, ModelTuningPrefs.MOE_CACHE_MIB_MAX) }
                                                    }
                                                },
                                            )
                                            KnobExactField(
                                                entry = moeEntry,
                                                current = moeCacheMib.toString(),
                                                label = "MiB",
                                                accent = Color(0xFF00B0FF),
                                                decimal = false,
                                                onCommit = { raw ->
                                                    parseExactInt(
                                                        raw,
                                                        ModelTuningPrefs.MOE_CACHE_MIB_MIN,
                                                        ModelTuningPrefs.MOE_CACHE_MIB_MAX,
                                                    )?.let { moeCacheMib = ((it / 256f).roundToInt() * 256).coerceIn(ModelTuningPrefs.MOE_CACHE_MIB_MIN, ModelTuningPrefs.MOE_CACHE_MIB_MAX) }
                                                },
                                            )
                                            Slider(
                                                value = moeCacheMib.toFloat(),
                                                onValueChange = { raw ->
                                                    val snapped = ((raw / 256f).roundToInt() * 256)
                                                        .coerceIn(ModelTuningPrefs.MOE_CACHE_MIB_MIN, ModelTuningPrefs.MOE_CACHE_MIB_MAX)
                                                    moeCacheMib = snapped
                                                },
                                                valueRange = ModelTuningPrefs.MOE_CACHE_MIB_MIN.toFloat()..ModelTuningPrefs.MOE_CACHE_MIB_MAX.toFloat(),
                                                steps = (ModelTuningPrefs.MOE_CACHE_MIB_MAX - ModelTuningPrefs.MOE_CACHE_MIB_MIN) / 256 - 1,
                                                colors = SliderDefaults.colors(
                                                    thumbColor = Color(0xFF00B0FF),
                                                    activeTrackColor = Color(0xFF00B0FF),
                                                ),
                                            )
                                        }
                                    }
                                    ModelRamFootprintCard(ram)
                                    if (modelFormat == "TensorFold") {
                                        CompactKnobHeader(
                                            title = "Inference precision",
                                            infoText = "Controls the precision of the always-active dense layers.\n\n• Fast (4-bit): Compresses dense weights to 4-bit for faster replies and lower RAM usage (recommended on 12 GB phones).\n• Exact (8-bit): Keeps the checkpoint's native 8-bit dense weights for maximum accuracy, but runs slower and uses more RAM (pair with a 1536 MiB MoE cache on 12 GB devices).",
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            listOf(true to "Fast (4-bit)", false to "Exact (8-bit)").forEach { (fast, label) ->
                                                FilterChip(
                                                    selected = tfFastMode == fast,
                                                    onClick = { tfFastMode = fast },
                                                    label = { Text(label) },
                                                )
                                            }
                                        }
                                        CompactKnobHeader(
                                            title = "Expert cache precision",
                                            infoText = "Controls the precision of routed MoE experts stored in the GPU cache.\n\n• 4-bit (recommended): Native checkpoint precision with full reasoning quality.\n• 3-bit / 2-bit: Compresses cached experts further so more fit in RAM for faster decode, but lower bit-widths (especially 2-bit) can hurt reasoning stability.",
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            listOf(4, 3, 2).forEach { bits ->
                                                FilterChip(
                                                    selected = tfExpBits == bits,
                                                    onClick = { tfExpBits = bits },
                                                    label = { Text("$bits-bit") },
                                                )
                                            }
                                        }
                                        if (tfExpBits == 2 || q2PackBytes > 0L) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = if (q2PackBytes > 0L) 2.dp else 8.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Box(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                                    CompactKnobHeader(
                                                        title = "2-bit expert pack cache",
                                                        infoText = "Pre-packs all MoE experts into a ~10.4 GB sequential 2-bit file on disk (built once on first load). Skips 4-bit flash reads and CPU requantization for faster 2-bit prefill and decode. Only active when Expert cache precision is 2-bit.",
                                                    )
                                                }
                                                CompactSwitch(
                                                    checked = tfQ2Pack,
                                                    onCheckedChange = { tfQ2Pack = it },
                                                )
                                            }
                                            if (q2PackBytes > 0L) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = String.format(java.util.Locale.US, "%.1f GB cached", q2PackBytes / 1_000_000_000.0),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                    androidx.compose.material3.TextButton(
                                                        onClick = {
                                                            if (org.bindx.runtime.storage.SafTensorFoldBridge.clearQ2Pack(app, model.modelId)) {
                                                                q2PackBytes = 0L
                                                                notifyModelCacheChanged()
                                                            }
                                                        },
                                                    ) {
                                                        Text("Clear")
                                                    }
                                                }
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                                CompactKnobHeader(
                                                    title = "MTP draft head",
                                                    infoText = "Uses the model's built-in multi-token prediction head to draft and verify two tokens per pass. Leaving this On typically speeds up generation by ~25% with identical output.",
                                                )
                                            }
                                            CompactSwitch(
                                                checked = tfMtpEnabled,
                                                onCheckedChange = { tfMtpEnabled = it },
                                            )
                                        }
                                        CompactKnobHeader(
                                            title = "Prefill chunk",
                                            infoText = "Processes prompt tokens in layer-by-layer chunks of this size instead of one token at a time. Larger chunks (128–1024) reduce flash reads on long prompts without changing output quality.",
                                        )
                                        @OptIn(ExperimentalLayoutApi::class)
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            listOf(0 to "Off", 32 to "32", 64 to "64", 128 to "128", 256 to "256", 512 to "512", 1024 to "1024").forEach { (chunk, label) ->
                                                FilterChip(
                                                    selected = tfPrefillChunk == chunk,
                                                    onClick = { tfPrefillChunk = chunk },
                                                    label = { Text(label) },
                                                )
                                            }
                                        }
                                    }
                                    ModelThreadKnob(
                                        threadCount = threadCount,
                                        onThreadCountChange = { threadCount = it },
                                        maxThreads = maxThreads,
                                        deviceDefaultThreads = deviceDefaultThreads,
                                    )
                                    if (modelFormat != "TensorFold") {
                                        ModelAccelerationCards(
                                            selected = selectedAccel,
                                            onSelected = { selectedAccel = it },
                                            modelFormat = modelFormat,
                                            ggufGpuAvailable = ggufGpuAvailable,
                                        )
                                    }
                                    if (isVision) {
                                        ModelVisionAccelerationRow(
                                            selected = selectedVisionAccel,
                                            onSelected = { selectedVisionAccel = it },
                                            modelFormat = modelFormat,
                                            ggufGpuAvailable = ggufGpuAvailable,
                                        )
                                    }
                                    if (hasPairedMtp) {
                                        MtpDraftSwitchRow(
                                            checked = mtpDraft,
                                            onCheckedChange = {
                                                mtpDraftFollowsAccel = false
                                                mtpDraft = it
                                            },
                                        )
                                    }
                                    if (modelFormat != "TensorFold") {
                                        ModelUnusedAccelerationCacheSection(
                                            unusedBytes = unusedCacheBytes,
                                            activeAccelerator = accelerator,
                                            onClear = {
                                                scope.launch(Dispatchers.IO) {
                                                    val freed = LiteRtModelCache.clearUnusedCaches(app, model, accelerator)
                                                    localCacheOpRevision++
                                                    notifyModelCacheChanged()
                                                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                                                        Toast.makeText(
                                                            app,
                                                            if (freed > 0L) {
                                                                "Cleared ${formatCacheBytes(freed)} of unused acceleration caches"
                                                            } else {
                                                                "No unused acceleration caches cleared"
                                                            },
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                    }
                                                }
                                            },
                                        )
                                    }
                                    if (ttsDefault != null) {
                                        ModelTtsBackendRow(
                                            selected = selectedTts,
                                            onSelected = { selectedTts = it },
                                        )
                                    }
                                } else if (isTextToImage) {
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = Color(0xFF14241B)),
                                        border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.5f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Bolt,
                                                contentDescription = "Dedicated Qualcomm NPU",
                                                tint = Color(0xFF00E676),
                                                modifier = Modifier.size(24.dp),
                                            )
                                            Column {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        "Hardware: Qualcomm Hexagon NPU",
                                                        color = Color(0xFF00E676),
                                                        fontSize = 13.sp,
                                                        fontWeight = FontWeight.Bold,
                                                    )
                                                    org.bindx.runtime.common.ui.InfoIconButton(
                                                        title = "Qualcomm Hexagon NPU Diffusion",
                                                        infoText = "Diffusion model graphs execute natively on the Qualcomm Hexagon NPU via QNN FastRPC. General CPU and GPU acceleration modes are not applicable.",
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                if (!isCloud && (isTextToImage || isTts)) ModelRamFootprintCard(ram)
                            }
                        }
                        if (isVision) {
                            val geom = visionGeometry
                            val isDynamicTokens = geom?.isDynamicTokenBudget == true
                            val maxAllowedTokens = if (isDynamicTokens && geom != null) {
                                if (isCloud) geom.maxTokens else minOf(geom.maxTokens, ModelTuningPrefs.MAX_LOCAL_VISION_TOKEN_BUDGET).coerceAtLeast(geom.minTokens)
                            } else {
                                ModelTuningPrefs.MAX_LOCAL_VISION_TOKEN_BUDGET
                            }
                            val effectiveBudget = if (isDynamicTokens && geom != null) {
                                visionTokenBudget.coerceIn(geom.minTokens, maxAllowedTokens)
                            } else {
                                visionTokenBudget
                            }
                            TuningSection(
                                title = "Vision Resolution",
                                expanded = visionResExpanded,
                                onExpandedChange = { visionResExpanded = it },
                            ) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                if (isDynamicTokens) "Token budget: $effectiveBudget" else "Max long edge: ${visionMaxEdge}px",
                                                color = Color(0xFF80D8FF),
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                            org.bindx.runtime.common.ui.InfoIconButton(
                                                title = "Vision Resolution Ceiling",
                                                infoText = if (isDynamicTokens && geom != null) {
                                                    "Patch size: ${geom.patchPx}×${geom.patchPx} px/token · allowed range: ${geom.minTokens}–$maxAllowedTokens tokens. Check Important! to override app settings."
                                                } else {
                                                    "Maximum long edge sent to this vision model. Check Important! to override app settings."
                                                },
                                            )
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(
                                                checked = if (isDynamicTokens) visionTokenBudgetImportant else visionMaxEdgeImportant,
                                                onCheckedChange = {
                                                    if (isDynamicTokens) {
                                                        visionTokenBudgetImportant = it
                                                    } else {
                                                        visionMaxEdgeImportant = it
                                                    }
                                                },
                                                colors = CheckboxDefaults.colors(
                                                    checkedColor = Color(0xFF00E676),
                                                    checkmarkColor = Color.Black,
                                                ),
                                            )
                                            Text("Important!", fontSize = 11.sp, color = Color.White)
                                        }
                                    }
                                    @OptIn(ExperimentalLayoutApi::class)
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (isDynamicTokens && geom != null) {
                                            val presets = buildList {
                                                addAll(
                                                    ModelTuningPrefs.VISION_TOKEN_BUDGET_PRESETS.filter {
                                                        it in geom.minTokens..maxAllowedTokens
                                                    },
                                                )
                                                if (maxAllowedTokens !in this) add(maxAllowedTokens)
                                            }.distinct().sorted()
                                            presets.forEach { preset ->
                                                FilterChip(
                                                    selected = effectiveBudget == preset,
                                                    onClick = { visionTokenBudget = preset },
                                                    label = { Text("$preset", fontSize = 11.sp) },
                                                    colors = FilterChipDefaults.filterChipColors(
                                                        selectedContainerColor = Color(0xFF80D8FF),
                                                        selectedLabelColor = Color.Black,
                                                    ),
                                                )
                                            }
                                        } else {
                                            ModelTuningPrefs.VISION_EDGE_PRESETS.forEach { preset ->
                                                FilterChip(
                                                    selected = visionMaxEdge == preset,
                                                    onClick = { visionMaxEdge = preset },
                                                    label = { Text("${preset}px", fontSize = 11.sp) },
                                                    colors = FilterChipDefaults.filterChipColors(
                                                        selectedContainerColor = Color(0xFF80D8FF),
                                                        selectedLabelColor = Color.Black,
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                    if (!isCloud && !isDynamicTokens && visionMaxEdge >= 2048) {
                                        Text(
                                            "⚠ High on-device vision resolutions significantly increase image processing time and memory use.",
                                            color = Color(0xFFFFB74D),
                                            fontSize = 11.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (canScrollDown) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(36.dp)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color(0xFF121212).copy(alpha = 0f),
                                            Color(0xFF121212),
                                        ),
                                    ),
                                ),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.KeyboardArrowDown,
                                    contentDescription = "Scroll for more",
                                    tint = Color(0xFF80D8FF),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    "Scroll for more",
                                    fontSize = 10.sp,
                                    color = Color(0xFF80D8FF),
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color(0xFF555555)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.Gray),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Cancel", fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            contextSize = initialContextSelection(linearContext, recommendedContext, contextSteps)
                            threadCount = deviceDefaultThreads.coerceIn(1, maxThreads).toFloat()
                            selectedAccel = clampAccelerationForFormat(AccelerationPreference.AUTO, modelFormat, ggufGpuAvailable)
                            mtpDraftFollowsAccel = true
                            mtpDraft = ModelTuningPrefs.mtpDraftDefault(selectedAccel, model.pairedDraftModelUriString)
                            if (ttsDefault != null) selectedTts = ""

                            if (isTextLikeSampling) {
                                maxTokens = ModelTuningPrefs.DEFAULT_MAX_TOKENS.toFloat()
                                topK = defaultTopK.toFloat()
                                topP = ModelTuningPrefs.DEFAULT_TOP_P
                                temperature = defaultTemperature
                                maxTokensImportant = false
                                temperatureImportant = false
                                thinkingTier = ThinkingTier.MEDIUM
                                thinkingCustom = 0
                                maxThoughtTokensImportant = false
                                canCallToolsOverride = null
                                loopGuardMode = org.bindx.runtime.common.LoopGuardMode.BALANCED
                            }

                            if (isTextToImage) {
                                diffusionSteps = defaultSteps.toFloat()
                                diffusionCfg = defaultCfg
                                diffusionSeed = ModelTuningPrefs.DEFAULT_DIFFUSION_SEED
                                negativePrompt = ModelTuningPrefs.DEFAULT_NEGATIVE_PROMPT
                                stepsImportant = false
                                cfgImportant = false
                                seedImportant = false
                                negativeImportant = false
                                inspectAllSteps = false
                            }

                            if (isVision) {
                                selectedVisionAccel = org.bindx.runtime.engine.AccelerationPreference.AUTO
                                visionMaxEdge = globalVisionMaxEdge
                                visionMaxEdgeImportant = false
                                val geom = visionGeometry
                                visionTokenBudget = if (geom?.isDynamicTokenBudget == true) {
                                    globalVisionTokenBudget.coerceIn(geom.minTokens, geom.maxTokens)
                                } else {
                                    globalVisionTokenBudget
                                }
                                visionTokenBudgetImportant = false
                            }

                            if (isTts) {
                                ttsOptions = TtsRuleOptions.fromPreset("Casual")
                            }

                            Toast.makeText(app, "Reset to defaults", Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color(0xFFFFA726).copy(alpha = 0.5f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFFA726)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Reset", fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    Button(
                        onClick = {
                            val editor = prefs.edit()
                            if (!isCloud) {
                                val lmkd = ModelTuningPrefs.lmkdContext(prefs, model.modelId)
                                ModelTuningPrefs.applyContextSave(
                                    editor,
                                    model.modelId,
                                    contextSize,
                                    previousLoaded = lmkd?.loaded ?: contextSize,
                                    flagSet = lmkd != null,
                                )
                            }
                            if (!isCloud) {
                                editor
                                    .putInt(ModelTuningPrefs.threadsKey(model.modelId), threadCount.toInt())
                                    .putString(ModelTuningPrefs.accelKey(model.modelId), clampAccelerationForFormat(selectedAccel, modelFormat, ggufGpuAvailable).name)
                                val isSaveMoeEligible = modelFormat == "TensorFold" || (modelFormat == "GGUF" && (ggufIsMoe || moeStreaming))
                                if (isSaveMoeEligible) {
                                    ModelTuningPrefs.applyMoeStreaming(
                                        editor,
                                        model.modelId,
                                        enabled = if (modelFormat == "TensorFold") true else moeStreaming,
                                        cacheMib = moeCacheMib,
                                    )
                                }
                                if (modelFormat == "TensorFold") {
                                    ModelTuningPrefs.applyTensorFoldTuning(
                                        editor,
                                        model.modelId,
                                        fastMode = tfFastMode,
                                        expBits = tfExpBits,
                                        mtpEnabled = tfMtpEnabled,
                                        prefillChunk = tfPrefillChunk,
                                        q2Pack = tfQ2Pack,
                                    )
                                }
                            }
                            if (ttsDefault != null && !isCloud) {
                                if (selectedTts.isBlank()) {
                                    editor.remove(ModelTuningPrefs.ttsBackendKey(model.modelId))
                                } else {
                                    editor.putString(ModelTuningPrefs.ttsBackendKey(model.modelId), selectedTts)
                                }
                            }
                            if (isTextLikeSampling) {
                                editor
                                    .putInt(ModelTuningPrefs.maxTokensKey(model.modelId), maxTokens.toInt())
                                    .putInt(ModelTuningPrefs.topKKey(model.modelId), topK.toInt())
                                    .putFloat(ModelTuningPrefs.topPKey(model.modelId), topP)
                                    .putFloat(ModelTuningPrefs.tempKey(model.modelId), temperature)
                                    .putBoolean(ModelTuningPrefs.maxTokensImportantKey(model.modelId), maxTokensImportant)
                                    .putBoolean(ModelTuningPrefs.tempImportantKey(model.modelId), temperatureImportant)
                                if (canThink != false) {
                                    editor
                                        .putString(ModelTuningPrefs.thoughtTierKey(model.modelId), thinkingTier.stored())
                                        .putInt(ModelTuningPrefs.thoughtCustomKey(model.modelId), thinkingCustom)
                                        .putInt(
                                            ModelTuningPrefs.maxThoughtTokensKey(model.modelId),
                                            ThinkingBudget.effective(thinkingTier, contextSize, 0, thinkingCustom),
                                        )
                                        .putBoolean(ModelTuningPrefs.maxThoughtTokensImportantKey(model.modelId), maxThoughtTokensImportant)
                                }
                                val toolsOv = canCallToolsOverride
                                if (toolsOv != null) {
                                    editor.putBoolean(ModelTuningPrefs.canCallToolsKey(model.modelId), toolsOv)
                                } else {
                                    editor.remove(ModelTuningPrefs.canCallToolsKey(model.modelId))
                                }
                                editor.putString(ModelTuningPrefs.loopGuardKey(model.modelId), loopGuardMode.name)
                            }
                            if (isTextToImage) {
                                editor
                                    .putInt(ModelTuningPrefs.diffusionStepsKey(model.modelId), diffusionSteps.toInt())
                                    .putFloat(ModelTuningPrefs.diffusionCfgKey(model.modelId), diffusionCfg)
                                    .putLong(ModelTuningPrefs.diffusionSeedKey(model.modelId), diffusionSeed)
                                    .putString(ModelTuningPrefs.negativePromptKey(model.modelId), negativePrompt)
                                    .putBoolean(ModelTuningPrefs.diffusionStepsImportantKey(model.modelId), stepsImportant)
                                    .putBoolean(ModelTuningPrefs.diffusionCfgImportantKey(model.modelId), cfgImportant)
                                    .putBoolean(ModelTuningPrefs.diffusionSeedImportantKey(model.modelId), seedImportant)
                                    .putBoolean(ModelTuningPrefs.negativePromptImportantKey(model.modelId), negativeImportant)
                                    .putBoolean(ModelTuningPrefs.inspectAllStepsKey(model.modelId), inspectAllSteps)
                            }
                            if (isVision) {
                                if (!isCloud) {
                                    editor.putString(
                                        ModelTuningPrefs.visionAccelKey(model.modelId),
                                        selectedVisionAccel.name,
                                    )
                                }
                                val geom = visionGeometry
                                editor
                                    .putInt(ModelTuningPrefs.visionMaxEdgeKey(model.modelId), visionMaxEdge)
                                    .putBoolean(ModelTuningPrefs.visionMaxEdgeImportantKey(model.modelId), visionMaxEdgeImportant)
                                if (geom?.isDynamicTokenBudget == true) {
                                    editor
                                        .putInt(
                                            ModelTuningPrefs.visionTokenBudgetKey(model.modelId),
                                            visionTokenBudget.coerceIn(geom.minTokens, geom.maxTokens),
                                        )
                                        .putBoolean(
                                            ModelTuningPrefs.visionTokenBudgetImportantKey(model.modelId),
                                            visionTokenBudgetImportant,
                                        )
                                }
                            }

                            if (isTts) {
                                TtsOptionsPrefs.save(app, model.modelId, ttsOptions)
                            }
                            if (hasPairedMtp) {
                                val key = ModelTuningPrefs.mtpDraftKey(model.modelId)
                                if (mtpDraftFollowsAccel) editor.remove(key) else editor.putBoolean(key, mtpDraft)
                            }
                            editor.apply()
                            if (isCloud) {
                                ApiModelOverrides.setCapabilities(app, model.modelId, selectedModality, apiVision, apiAudio, apiTts)
                            }

                            app.getSharedPreferences(SafModelLoader.PREFS_DISABLED_MODELS, Context.MODE_PRIVATE)
                                .edit()
                                .putBoolean(model.modelId, !isModelEnabled)
                                .apply()

                            scope.launch(Dispatchers.IO) {
                                val newModalitiesCsv = if (isCloud) {
                                    val vStatus = ApiModelOverrides.getProbeStatus(app, model.modelId, "VISION")
                                    val aStatus = ApiModelOverrides.getProbeStatus(app, model.modelId, "STT")
                                    val tStatus = ApiModelOverrides.getProbeStatus(app, model.modelId, "TTS")
                                    val effVStatus = vStatus ?: if (apiVision) {
                                        if (model.modalitiesCsv.contains("VISION?") || model.modalitiesCsv.contains("IMAGE?")) "UNCONFIRMED" else "CONFIRMED"
                                    } else {
                                        "UNCONFIRMED"
                                    }
                                    val effAStatus = aStatus ?: if (apiAudio) {
                                        if (model.modalitiesCsv.contains("STT?") || model.modalitiesCsv.contains("AUDIO?")) "UNCONFIRMED" else "CONFIRMED"
                                    } else {
                                        "UNCONFIRMED"
                                    }
                                    val effTStatus = tStatus ?: if (apiTts) {
                                        if (model.modalitiesCsv.contains("TTS?")) "UNCONFIRMED" else "CONFIRMED"
                                    } else {
                                        "UNCONFIRMED"
                                    }
                                    apiModalitiesCsv(apiVision, apiAudio, effVStatus, effAStatus, apiTts, effTStatus)
                                } else {
                                    model.modalitiesCsv
                                }
                                val targetModality = if (Modality.isUsable(selectedModality)) selectedModality else model.modality
                                if (Modality.isUsable(selectedModality)) {
                                    app.getSharedPreferences(SafModelLoader.PREFS_MODEL_CLASSIFICATIONS, Context.MODE_PRIVATE)
                                        .edit()
                                        .putString("modality_${model.modelId}", selectedModality)
                                        .apply()
                                }
                                app.database.localModelDao().updateModalityAndModalities(
                                    modelId = model.modelId,
                                    modality = targetModality,
                                    modalitiesCsv = newModalitiesCsv,
                                    available = isModelEnabled,
                                )
                            }
                            onToggleEnabled?.invoke(model, isModelEnabled)
                            onDismiss()
                        },
                        enabled = Modality.isUsable(selectedModality),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            "Save",
                            color = Color.Black,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    if (favoriteDialog) {
        ModelFavoriteDialog(
            tags = favoriteTags,
            checked = favoriteChecked,
            onChecked = { tag, on ->
                val next = if (on) {
                    favoriteBook.set(tag, favoriteSource, model.modelId)
                } else {
                    favoriteBook.clear(tag, favoriteSource)
                }
                ModalityFavoriteStore.write(prefs, next)
                favoriteBook = next
            },
            onDismiss = { favoriteDialog = false },
        )
    }
}

@Composable
private fun MtpDraftSwitchRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                "MTP draft",
                fontSize = 14.sp,
                color = Color(0xFFCCCCCC),
                fontWeight = FontWeight.Medium,
            )
            Text(
                "Uses the paired mtp file. Stays off on GPU until you change it.",
                fontSize = 11.sp,
                color = Color(0xFF9E9E9E),
            )
        }
        CompactSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

internal fun formatCacheBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f GB", safe / (1024.0 * 1024.0 * 1024.0))
        safe >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
        safe >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", safe / 1024.0)
        safe > 0L -> "$safe B"
        else -> "0 B"
    }
}

@Composable
internal fun ModelUnusedAccelerationCacheSection(
    unusedBytes: Long,
    activeAccelerator: LoadAccelerator,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2836)),
        border = BorderStroke(1.dp, Color(0xFF80D8FF).copy(alpha = 0.3f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "Unused Acceleration Caches",
                            color = Color(0xFF80D8FF),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        org.bindx.runtime.common.ui.InfoIconButton(
                            title = "Unused Acceleration Caches",
                            infoText = "Active profile: ${activeAccelerator.name}. Dormant acceleration profiles accumulate runtime binary caches (XNNPACK CPU, MLDrift OpenCL GPU, or QNN NPU). Clearing unused caches removes only artifacts from inactive profiles while active caches and application caches are preserved.",
                        )
                    }
                    Text(
                        if (unusedBytes > 0L) {
                            "${formatCacheBytes(unusedBytes)} from inactive profiles"
                        } else {
                            "0 B (no dormant caches)"
                        },
                        color = Color.LightGray,
                        fontSize = 11.sp,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) "Collapse unused acceleration caches" else "Expand unused acceleration caches",
                    tint = Color(0xFF80D8FF),
                    modifier = Modifier.size(20.dp),
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Verbose explanation replaced with inline tooltip (?) icon above (AST-05.5)

                    OutlinedButton(
                        onClick = onClear,
                        enabled = unusedBytes > 0L,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color(0xFFFF8A80),
                            disabledContentColor = Color.Gray,
                        ),
                        border = BorderStroke(
                            1.dp,
                            if (unusedBytes > 0L) Color(0xFFFF5252).copy(alpha = 0.6f) else Color.DarkGray,
                        ),
                    ) {
                        Text(
                            if (unusedBytes > 0L) {
                                "Clear Unused Caches (${formatCacheBytes(unusedBytes)})"
                            } else {
                                "No Unused Caches to Clear"
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactKnobHeader(
    title: String,
    infoText: String,
    valueText: String? = null,
    onValueClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            org.bindx.runtime.common.ui.InfoIconButton(
                title = title,
                infoText = infoText,
            )
        }
        if (valueText != null) {
            Text(
                text = valueText,
                color = Color(0xFF00B0FF),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = if (onValueClick != null) Modifier.clickable(onClick = onValueClick) else Modifier,
            )
        }
    }
}
