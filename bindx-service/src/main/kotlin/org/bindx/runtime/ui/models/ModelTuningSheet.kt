package org.bindx.runtime.ui.models

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.storage.SafModelLoader
import org.bindx.runtime.ui.components.ModalityChip
import org.bindx.runtime.ui.components.ModalityChipsRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Text / vision presets — Edge Gallery–class 512…32768; never hard-cap at weak sidecar 2048. */
private val TEXT_VISION_CONTEXT_PRESETS = listOf(512, 1024, 2048, 4096, 8192, 16384, 32768)

/** TTS / STT presets — chunked audio does not need huge context. */
private val AUDIO_CONTEXT_PRESETS = listOf(512, 1024, 2048)

/** Device-aware default CPU threads: half of cores, clamped to [2, 8]. */
fun defaultCpuThreads(): Int {
    val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    return (cores / 2).coerceIn(2, 8)
}

/**
 * Modality-aware context slider presets.
 *
 * Sidecar `context_window` / `context_length` / `n_ctx` often defaults to 2048 when
 * missing — that must NOT become a hard max for TEXT_LLM / VISION. Those modalities
 * always expose 512…32768 (higher when metadata says so). TTS/STT stay on small presets.
 * Recommended remains sidecar value when present, else 4096 for LLM/VISION.
 *
 * @return steps for the slider and a recommended value (nearest preset).
 */
internal fun contextPresetsForModality(
    modality: String,
    metadataCtx: Int,
    hasSidecar: Boolean
): Pair<List<Int>, Int> {
    val mod = modality.trim().uppercase()
    val isAudio = mod == Modality.TTS || mod == Modality.STT
    val isImage = mod == Modality.TEXT_TO_IMAGE
    val base = when {
        isAudio -> AUDIO_CONTEXT_PRESETS
        isImage -> listOf(77, 256, 512, 1024)
        else -> TEXT_VISION_CONTEXT_PRESETS // TEXT_LLM, VISION, unclassified → text presets
    }

    // Ceiling: always reach 32K for text/vision; honor higher metadata when present.
    val ceiling = when {
        isAudio -> maxOf(2048, metadataCtx.coerceAtLeast(0))
        isImage -> maxOf(1024, metadataCtx.coerceAtLeast(0))
        else -> maxOf(32768, metadataCtx.coerceAtLeast(0))
    }

    val steps = base.filter { it <= ceiling }.toMutableList()
    if (metadataCtx > 0 && metadataCtx !in steps && metadataCtx <= ceiling * 2) {
        // Include an exact metadata tick when it is a real (non-default-looking) value
        // or already above the weak 2048 filler.
        if (metadataCtx != 2048 || hasSidecar) {
            steps.add(metadataCtx)
            steps.sort()
        }
    }
    if (steps.isEmpty()) steps.add(ceiling.coerceAtLeast(512))

    val recommended = when {
        isAudio -> {
            // Prefer sidecar when it looks like a real audio ctx; else 512
            if (hasSidecar && metadataCtx in 256..2048) {
                steps.minByOrNull { kotlin.math.abs(it - metadataCtx) } ?: 512
            } else {
                steps.minByOrNull { kotlin.math.abs(it - 512) } ?: 512
            }
        }
        isImage -> {
            if (hasSidecar && metadataCtx > 0) {
                steps.minByOrNull { kotlin.math.abs(it - metadataCtx) } ?: steps.first()
            } else steps.first()
        }
        // TEXT_LLM / VISION: sidecar value if present (>0), else recommend 4096
        hasSidecar && metadataCtx > 0 ->
            steps.minByOrNull { kotlin.math.abs(it - metadataCtx) } ?: steps.first()
        else -> steps.minByOrNull { kotlin.math.abs(it - 4096) } ?: 4096
    }
    return steps to recommended
}

/** @deprecated Use [contextPresetsForModality]; kept for any call-site compatibility. */
private fun contextStepsForModel(modelMax: Int): List<Int> {
    val (steps, _) = contextPresetsForModality(Modality.TEXT_LLM, modelMax, hasSidecar = true)
    return steps
}

