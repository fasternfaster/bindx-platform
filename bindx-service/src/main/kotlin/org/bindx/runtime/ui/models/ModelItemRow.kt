package org.bindx.runtime.ui.models

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.core.Modality
import org.bindx.runtime.R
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
) {
    val context = LocalContext.current
    val unclassified = !Modality.isUsable(model.modality)
    val isDisabled = !model.isAvailable

    val tuningPrefs = remember { ModelTuningPrefs.prefs(context) }
    val accelPref = remember(model.modelId) {
        ModelTuningPrefs.resolveAccelerationPreference(tuningPrefs, model.modelId)
    }
    val activeBackend = remember(accelPref) {
        when (accelPref) {
            AccelerationPreference.PREFER_GPU -> "GPU"
            AccelerationPreference.CPU_ONLY -> "CPU"
            AccelerationPreference.PREFER_NPU -> "NPU"
            AccelerationPreference.AUTO -> null
        }
    }

    val optReport = remember(model.fileUriString, model.hasSidecar, model.modality, activeBackend) {
        HardwareAssetMatrix.evaluate(
            modelUriOrPath = model.fileUriString,
            hasSidecar = model.hasSidecar,
            modality = model.modality,
            activeBackend = activeBackend,
        )
    }

    val (compactTargetBadge, compactTargetColor) = remember(optReport) {
        formatCompactHardwareTarget(optReport)
    }

    val formatLabel = remember(model.fileUriString, model.modality) {
        detectModelFormat(model.fileUriString, model.modality)
    }

    val cacheBytes = remember(model.fileUriString, model.modelId) {
        SafModelLoader.getModelCacheSizeBytes(context, model)
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = when {
                unclassified -> Color(0xFF2A2418)
                isDisabled -> Color(0xFF1B1B1B)
                else -> Color(0xFF242424)
            },
        ),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(
            1.dp,
            when {
                unclassified -> Color(0xFFFFB74D).copy(alpha = 0.5f)
                isDisabled -> Color(0xFF2E2E2E)
                else -> Color(0xFF333333)
            },
        ),
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (isDisabled) 0.6f else 1f)
            .clickable { onClick(model) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Line 1: Inactive Icon/Badge (if disabled) + Name + Modality Badge + Format Chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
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
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = model.displayName,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = if (isDisabled) Color(0xFF9E9E9E) else Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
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
                        ModalityChipsRow(
                            primaryModality = model.modality,
                            modalitiesCsv = model.modalitiesCsv.ifBlank { null },
                            compact = true,
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF2C323D),
                        border = BorderStroke(1.dp, Color(0xFF3F4756)),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Icon(
                                painter = painterResource(id = mapFormatToIcon(formatLabel)),
                                contentDescription = null,
                                tint = Color(0xFFB0BEC5),
                                modifier = Modifier.size(11.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = formatLabel,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFFB0BEC5),
                            )
                        }
                    }
                }
            }

            // Line 2: Size (+ cache if any) + Context Window + Tier Badge + Compact Hardware Target
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val sizeText = "${model.sizeBytes / (1024 * 1024)} MB"
                val cacheText = if (cacheBytes > 0) " • ${cacheBytes / (1024 * 1024)} MB cache" else ""
                val ctxText = if (model.contextWindow > 0 && model.modality != Modality.STT && model.modality != Modality.TTS) {
                    val formattedCtx = if (model.contextWindow >= 1024 && model.contextWindow % 1024 == 0) {
                        "${model.contextWindow / 1024}K"
                    } else {
                        "${model.contextWindow}"
                    }
                    " • $formattedCtx ctx"
                } else {
                    ""
                }

                Text(
                    text = "$sizeText$cacheText$ctxText",
                    fontSize = 11.sp,
                    color = if (isDisabled) Color(0xFF757575) else Color(0xFFAAAAAA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )

                Spacer(modifier = Modifier.width(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (model.tier.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF252A34),
                            border = BorderStroke(1.dp, Color(0xFF3D4452)),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                TierLevelBars(
                                    tier = model.tier,
                                    modifier = Modifier.padding(end = 5.dp),
                                )
                                Text(
                                    text = model.tier.uppercase(),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF90A4AE),
                                )
                            }
                        }
                    }

                    val targetBadgeText = if (isDisabled) {
                        compactTargetBadge.replace("🟢", "⚪").replace("🟡", "⚪")
                    } else {
                        compactTargetBadge
                    }
                    val targetBadgeColor = if (isDisabled) Color(0xFF757575) else compactTargetColor

                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (isDisabled) Color(0xFF2B2B2B) else targetBadgeColor.copy(alpha = 0.15f),
                        border = BorderStroke(1.dp, if (isDisabled) Color(0xFF424242) else targetBadgeColor.copy(alpha = 0.4f)),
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
            }
        }
    }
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

