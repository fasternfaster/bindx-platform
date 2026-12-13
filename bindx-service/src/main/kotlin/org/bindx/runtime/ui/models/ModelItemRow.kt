package org.bindx.runtime.ui.models

import android.content.SharedPreferences
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.core.Modality
import org.bindx.runtime.R
import org.bindx.runtime.common.ModalityFavorites
import org.bindx.runtime.common.ui.BindXModelCard
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.FavoriteCardMark
import org.bindx.runtime.common.ui.favoriteModalitiesShown
import org.bindx.runtime.common.ui.modalityOutlineColor
import org.bindx.runtime.common.ui.modelTierLevel
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.AccelerationPreference
import org.bindx.runtime.engine.HardwareAssetMatrix
import org.bindx.runtime.engine.OptimizationReport
import org.bindx.runtime.engine.OptimizationTier
import org.bindx.runtime.storage.SafModelLoader
import org.bindx.runtime.ui.components.ModalityChipsRow

@Composable
fun ModelItemRow(
    model: LocalModelEntity,
    onClick: (LocalModelEntity) -> Unit,
    modifier: Modifier = Modifier,
    cacheRevision: Int = 0,
    callsTools: Boolean = false,
) {
    val context = LocalContext.current
    val unclassified = !Modality.isUsable(model.modality)
    val isDisabled = !model.isAvailable

    val tuningPrefs = remember { ModelTuningPrefs.prefs(context) }
    var favoriteBook by remember { mutableStateOf(ModalityFavoriteStore.read(tuningPrefs)) }
    DisposableEffect(tuningPrefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == ModalityFavoriteStore.PREF_KEY) {
                favoriteBook = ModalityFavoriteStore.read(tuningPrefs)
            }
        }
        tuningPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { tuningPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val accelKey = remember(model.modelId) { ModelTuningPrefs.accelKey(model.modelId) }
    // SPEC_AST AST-05.4.2: observe accel_$modelId so the compact chip refreshes on save
    // without leaving the Models tab (remember(modelId) alone never re-reads prefs).
    var accelPref by remember(model.modelId) {
        mutableStateOf(ModelTuningPrefs.resolveAccelerationPreference(tuningPrefs, model.modelId))
    }
    DisposableEffect(tuningPrefs, accelKey) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == accelKey) {
                accelPref = ModelTuningPrefs.resolveAccelerationPreference(tuningPrefs, model.modelId)
            }
        }
        tuningPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { tuningPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val activeBackend = remember(accelPref) {
        when (accelPref) {
            AccelerationPreference.PREFER_GPU -> "GPU"
            AccelerationPreference.CPU_ONLY -> "CPU"
            AccelerationPreference.PREFER_NPU -> "NPU"
            AccelerationPreference.AUTO -> null
        }
    }

    val optReport = remember(model.fileUriString, model.hasSidecar, model.modality, activeBackend, accelPref) {
        HardwareAssetMatrix.evaluate(
            modelUriOrPath = model.fileUriString,
            hasSidecar = model.hasSidecar,
            modality = model.modality,
            activeBackend = activeBackend,
            preference = accelPref,
        )
    }

    val (compactTargetBadge, compactTargetColor) = remember(optReport) {
        formatCompactHardwareTarget(optReport)
    }

    val formatLabel = remember(model.fileUriString, model.modality) {
        detectModelFormat(model.fileUriString, model.modality)
    }

    // AST-05.4.1: the file URI and model id stay put when litert_cache is purged.
    val cacheBytes = remember(model.fileUriString, model.modelId, cacheRevision) {
        SafModelLoader.getModelCacheSizeBytes(context, model)
    }

    val isCloud = model.isCloud || model.fileUriString.startsWith("webapi://")
    val favoriteTags = favoriteModalitiesShown(
        favoriteBook.modalitiesFor(
            model.modelId,
            ModalityFavorites.sourceKey(model.modelId, model.fileUriString, isCloud),
        ),
        model.modality,
        model.modalitiesCsv,
    )
    val missingMeta = remember(model.hasSidecar, model.modality, model.modalitiesCsv, model.contextWindow, model.fileUriString, isCloud) {
        if (isCloud) emptyList() else missingRequiredMetadata(model.hasSidecar, model.modality, model.modalitiesCsv, model.contextWindow, model.fileUriString)
    }
    val isSidecarRequired = !isCloud && (unclassified || missingMeta.isNotEmpty())
    val isCacheRequired = remember(model.fileUriString, optReport, cacheBytes, isCloud) {
        !isCloud && isModelCacheRequired(
            fileUriString = model.fileUriString,
            optReportBadge = optReport.badge,
            cacheBytes = cacheBytes,
        )
    }
    var showCacheExplanation by remember { mutableStateOf(false) }
    var showCloudExplanation by remember { mutableStateOf(false) }

    val sizeText = if (isCloud) "" else "${model.sizeBytes / (1024 * 1024)} MB"
    val cacheText = if (!isCloud && cacheBytes > 0) " • ${cacheBytes / (1024 * 1024)} MB cache" else ""
    val ctxText = if (model.contextWindow > 0 && model.modality != Modality.STT && model.modality != Modality.TTS) {
        val formattedCtx = if (model.contextWindow >= 1024 && model.contextWindow % 1024 == 0) {
            "${model.contextWindow / 1024}K"
        } else {
            "${model.contextWindow}"
        }
        if (isCloud) "$formattedCtx ctx" else " • $formattedCtx ctx"
    } else {
        ""
    }
    val isChecking = isCloud && model.classificationError?.startsWith("Connectivity check", ignoreCase = true) == true
    val isCloudInaccessible = isCloud && (!model.isAvailable || model.classificationError != null) && !isChecking
    val (cloudBadgeText, cloudBadgeColor) = resolveCloudBadge(model.isAvailable, model.classificationError)
    val targetBadgeText = if (isCloud) {
        cloudBadgeText
    } else if (isDisabled) {
        compactTargetBadge.replace("🟢", "⚪").replace("🟡", "⚪")
    } else {
        compactTargetBadge
    }
    val targetBadgeColor = if (isCloud) {
        cloudBadgeColor
    } else if (isDisabled) {
        Color(0xFF757575)
    } else {
        compactTargetColor
    }
    val stateStroke = when {
        isCloudInaccessible -> Color(0xFFFF5252).copy(alpha = 0.5f)
        isChecking -> Color(0xFFFFB74D).copy(alpha = 0.5f)
        unclassified -> Color(0xFFFFB74D).copy(alpha = 0.5f)
        isDisabled -> Color(0xFF2E2E2E)
        else -> null
    }

    val displayDetail = if (isCloud) {
        val providerPart = if (model.providerName.isNotBlank()) model.providerName else "Web API"
        val errorPart = if ((isCloudInaccessible || isChecking) && !model.classificationError.isNullOrBlank()) " • ${model.classificationError}" else ""
        if (ctxText.isNotBlank()) "$providerPart$errorPart • $ctxText" else "$providerPart$errorPart"
    } else {
        model.classificationError ?: "$sizeText$cacheText$ctxText"
    }

    BindXModelCard(
        name = model.displayName,
        detail = displayDetail,
        formatLabel = if (isCloud) "" else formatLabel,
        formatIcon = if (isCloud) null else painterResource(mapFormatToIcon(formatLabel)),
        outlineColor = modalityOutlineColor(model.modality, model.modalitiesCsv),
        onClick = { onClick(model) },
        modifier = modifier.alpha(if (isDisabled) 0.6f else 1f),
        selected = false,
        containerColor = when {
            unclassified -> Color(0xFF2A2418)
            isDisabled -> Color(0xFF1B1B1B)
            else -> Color(0xFF242424)
        },
        nameColor = if (isDisabled) Color(0xFF9E9E9E) else Color.White,
        detailColor = if (isDisabled) Color(0xFF757575) else Color(0xFFAAAAAA),
        tier = model.tier,
        strokeColor = stateStroke,
        leading = if (favoriteTags.isEmpty() && !isDisabled) {
            null
        } else {
            {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (favoriteTags.isNotEmpty()) FavoriteCardMark(favoriteTags)
                    if (isDisabled) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF323232),
                            border = BorderStroke(1.dp, Color(0xFF484848)),
                            modifier = Modifier.size(18.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.Block,
                                    contentDescription = "Model Disabled",
                                    tint = Color(0xFFB0BEC5),
                                    modifier = Modifier.size(11.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        modality = {
            if (unclassified) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = Color(0xFF3E2723),
                    border = BorderStroke(1.dp, Color(0xFFFFB74D).copy(alpha = 0.6f)),
                ) {
                    Text(
                        text = "Needs Setup",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFFCC80),
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            } else {
                CommonModalityBadge(
                    modalityCode = model.modality,
                    modalitiesCsv = model.modalitiesCsv,
                    callsTools = callsTools,
                )
            }
        },
        line2Extra = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isSidecarRequired) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF3E1C14),
                        border = BorderStroke(1.dp, Color(0xFFFF7043).copy(alpha = 0.7f)),
                        modifier = Modifier.clickable { onClick(model) },
                    ) {
                        Text(
                            text = "Sidecar Required",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFFF8A65),
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                        )
                    }
                } else if (isCacheRequired) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF1E2838),
                        border = BorderStroke(1.dp, Color(0xFF64B5F6).copy(alpha = 0.7f)),
                        modifier = Modifier.clickable { showCacheExplanation = true },
                    ) {
                        Text(
                            text = "⚡ Cache Required",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF90CAF9),
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (isDisabled) Color(0xFF2B2B2B) else targetBadgeColor.copy(alpha = 0.15f),
                    border = BorderStroke(
                        1.dp,
                        if (isDisabled) Color(0xFF424242) else targetBadgeColor.copy(alpha = 0.4f),
                    ),
                    modifier = if (isCloud) Modifier.clickable { showCloudExplanation = true } else Modifier,
                ) {
                    Text(
                        text = targetBadgeText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = targetBadgeColor,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            }
            if (showCloudExplanation) {
                val epProvider = if (model.providerName.isNotBlank()) model.providerName else "Remote Endpoint"
                val title = when {
                    isCloudInaccessible -> "Web API Disconnected"
                    isChecking -> "Checking Connectivity"
                    else -> "Web API Model"
                }
                val infoText = when {
                    isCloudInaccessible -> {
                        val err = model.classificationError?.takeIf { it.isNotBlank() } ?: "Endpoint server is unreachable or timed out."
                        "Failed to communicate with $epProvider:\n\n$err\n\nPlease verify that your server is running, the host address is accessible, and your API key (if required) is valid."
                    }

                    isChecking -> {
                        "Connectivity check in progress for $epProvider. Verifying endpoint reachability and model availability..."
                    }

                    else -> {
                        "This model is hosted remotely on $epProvider and accessed over Web API. Prompt tokens and streaming responses pass securely through the Model Manager gateway without granting network permissions to the BindX daemon."
                    }
                }
                org.bindx.runtime.common.ui.InfoTooltipDialog(
                    title = title,
                    infoText = infoText,
                    onDismiss = { showCloudExplanation = false },
                )
            }
            if (showCacheExplanation) {
                org.bindx.runtime.common.ui.InfoTooltipDialog(
                    title = "Acceleration Cache Required",
                    infoText = "This model is configured to run on accelerated hardware (${optReport.badge}). Before first token generation or during warm-up, runtime shaders / microkernels compile into binary cache files (in litert_cache/ or application storage). Initial inference will compile and populate this cache automatically.",
                    onDismiss = { showCacheExplanation = false },
                )
            }
        },
    )
}