private fun formatContextLabel(tokens: Int): String = when {
    tokens >= 1024 && tokens % 1024 == 0 -> "${tokens / 1024}K"
    tokens >= 1000 -> "${tokens / 1000}K"
    else -> tokens.toString()
}


/** Plain-English knob title + short help; optional gray technical alias (Advanced only). */
@Composable
private fun TuningKnobLabel(
    title: String,
    valueText: String,
    help: String,
    technicalAlias: String? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!technicalAlias.isNullOrBlank()) {
                    Text(
                        " ($technicalAlias)",
                        color = Color(0xFF78909C),
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }
            Text(
                help,
                fontSize = 11.sp,
                color = Color.Gray,
                lineHeight = 14.sp,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = Color(0xFF263238)
        ) {
            Text(
                text = valueText,
                color = Color(0xFF80D8FF),
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}


private fun expectedSidecarFileNames(fileUriString: String): List<String> {
    val raw = try {
        Uri.parse(fileUriString).lastPathSegment?.substringAfterLast(':')
            ?: fileUriString.substringAfterLast('/')
    } catch (_: Exception) {
        fileUriString.substringAfterLast('/')
    }.substringAfterLast('%').let {
        // Decode common %2F / encoded segments lightly
        try {
            java.net.URLDecoder.decode(it, Charsets.UTF_8.name())
        } catch (_: Exception) {
            it
        }
    }
    val name = raw.substringAfterLast('/')
    if (name.isBlank()) return emptyList()
    val base = name.substringBeforeLast('.', missingDelimiterValue = name)
    return listOf("$name.json", "$base.json").distinct()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelTuningSheet(
    app: BindXApplication,
    model: LocalModelEntity,
    onDismiss: () -> Unit,
    onRename: ((LocalModelEntity) -> Unit)? = null,
    onDelete: ((LocalModelEntity) -> Unit)? = null,
    onToggleEnabled: ((LocalModelEntity, Boolean) -> Unit)? = null
) {
    val prefs = ModelTuningPrefs.prefs(app)
    val deviceDefaultThreads = remember { defaultCpuThreads() }
    val maxThreads = remember { Runtime.getRuntime().availableProcessors().coerceAtLeast(1) }

    val modalityOptions = listOf(
        Modality.TEXT_LLM to "Text Generation (LLM)",
        Modality.TEXT_TO_IMAGE to "Image Generation (Diffusion)",
        Modality.VISION to "Vision & Image Analysis",
        Modality.TTS to "Text-to-Speech (TTS)",
        Modality.STT to "Speech-to-Text (STT)"
    )
    var selectedModality by remember {
        mutableStateOf(if (Modality.isUsable(model.modality)) model.modality else "")
    }
    var isModelEnabled by remember(model.modelId, model.isAvailable) {
        mutableStateOf(model.isAvailable)
    }
    var modalityMenuExpanded by remember { mutableStateOf(false) }
    val unclassified = !Modality.isUsable(model.modality)

    val presetModality = selectedModality.ifBlank { model.modality }
    val (contextSteps, recommendedContext) = remember(presetModality, model.contextWindow, model.hasSidecar) {
        contextPresetsForModality(presetModality, model.contextWindow, model.hasSidecar)
    }
    val defaultContext = recommendedContext
    val savedContextRaw = prefs.getInt(ModelTuningPrefs.ctxKey(model.modelId), defaultContext)
    val initialContext = contextSteps.minByOrNull { kotlin.math.abs(it - savedContextRaw) } ?: defaultContext

    val savedThreads = if (prefs.contains(ModelTuningPrefs.threadsKey(model.modelId))) {
        prefs.getInt(ModelTuningPrefs.threadsKey(model.modelId), deviceDefaultThreads)
            .coerceIn(1, maxThreads)
    } else {
        deviceDefaultThreads.coerceIn(1, maxThreads)
    }

    val scope = rememberCoroutineScope()

    var contextIndex by remember(contextSteps, initialContext) {
        mutableIntStateOf(contextSteps.indexOf(initialContext).coerceAtLeast(0))
    }
    // Keep index valid if modality change rebuilds the preset list
    val safeContextIndex = contextIndex.coerceIn(0, contextSteps.lastIndex)
    val contextSize = contextSteps[safeContextIndex]
    var threadCount by remember { mutableFloatStateOf(savedThreads.toFloat()) }

    val isTextLikeSampling = remember(selectedModality, model.modality) {
        val m = selectedModality.ifBlank { model.modality }.uppercase()
        m == Modality.TEXT_LLM || m == Modality.VISION || m.isBlank()
    }

    val savedMaxTokens = if (prefs.contains(ModelTuningPrefs.maxTokensKey(model.modelId))) {
        prefs.getInt(ModelTuningPrefs.maxTokensKey(model.modelId), ModelTuningPrefs.DEFAULT_MAX_TOKENS)
            .coerceIn(ModelTuningPrefs.MAX_TOKENS_MIN, ModelTuningPrefs.MAX_TOKENS_MAX)
    } else {
        ModelTuningPrefs.DEFAULT_MAX_TOKENS
    }
    val savedTopK = if (prefs.contains(ModelTuningPrefs.topKKey(model.modelId))) {
        prefs.getInt(ModelTuningPrefs.topKKey(model.modelId), ModelTuningPrefs.DEFAULT_TOP_K)
            .coerceIn(ModelTuningPrefs.TOP_K_MIN, ModelTuningPrefs.TOP_K_MAX)
    } else {
        ModelTuningPrefs.DEFAULT_TOP_K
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
        ModelTuningPrefs.DEFAULT_TEMPERATURE
    }

    var maxTokens by remember { mutableFloatStateOf(savedMaxTokens.toFloat()) }
    var topK by remember { mutableFloatStateOf(savedTopK.toFloat()) }
    var topP by remember { mutableFloatStateOf(savedTopP) }
    var temperature by remember { mutableFloatStateOf(savedTemp) }
    val savedAccel = remember(model.modelId) {
        ModelTuningPrefs.resolveAccelerationPreference(prefs, model.modelId)
    }
    var selectedAccel by remember { mutableStateOf(savedAccel) }
    var advancedExpanded by remember { mutableStateOf(false) }

    val actManager = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val memInfo = ActivityManager.MemoryInfo().also { actManager.getMemoryInfo(it) }
    val totalRamMb = (memInfo.totalMem / (1024 * 1024)).toInt().coerceAtLeast(1)
    val availRamMb = (memInfo.availMem / (1024 * 1024)).toInt()

    val weightMb = (model.sizeBytes / (1024 * 1024)).toInt()
    val kvCacheMb = ((contextSize * 0.5f) / 1024f).toInt().coerceAtLeast(1)
    val scratchMb = 64
    val totalEstimatedMb = weightMb + kvCacheMb + scratchMb

    // Soft memory pressure: scare only when footprint is a large share of *total* RAM,
    // or exceeds free + reclaimable headroom on a constrained device. Comparing only to
    // availMem is too loud (Android can reclaim; 3GB model on 11GB device is fine).
    val ofTotal = totalEstimatedMb.toFloat() / totalRamMb
    val reclaimableHeadroomMb = (totalRamMb * 0.20f).roundToInt() // ~20% of total reclaimable
    val isHighPressure = ofTotal >= 0.75f ||
        (totalEstimatedMb > availRamMb + reclaimableHeadroomMb && ofTotal >= 0.50f)
    val isMildPressure = !isHighPressure && totalEstimatedMb > availRamMb

    val sidecarNames = remember(model.fileUriString, model.hasSidecar) {
        if (model.hasSidecar) expectedSidecarFileNames(model.fileUriString) else emptyList()
    }

    val configuration = LocalConfiguration.current
    val dialogMaxHeight = (configuration.screenHeightDp * 0.88f).dp
    val scrollState = rememberScrollState()
    val canScrollDown by remember { derivedStateOf { scrollState.canScrollForward } }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = dialogMaxHeight)
                .padding(horizontal = 8.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = Color(0xFF00B0FF), modifier = Modifier.size(24.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            model.displayName,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = SafModelLoader.formatDisplayPath(model.fileUriString),
                            fontSize = 11.sp,
                            color = Color(0xFF9E9E9E),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(
                            checked = isModelEnabled,
                            onCheckedChange = { checked ->
                                isModelEnabled = checked
                                onToggleEnabled?.invoke(model, checked)
                            }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isModelEnabled) "Enabled" else "Disabled",
                            fontSize = 13.sp,
                            color = if (isModelEnabled) Color(0xFF81C784) else Color(0xFF9E9E9E),
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (onRename != null) {
                            IconButton(
                                onClick = {
                                    onDismiss()
                                    onRename(model)
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = "Rename Model",
                                    tint = Color(0xFF00E676),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        if (onDelete != null) {
                            IconButton(
                                onClick = {
                                    onDismiss()
                                    onDelete(model)
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Delete Model",
                                    tint = Color(0xFFFF5252),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = Color(0xFF333333))
                Spacer(modifier = Modifier.height(12.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = dialogMaxHeight - 160.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(scrollState),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        val optReport = remember(model.fileUriString, model.hasSidecar, model.modality) {
                            org.bindx.runtime.engine.HardwareAssetMatrix.evaluate(
                                modelUriOrPath = model.fileUriString,
                                hasSidecar = model.hasSidecar,
                                modality = model.modality
                            )
                        }
                        if (optReport.tier == org.bindx.runtime.engine.OptimizationTier.SUB_OPTIMAL_FALLBACK) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2418)),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, Color(0xFFFFB74D).copy(alpha = 0.5f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = Color(0xFFFFB74D),
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Text(
                                            text = "${optReport.badge} • Compatibility Mode",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFFFFCC80)
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = optReport.userMessage,
                                            fontSize = 11.sp,
                                            color = Color(0xFFFFE0B2)
                                        )
                                    }
                                }
                            }
                        }
                        if (unclassified || !model.hasSidecar) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2418)),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, Color(0xFFFFA000).copy(alpha = 0.5f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Icon(
                                        Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = Color(0xFFFFB74D),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        buildString {
                                            if (unclassified) {
                                                append("This model is unavailable until you choose a modality below. ")
                                            }
                                            if (!model.hasSidecar) {
                                                append("No sidecar JSON was found next to the weights. If you downloaded files manually, add the matching .json (for example model.onnx.json beside model.onnx). BindX Manager will write this metadata automatically in a future update.")
                                            }
                                        },
                                        fontSize = 12.sp,
                                        color = Color(0xFFFFE0B2),
                                        lineHeight = 16.sp
                                    )
                                }
                            }
                        }

                        Column {
                            // Modality editor = dropdown only (no chip above — avoids 3× "Text Generation").
                            // Metadata card below shows the chip once.
                            Text("Modality", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Spacer(modifier = Modifier.height(6.dp))
                            ExposedDropdownMenuBox(
                                expanded = modalityMenuExpanded,
                                onExpandedChange = { modalityMenuExpanded = it }
                            ) {
                                OutlinedTextField(
                                    value = modalityOptions.find { it.first == selectedModality }?.second
                                        ?: "Select a classification",
                                    onValueChange = {},
                                    readOnly = true,
                                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = modalityMenuExpanded) },
                                    modifier = Modifier
                                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                        .fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White,
                                        focusedBorderColor = Color(0xFF00B0FF),
                                        unfocusedBorderColor = Color(0xFF555555)
                                    )
                                )
                                ExposedDropdownMenu(
                                    expanded = modalityMenuExpanded,
                                    onDismissRequest = { modalityMenuExpanded = false }
                                ) {
                                    modalityOptions.forEach { (code, label) ->
                                        DropdownMenuItem(
                                            text = {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    ModalityChip(modality = code, compact = true)
                                                    Spacer(modifier = Modifier.width(8.dp))
                                                    Text(label)
                                                }
                                            },
                                            onClick = {
                                                selectedModality = code
                                                modalityMenuExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF252525)),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Model Specifications & Metadata", fontWeight = FontWeight.Bold, color = Color(0xFF80D8FF), fontSize = 12.sp)
                                Text("• Model ID: ${model.modelId}", fontSize = 11.sp, color = Color.White)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("• Modality: ", fontSize = 11.sp, color = Color(0xFFB0BEC5))
                                    if (Modality.isUsable(model.modality) || model.modalitiesCsv.isNotBlank()) {
                                        ModalityChipsRow(
                                            primaryModality = model.modality,
                                            modalitiesCsv = model.modalitiesCsv.ifBlank { null },
                                            compact = true
                                        )
                                    } else {
                                        Text("Unclassified", fontSize = 11.sp, color = Color(0xFFFFCC80))
                                    }
                                    Text("• Tier: ${model.tier}", fontSize = 11.sp, color = Color(0xFFB0BEC5))
                                }
                                Text(
                                    "• Weights Size: ${model.sizeBytes / (1024 * 1024)} MB (${model.sizeBytes} bytes)",
                                    fontSize = 11.sp,
                                    color = Color(0xFFB0BEC5)
                                )
                                Text(
                                    "• Model file: ${SafModelLoader.formatDisplayPath(model.fileUriString)}",
                                    fontSize = 10.sp,
                                    color = Color(0xFF78909C),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (model.hasSidecar && sidecarNames.isNotEmpty()) {
                                    Text(
                                        "• Sidecar JSON: ${sidecarNames.joinToString(", ")}",
                                        fontSize = 11.sp,
                                        color = Color(0xFF81C784)
                                    )
                                } else if (!model.hasSidecar) {
                                    Text(
                                        "• Sidecar JSON: none detected beside weights",
                                        fontSize = 11.sp,
                                        color = Color(0xFFFFB74D)
                                    )
                                }
                                Text(
                                    "• Native context window: ${model.contextWindow} tokens",
                                    fontSize = 11.sp,
                                    color = Color(0xFFB0BEC5)
                                )
                            }
                        }

                        // Primary: plain-English memory / speed / reply length
                        Column {
                            TuningKnobLabel(
                                title = "How much conversation to remember",
                                valueText = "$contextSize tokens",
                                help = "Larger = more history, more RAM"
                            )
                            Text(
                                "Recommended: $recommendedContext" +
                                    if (model.hasSidecar && model.contextWindow > 0)
                                        " (from sidecar metadata)"
                                    else
                                        " (default for modality)",
                                fontSize = 11.sp,
                                color = Color(0xFF81C784),
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            if (contextSteps.size <= 1) {
                                Text(
                                    "Fixed at ${contextSteps.first()} tokens for this model",
                                    fontSize = 11.sp,
                                    color = Color.Gray
                                )
                            } else {
                                Slider(
                                    value = safeContextIndex.toFloat(),
                                    onValueChange = { contextIndex = it.roundToInt().coerceIn(0, contextSteps.lastIndex) },
                                    valueRange = 0f..contextSteps.lastIndex.toFloat(),
                                    steps = (contextSteps.size - 2).coerceAtLeast(0),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color(0xFF00E676),
                                        activeTrackColor = Color(0xFF00E676)
                                    )
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    val labelCount = minOf(5, contextSteps.size)
                                    val indices = if (labelCount == 1) {
                                        listOf(0)
                                    } else {
                                        (0 until labelCount).map { i ->
                                            (i * contextSteps.lastIndex.toFloat() / (labelCount - 1)).roundToInt()
                                        }.distinct()
                                    }
                                    indices.forEach { idx ->
                                        Text(
                                            formatContextLabel(contextSteps[idx]),
                                            fontSize = 10.sp,
                                            color = if (idx == safeContextIndex) Color(0xFF00E676) else Color.Gray
                                        )
                                    }
                                }
                            }
                        }

                        Column {
                            TuningKnobLabel(
                                title = "Processing power",
                                valueText = "${threadCount.toInt()} cores",
                                help = "More threads can be faster but hotter"
                            )
                            Slider(
                                value = threadCount,
                                onValueChange = { threadCount = it },
                                valueRange = 1f..maxThreads.toFloat(),
                                steps = (maxThreads - 2).coerceAtLeast(0),
                                colors = SliderDefaults.colors(
                                    thumbColor = Color(0xFF00B0FF),
                                    activeTrackColor = Color(0xFF00B0FF)
                                )
                            )
                            Text(
                                "Detected CPU cores: $maxThreads  •  Default: $deviceDefaultThreads (device)",
                                fontSize = 11.sp,
                                color = Color.Gray
                            )
                        }

                        Column {
                            TuningKnobLabel(
                                title = "Hardware acceleration",
                                valueText = when (selectedAccel) {
                                    org.bindx.runtime.engine.AccelerationPreference.AUTO -> "Auto"
                                    org.bindx.runtime.engine.AccelerationPreference.PREFER_GPU -> "GPU"
                                    org.bindx.runtime.engine.AccelerationPreference.PREFER_NPU -> "NPU"
                                    org.bindx.runtime.engine.AccelerationPreference.CPU_ONLY -> "CPU Only"
                                },
                                help = "Choose execution target or let BindX pick the fastest"
                            )
                            Spacer(modifier = Modifier.height(8.dp))

                            val accelOptions = listOf(
                                Triple(
                                    org.bindx.runtime.engine.AccelerationPreference.AUTO,
                                    "Auto (Recommended)",
                                    "Adaptive cascade: selects Hexagon NPU for AOT models, Adreno GPU OpenCL for standard bundles, or CPU."
                                ),
                                Triple(
                                    org.bindx.runtime.engine.AccelerationPreference.PREFER_GPU,
                                    "Prefer GPU (Adreno OpenCL)",
                                    "Fastest for standard LiteRT bundles (~43 tok/s on 8 Elite). Direct OpenCL shader execution."
                                ),
                                Triple(
                                    org.bindx.runtime.engine.AccelerationPreference.PREFER_NPU,
                                    "Prefer NPU (Qualcomm Hexagon)",
                                    "Highest power efficiency. If model lacks AOT QNN subgraphs, LiteRT falls back to runtime compiler plugin."
                                ),
                                Triple(
                                    org.bindx.runtime.engine.AccelerationPreference.CPU_ONLY,
                                    "CPU Only (NEON Vectorized)",
                                    "Bypasses all GPU/NPU drivers (~32 tok/s). Highest compatibility; prevents GPU thermal throttling."
                                )
                            )

                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                accelOptions.forEach { (option, title, desc) ->
                                    val isSelected = selectedAccel == option
                                    Card(
                                        shape = RoundedCornerShape(10.dp),
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (isSelected) Color(0xFF1B2A32) else Color(0xFF252525)
                                        ),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isSelected) Color(0xFF00B0FF) else Color(0xFF37474F)
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { selectedAccel = option }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            RadioButton(
                                                selected = isSelected,
                                                onClick = { selectedAccel = option },
                                                colors = RadioButtonDefaults.colors(
                                                    selectedColor = Color(0xFF00B0FF),
                                                    unselectedColor = Color.Gray
                                                )
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = title,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                                    fontSize = 13.sp,
                                                    color = if (isSelected) Color(0xFF80D8FF) else Color.White
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(
                                                    text = desc,
                                                    fontSize = 11.sp,
                                                    color = if (isSelected) Color(0xFFB0BEC5) else Color.Gray,
                                                    lineHeight = 14.sp
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // TEXT_LLM / VISION: max tokens primary; sampling knobs in Advanced
                        if (isTextLikeSampling) {
                            Column {
                                TuningKnobLabel(
                                    title = "Longest answer allowed",
                                    valueText = "${maxTokens.toInt()}",
                                    help = "Caps how long a single reply can be"
                                )
                                Slider(
                                    value = maxTokens,
                                    onValueChange = { maxTokens = it },
                                    valueRange = ModelTuningPrefs.MAX_TOKENS_MIN.toFloat()..ModelTuningPrefs.MAX_TOKENS_MAX.toFloat(),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color(0xFFAB47BC),
                                        activeTrackColor = Color(0xFFAB47BC)
                                    )
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("256", fontSize = 10.sp, color = Color.Gray)
                                    Text("Default: ${ModelTuningPrefs.DEFAULT_MAX_TOKENS}", fontSize = 10.sp, color = Color(0xFF81C784))
                                    Text("32K", fontSize = 10.sp, color = Color.Gray)
                                }
                            }

                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { advancedExpanded = !advancedExpanded }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        "Advanced (optional)",
                                        color = Color(0xFF80D8FF),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                    Icon(
                                        if (advancedExpanded) Icons.Default.KeyboardArrowUp
                                        else Icons.Default.KeyboardArrowDown,
                                        contentDescription = if (advancedExpanded) "Collapse advanced" else "Expand advanced",
                                        tint = Color(0xFF80D8FF),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                AnimatedVisibility(visible = advancedExpanded) {
                                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                        Column {
                                            TuningKnobLabel(
                                                title = "Creativity",
                                                valueText = String.format("%.2f", temperature),
                                                help = "Lower = more focused/predictable; higher = more varied",
                                                technicalAlias = "temperature"
                                            )
                                            Slider(
                                                value = temperature,
                                                onValueChange = { temperature = (it * 100f).roundToInt() / 100f },
                                                valueRange = ModelTuningPrefs.TEMP_MIN..ModelTuningPrefs.TEMP_MAX,
                                                steps = 199,
                                                colors = SliderDefaults.colors(
                                                    thumbColor = Color(0xFFEF5350),
                                                    activeTrackColor = Color(0xFFEF5350)
                                                )
                                            )
                                            Text("Default: ${ModelTuningPrefs.DEFAULT_TEMPERATURE}", fontSize = 11.sp, color = Color.Gray)
                                        }

                                        Column {
                                            TuningKnobLabel(
                                                title = "Word choice variety",
                                                valueText = "${topK.toInt()}",
                                                help = "How many word options the model considers",
                                                technicalAlias = "top_k"
                                            )
                                            Slider(
                                                value = topK,
                                                onValueChange = { topK = it },
                                                valueRange = ModelTuningPrefs.TOP_K_MIN.toFloat()..ModelTuningPrefs.TOP_K_MAX.toFloat(),
                                                steps = ModelTuningPrefs.TOP_K_MAX - ModelTuningPrefs.TOP_K_MIN - 1,
                                                colors = SliderDefaults.colors(
                                                    thumbColor = Color(0xFFFFA726),
                                                    activeTrackColor = Color(0xFFFFA726)
                                                )
                                            )
                                            Text("Default: ${ModelTuningPrefs.DEFAULT_TOP_K}", fontSize = 11.sp, color = Color.Gray)
                                        }

                                        Column {
                                            TuningKnobLabel(
                                                title = "Answer focus",
                                                valueText = String.format("%.2f", topP),
                                                help = "How narrowly to pick words",
                                                technicalAlias = "top_p"
                                            )
                                            Slider(
                                                value = topP,
                                                onValueChange = { topP = (it * 100f).roundToInt() / 100f },
                                                valueRange = 0f..1f,
                                                steps = 99,
                                                colors = SliderDefaults.colors(
                                                    thumbColor = Color(0xFF26C6DA),
                                                    activeTrackColor = Color(0xFF26C6DA)
                                                )
                                            )
                                            Text("Default: ${ModelTuningPrefs.DEFAULT_TOP_P}", fontSize = 11.sp, color = Color.Gray)
                                        }
                                    }
                                }
                            }
                        }

                        // RAM footprint
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF252525)),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(
                                1.dp,
                                when {
                                    isHighPressure -> Color(0xFFFF5252)
                                    isMildPressure -> Color(0xFFFFA000).copy(alpha = 0.6f)
                                    else -> Color(0xFF333333)
                                }
                            )
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("Estimated RAM Footprint", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
                                    Text(
                                        "$totalEstimatedMb MB",
                                        fontWeight = FontWeight.Bold,
                                        color = when {
                                            isHighPressure -> Color(0xFFFF5252)
                                            isMildPressure -> Color(0xFFFFB74D)
                                            else -> Color(0xFF00E676)
                                        },
                                        fontSize = 13.sp
                                    )
                                }
                                Text("• Weights: $weightMb MB", fontSize = 11.sp, color = Color(0xFFAAAAAA))
                                Text(
                                    "• KV Cache: $kvCacheMb MB (calculated for $contextSize tokens)",
                                    fontSize = 11.sp,
                                    color = Color(0xFFAAAAAA)
                                )
                                Text("• Scratch Buffer: $scratchMb MB", fontSize = 11.sp, color = Color(0xFFAAAAAA))
                                Text(
                                    "• Device Free RAM: $availRamMb MB / $totalRamMb MB Total (${(ofTotal * 100).roundToInt()}% of total)",
                                    fontSize = 11.sp,
                                    color = Color(0xFF80D8FF)
                                )

                                if (isHighPressure) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color(0x33FF5252)
                                    ) {
                                        Text(
                                            "⚠️ High memory pressure: estimated footprint is a large share of total device RAM " +
                                                "(≥75% of total, or exceeds free + reclaimable headroom on a constrained device). " +
                                                "Lower context size to reduce LMK risk.",
                                            color = Color(0xFFFF8A80),
                                            fontSize = 11.sp,
                                            modifier = Modifier.padding(8.dp)
                                        )
                                    }
                                } else if (isMildPressure) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color(0x33FFA000)
                                    ) {
                                        Text(
                                            "ℹ️ Footprint exceeds currently free RAM, but total device memory is ample " +
                                                "(Android can reclaim). Usually fine — lower context only if you see kills or jank.",
                                            color = Color(0xFFFFE0B2),
                                            fontSize = 11.sp,
                                            modifier = Modifier.padding(8.dp)
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        ) {
                            Text(
                                text = "🔒 Privacy: 100% On-Device. BindX operates without internet permission; inference executes locally and prompt data never leaves this device.",
                                fontSize = 11.sp,
                                color = Color(0xFF81C784),
                                lineHeight = 15.sp
                            )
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
                                            Color(0xFF1E1E1E).copy(alpha = 0f),
                                            Color(0xFF1E1E1E)
                                        )
                                    )
                                ),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.KeyboardArrowDown,
                                    contentDescription = "Scroll for more",
                                    tint = Color(0xFF80D8FF),
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    "Scroll for more",
                                    fontSize = 10.sp,
                                    color = Color(0xFF80D8FF),
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Footer: Cancel | Save — short equal-weight labels so text never truncates
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color(0xFF555555)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.Gray),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel", fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    Button(
                        onClick = {
                            val editor = prefs.edit()
                                .putInt(ModelTuningPrefs.ctxKey(model.modelId), contextSize)
                                .putInt(ModelTuningPrefs.threadsKey(model.modelId), threadCount.toInt())
                                .putString(ModelTuningPrefs.accelKey(model.modelId), selectedAccel.name)
                            if (isTextLikeSampling) {
                                editor
                                    .putInt(ModelTuningPrefs.maxTokensKey(model.modelId), maxTokens.toInt())
                                    .putInt(ModelTuningPrefs.topKKey(model.modelId), topK.toInt())
                                    .putFloat(ModelTuningPrefs.topPKey(model.modelId), topP)
                                    .putFloat(ModelTuningPrefs.tempKey(model.modelId), temperature)
                            }
                            editor.apply()

                            app.getSharedPreferences(SafModelLoader.PREFS_DISABLED_MODELS, Context.MODE_PRIVATE)
                                .edit()
                                .putBoolean(model.modelId, !isModelEnabled)
                                .apply()

                            scope.launch(Dispatchers.IO) {
                                if (Modality.isUsable(selectedModality)) {
                                    app.getSharedPreferences(SafModelLoader.PREFS_MODEL_CLASSIFICATIONS, Context.MODE_PRIVATE)
                                        .edit()
                                        .putString("modality_${model.modelId}", selectedModality)
                                        .apply()
                                    app.database.localModelDao().updateModality(
                                        model.modelId,
                                        selectedModality,
                                        available = isModelEnabled
                                    )
                                } else {
                                    app.database.localModelDao().updateAvailability(
                                        model.modelId,
                                        available = isModelEnabled
                                    )
                                }
                            }
                            onToggleEnabled?.invoke(model, isModelEnabled)
                            onDismiss()
                        },
                        enabled = Modality.isUsable(selectedModality),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            "Save",
                            color = Color.Black,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