internal fun detectModelFormat(fileUriString: String, modality: String? = null): String {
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
        modality.equals(Modality.STT, ignoreCase = true) ||
            clean.contains("sherpa") ||
            clean.contains("zipformer") ||
            clean.contains("conformer") ||
            (clean.contains("nemo") && clean.contains("streaming"))
        )
    return when {
        looksLikeSherpaPackDir -> "ONNX"

        clean.endsWith(".gguf") -> "GGUF"

        clean.endsWith(".litertlm") || clean.endsWith(".tflite") -> "LiteRT"

        clean.endsWith(".onnx") -> "ONNX"

        modality.equals(Modality.STT, ignoreCase = true) &&
            !clean.contains("whisper") -> "ONNX"

        clean.contains("whisper") && (clean.endsWith(".bin") || clean.endsWith(".ggml")) -> "GGML"

        clean.endsWith(".safetensors") -> "Safetensors"

        clean.endsWith(".serialized.bin") || clean.contains("qairt") || clean.contains("geniex") -> "QNN"

        clean.endsWith(".bin") -> "BIN"

        else -> clean.substringAfterLast('.', "").uppercase().ifEmpty { "BIN" }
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
        optReport.badge.contains("GPU", ignoreCase = true) -> "🟢 GPU" to Color(0xFF81C784)
        else -> "🟢 NPU" to Color(0xFF81C784)
    }

    OptimizationTier.SUB_OPTIMAL_FALLBACK -> "🟡 CPU" to Color(0xFFFFB74D)

    OptimizationTier.PLATFORM_NATIVE -> "🟢 CPU" to Color(0xFF81C784)
}

internal fun resolveTierLevel(tier: String): Int = when (tier.trim().lowercase()) {
    "nano", "tiny", "micro" -> 1
    "small" -> 2
    "medium" -> 3
    "large", "xlarge", "flagship" -> 4
    else -> 2
}

@Composable
fun TierLevelBars(
    tier: String,
    modifier: Modifier = Modifier,
    activeColor: Color = Color.White,
    inactiveColor: Color = Color(0xFF546E7A),
) {
    val level = resolveTierLevel(tier)
    Canvas(modifier = modifier.size(width = 8.dp, height = 9.dp)) {
        val barCount = 4
        val barHeight = 1.4.dp.toPx()
        val spacing = 1.0.dp.toPx()
        val cornerRadius = CornerRadius(0.7.dp.toPx(), 0.7.dp.toPx())
        val totalH = barCount * barHeight + (barCount - 1) * spacing
        val startY = (size.height - totalH) / 2f

        for (i in 0 until barCount) {
            val barIndexFromBottom = (barCount - 1) - i
            val isFilled = barIndexFromBottom < level
            val y = startY + i * (barHeight + spacing)
            drawRoundRect(
                color = if (isFilled) activeColor else inactiveColor,
                topLeft = Offset(0f, y),
                size = Size(size.width, barHeight),
                cornerRadius = cornerRadius,
            )
        }
    }
}