/**
 * Backward compatibility overload for existing call signatures.
 */
@Composable
fun ModelItemRow(
    model: LocalModelEntity,
    onRename: (LocalModelEntity) -> Unit,
    onTune: (LocalModelEntity) -> Unit,
    onDelete: (LocalModelEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    ModelItemRow(
        model = model,
        onClick = onTune,
        modifier = modifier,
    )
}

internal fun resolveCloudBadge(isAvailable: Boolean, classificationError: String?): Pair<String, Color> {
    val isChecking = classificationError?.startsWith("Connectivity check", ignoreCase = true) == true
    val isInaccessible = (!isAvailable || classificationError != null) && !isChecking
    val text = when {
        isInaccessible -> "☁️❌ API"
        isChecking -> "☁️⏳ API"
        else -> "☁️ API"
    }
    val color = when {
        isInaccessible -> Color(0xFFFF5252)
        isChecking -> Color(0xFFFFB74D)
        else -> Color(0xFF80D8FF)
    }
    return text to color
}

internal fun detectModelFormat(fileUriString: String, modality: String? = null): String {
    if (fileUriString.startsWith("webapi://")) return "API"
    val clean = fileUriString.lowercase().trimEnd('/')
    val leaf = clean.substringAfterLast('/').substringAfterLast('\\')
    val hasKnownWeightExt = listOf(
        ".gguf",
        ".litertlm",
        ".tflite",
        ".onnx",
        ".bin",
        ".ggml",
        ".safetensors",
        ".task",
    ).any { leaf.endsWith(it) }
    // Sherpa STT packs use a directory URI (no weight extension) — treat as ONNX (AST-01.5).
    val looksLikeSherpaPackDir = !hasKnownWeightExt && (
        modality.equals(Modality.STT, ignoreCase = true) || modality.equals(Modality.TTS, ignoreCase = true) ||
            clean.contains("sherpa") || clean.contains("phonon") ||
            clean.contains("zipformer") ||
            clean.contains("conformer") ||
            (clean.contains("nemo") && clean.contains("streaming"))
        )
    return when {
        looksLikeSherpaPackDir -> "ONNX"

        clean.endsWith(".gguf") -> "GGUF"

        clean.endsWith(".litertlm") || clean.endsWith(".tflite") -> "LiteRT"

        clean.endsWith(".onnx") -> "ONNX"

        // STT on a .bin/.ggml only comes from a Whisper GGML header or a Whisper sidecar (AST-02.2.5).
        modality.equals(Modality.STT, ignoreCase = true) &&
            (leaf.endsWith(".bin") || leaf.endsWith(".ggml")) -> "GGML"

        modality.equals(Modality.STT, ignoreCase = true) &&
            !clean.contains("whisper") -> "ONNX"

        clean.contains("whisper") && (clean.endsWith(".bin") || clean.endsWith(".ggml")) -> "GGML"

        clean.endsWith(".safetensors") -> "Safetensors"

        (leaf == "config.json" || leaf.endsWith("%2fconfig.json")) && (
            clean.contains("qwen4") ||
                org.bindx.runtime.storage.TensorFoldPackPath.isTensorFoldUri(fileUriString)
            ) -> "TensorFold"

        clean.endsWith(".serialized.bin") || clean.contains("qairt") || clean.contains("geniex") -> "QNN"

        // EPContext diffusion / inpaint models (e.g. realvis51-inpaint-npu-8elite) run on QNN NPU via ORT
        modality.equals(Modality.TEXT_TO_IMAGE, ignoreCase = true) || modality.equals(Modality.IMAGE_EDIT, ignoreCase = true) -> "QNN"

        clean.endsWith(".bin") -> "BIN"

        else -> {
            val candidate = clean.substringAfterLast('.', "").uppercase()
            if (candidate.isBlank() || candidate.contains('/') || candidate.contains('\\') || candidate.contains('%') || candidate.length > 12) {
                "BIN"
            } else {
                candidate
            }
        }
    }
}

internal fun mapFormatToIcon(format: String): Int = when (format.uppercase()) {
    "GGUF" -> R.drawable.ic_fmt_gguf
    "LITERT", "TFLITE" -> R.drawable.ic_fmt_litert
    "ONNX" -> R.drawable.ic_fmt_onnx
    "SAFETENSORS" -> R.drawable.ic_fmt_safetensors
    else -> R.drawable.ic_fmt_bin
}

internal fun formatCompactHardwareTarget(optReport: OptimizationReport): Pair<String, Color> = when (optReport.tier) {
    OptimizationTier.FULLY_ACCELERATED -> when {
        // IMG-01.2.2.1: NPU-only (e.g. diffusion) never maps to CPU/GPU.
        optReport.badge.contains("NPU", ignoreCase = true) -> "🟢 NPU" to Color(0xFF81C784)

        optReport.badge.contains("GPU", ignoreCase = true) -> "🟢 GPU" to Color(0xFF81C784)

        else -> "🟢 NPU" to Color(0xFF81C784)
    }

    OptimizationTier.SUB_OPTIMAL_FALLBACK -> "🟡 CPU" to Color(0xFFFFB74D)

    OptimizationTier.PLATFORM_NATIVE -> "🟢 CPU" to Color(0xFF81C784)
}

internal fun resolveTierLevel(tier: String): Int = modelTierLevel(tier)

internal fun isModelCacheRequired(
    fileUriString: String,
    optReportBadge: String,
    cacheBytes: Long,
): Boolean {
    if (cacheBytes > 0L) return false
    val clean = fileUriString.lowercase().trimEnd('/')
    val isLiteRt = clean.endsWith(".litertlm") || clean.endsWith(".tflite")
    if (!isLiteRt) return false
    return optReportBadge.contains("GPU", ignoreCase = true) ||
        optReportBadge.contains("NPU", ignoreCase = true)
}
