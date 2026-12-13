package org.bindx.runtime.ui.models

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.CommonFormatBadge
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.CommonTierBadge
import org.bindx.runtime.common.ui.InfoTooltipDialog
import org.bindx.runtime.storage.AssetCategory
import org.bindx.runtime.storage.AssetLoadStatus
import org.bindx.runtime.storage.ModelAssetItem
import org.bindx.runtime.storage.ModelFolderSummary

/**
 * Collapsible specifications, badges, and loaded folder-asset breakdown for Model Tuning.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelMetadataCard(
    modelId: String,
    modality: String,
    modalitiesCsv: String,
    tier: String,
    formatLabel: String,
    family: String = "",
    sizeBytes: Long,
    filePath: String,
    contextWindow: Int,
    folderSummary: ModelFolderSummary? = null,
    isCloud: Boolean = false,
    providerName: String = "",
    apiProtocol: String = "",
    expanded: Boolean = true,
    onExpandedChange: (Boolean) -> Unit = {},
) {
    var otherFilesExpanded by remember(modelId) { mutableStateOf(false) }
    var badgeInfoDialog by remember(modelId) { mutableStateOf<Pair<String, String>?>(null) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1C2127)),
        border = BorderStroke(1.dp, Color(0xFF2D3640)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onExpandedChange(!expanded) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Model Specifications & Metadata",
                    color = Color(0xFF80D8FF),
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                )
                Icon(
                    if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) {
                        "Collapse Model Specifications & Metadata"
                    } else {
                        "Expand Model Specifications & Metadata"
                    },
                    tint = Color(0xFF80D8FF),
                    modifier = Modifier.size(20.dp),
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (formatLabel.isNotBlank()) {
                    CommonFormatBadge(formatLabel = formatLabel)
                }
                if (tier.isNotBlank()) {
                    CommonTierBadge(tier = tier, height = 28.dp)
                }
                if (family.isNotBlank()) {
                    MetadataPillBadge(
                        text = family,
                        textColor = Color(0xFFB0BEC5),
                        containerColor = Color(0xFF252A34),
                        borderColor = Color(0xFF3D4452),
                        onClick = { badgeInfoDialog = architectureExplainer(family) },
                    )
                }
                if (!Modality.isUsable(modality) && modalitiesCsv.isBlank()) {
                    MetadataPillBadge(
                        text = "Unclassified",
                        textColor = Color(0xFFFFCC80),
                        containerColor = Color(0x33FFA000),
                        borderColor = Color(0xFFFFB74D),
                        onClick = {
                            badgeInfoDialog = "Unclassified Modality" to
                                "BindX could not automatically determine this model's modality from its weight headers or sidecar JSON. " +
                                "Select a modality above or generate a sidecar JSON so apps can discover and route to it."
                        },
                    )
                }
                if (!isCloud && folderSummary != null) {
                    val missingAssets = folderSummary.assets.filter { it.status == AssetLoadStatus.MISSING }
                    val loadedAssets = folderSummary.assets.filter { it.status == AssetLoadStatus.LOADED }
                    if (missingAssets.isNotEmpty()) {
                        MetadataPillBadge(
                            text = "${missingAssets.size} missing",
                            textColor = Color(0xFFFF7043),
                            containerColor = Color(0x22FF7043),
                            borderColor = Color(0xFFFF7043),
                            onClick = {
                                val list = missingAssets.joinToString("\n") { "• ${it.roleLabel}: ${it.fileName}" }
                                badgeInfoDialog = "Missing Model Components (${missingAssets.size})" to
                                    "Required or manifest-declared files could not be found in the model folder:\n\n$list"
                            },
                        )
                    } else if (loadedAssets.isNotEmpty()) {
                        MetadataPillBadge(
                            text = "${loadedAssets.size} loaded",
                            textColor = Color(0xFF81C784),
                            containerColor = Color(0x2281C784),
                            borderColor = Color(0xFF4CAF50),
                            onClick = {
                                val list = loadedAssets.joinToString("\n") { "• ${it.roleLabel}: ${it.fileName}" }
                                badgeInfoDialog = "Loaded Model Components (${loadedAssets.size})" to
                                    "Active files detected in the model folder and paired for loading (weights, projectors, drafts, sidecars, configs, graphs, or voice packs):\n\n$list"
                            },
                        )
                    }
                } else if (isCloud && providerName.isNotBlank()) {
                    MetadataPillBadge(
                        text = providerName,
                        textColor = Color(0xFF80D8FF),
                        containerColor = Color(0x2280D8FF),
                        borderColor = Color(0xFF3A6073),
                        leadingIcon = Icons.Default.Cloud,
                        onClick = {
                            val proto = humanizeApiProtocol(apiProtocol)
                            badgeInfoDialog = "Cloud Provider: $providerName" to
                                "This model is served remotely via your configured $providerName Web API endpoint using the $proto protocol, rather than loading local weights on-device."
                        },
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isCloud) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SpecMetricTile(
                                label = "Provider",
                                value = providerName.ifBlank { "Web API" },
                                modifier = Modifier.weight(1f),
                            )
                            SpecMetricTile(
                                label = "Protocol",
                                value = humanizeApiProtocol(apiProtocol),
                                modifier = Modifier.weight(1f),
                            )
                            SpecMetricTile(
                                label = "Native Context",
                                value = formatContextCompact(contextWindow),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SpecMetricTile(
                                label = "Weights",
                                value = formatBytesCompact(sizeBytes),
                                modifier = Modifier.weight(1f),
                            )
                            SpecMetricTile(
                                label = "Native Context",
                                value = formatContextCompact(contextWindow),
                                modifier = Modifier.weight(1f),
                            )
                            val engine = folderSummary?.manifestEngine
                            if (!engine.isNullOrBlank()) {
                                SpecMetricTile(
                                    label = "Engine",
                                    value = humanizeEngineName(engine),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        if (folderSummary?.manifestEngine?.contains("TensorFold", ignoreCase = true) == true) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SpecMetricTile(
                                    label = "Acceleration",
                                    value = "Vulkan GPU",
                                    modifier = Modifier.weight(1f),
                                )
                                SpecMetricTile(
                                    label = "MoE Streaming",
                                    value = "Always On",
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Model ID",
                            fontSize = 11.sp,
                            color = Color(0xFF78909C),
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = modelId,
                            fontSize = 11.sp,
                            color = Color(0xFFCFD8DC),
                            modifier = Modifier.weight(1f),
                        )
                    }

                    if (!isCloud) {
                        HorizontalDivider(color = Color(0xFF2A333D))

                        if (folderSummary != null) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = if (folderSummary.isDedicatedFolder) "Model Package" else "Loaded Assets",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFCFD8DC),
                                )
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Folder,
                                        contentDescription = null,
                                        tint = Color(0xFF78909C),
                                        modifier = Modifier
                                            .padding(top = 1.dp)
                                            .size(14.dp),
                                    )
                                    Text(
                                        text = folderSummary.folderDisplayPath.ifBlank { filePath },
                                        fontSize = 11.sp,
                                        color = Color(0xFF90A4AE),
                                    )
                                }

                                folderSummary.assets.forEach { item ->
                                    FolderAssetRow(
                                        item = item,
                                        onStatusClick = { status ->
                                            badgeInfoDialog = assetStatusExplainer(status)
                                        },
                                    )
                                }

                                if (folderSummary.otherFiles.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { otherFilesExpanded = !otherFilesExpanded }
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = "+${folderSummary.otherFiles.size} other file${if (folderSummary.otherFiles.size == 1) "" else "s"} in folder",
                                            fontSize = 11.sp,
                                            color = Color(0xFF78909C),
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Icon(
                                            imageVector = if (otherFilesExpanded) {
                                                Icons.Default.KeyboardArrowUp
                                            } else {
                                                Icons.Default.KeyboardArrowDown
                                            },
                                            contentDescription = null,
                                            tint = Color(0xFF78909C),
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    AnimatedVisibility(visible = otherFilesExpanded) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.padding(top = 2.dp),
                                        ) {
                                            folderSummary.otherFiles.forEach { fileName ->
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = Color(0xFF14181D),
                                                    border = BorderStroke(1.dp, Color(0xFF26303A)),
                                                ) {
                                                    Text(
                                                        text = fileName,
                                                        fontSize = 10.sp,
                                                        color = Color(0xFF90A4AE),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Folder,
                                    contentDescription = null,
                                    tint = Color(0xFF78909C),
                                    modifier = Modifier
                                        .padding(top = 1.dp)
                                        .size(14.dp),
                                )
                                Text(
                                    text = filePath,
                                    fontSize = 11.sp,
                                    color = Color(0xFF90A4AE),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    badgeInfoDialog?.let { (title, infoText) ->
        InfoTooltipDialog(
            title = title,
            infoText = infoText,
            onDismiss = { badgeInfoDialog = null },
        )
    }
}

@Composable
private fun MetadataPillBadge(
    text: String,
    textColor: Color,
    containerColor: Color,
    borderColor: Color,
    leadingIcon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = if (onClick != null) Modifier.clickable { onClick() } else Modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(11.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = text,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SpecMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF14181D),
        border = BorderStroke(1.dp, Color(0xFF26303A)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                fontSize = 10.sp,
                color = Color(0xFF78909C),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FolderAssetRow(
    item: ModelAssetItem,
    onStatusClick: (AssetLoadStatus) -> Unit,
) {
    val (icon, iconTint) = categoryIconAndTint(item.category, item.status)
    val borderColor = when (item.status) {
        AssetLoadStatus.MISSING -> Color(0xFFFF7043).copy(alpha = 0.55f)
        AssetLoadStatus.LOADED -> Color(0xFF26303A)
        AssetLoadStatus.AVAILABLE -> Color(0xFF242D36)
        AssetLoadStatus.UNUSED -> Color(0xFF222830)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF14181D),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = item.roleLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (item.status == AssetLoadStatus.UNUSED) Color(0xFF90A4AE) else Color.White,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    AssetStatusBadge(
                        status = item.status,
                        onClick = { onStatusClick(item.status) },
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    item.capabilityTags.forEach { tag ->
                        CommonModalityBadge(
                            modalityCode = tag,
                            compact = true,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    }
                }
                val subtitle = if (!item.detail.isNullOrBlank()) {
                    "${item.fileName} • ${item.detail}"
                } else {
                    item.fileName
                }
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = if (item.status == AssetLoadStatus.MISSING) Color(0xFFFFAB91) else Color(0xFF90A4AE),
                )
            }
            item.sizeBytes?.takeIf { it > 0L }?.let { bytes ->
                Text(
                    text = formatBytesCompact(bytes),
                    fontSize = 11.sp,
                    color = Color(0xFF78909C),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun AssetStatusBadge(
    status: AssetLoadStatus,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (label, textColor, containerColor) = when (status) {
        AssetLoadStatus.LOADED -> Triple("Loaded", Color(0xFF81C784), Color(0x2281C784))
        AssetLoadStatus.AVAILABLE -> Triple("Present", Color(0xFF80D8FF), Color(0x2280D8FF))
        AssetLoadStatus.UNUSED -> Triple("Unused", Color(0xFF90A4AE), Color(0x2290A4AE))
        AssetLoadStatus.MISSING -> Triple("Missing", Color(0xFFFF7043), Color(0x22FF7043))
    }
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = containerColor,
        modifier = modifier.clickable { onClick() },
    ) {
        Text(
            text = label,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            color = textColor,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

private fun assetStatusExplainer(status: AssetLoadStatus): Pair<String, String> = when (status) {
    AssetLoadStatus.LOADED ->
        "Status: Loaded" to "This component was detected in the model folder and is actively paired for loading by BindX."
    AssetLoadStatus.AVAILABLE ->
        "Status: Present" to "This companion configuration or metadata file is present in the model folder for reference or tokenizer support."
    AssetLoadStatus.UNUSED ->
        "Status: Unused" to "This file is present in the model folder (such as a compiled graph for a different chipset) and is not loaded on this device."
    AssetLoadStatus.MISSING ->
        "Status: Missing" to "This required or manifest-declared file is missing from the model folder. Some capabilities may be unavailable until it is added."
}

private fun categoryIconAndTint(
    category: AssetCategory,
    status: AssetLoadStatus,
): Pair<ImageVector, Color> {
    if (status == AssetLoadStatus.MISSING) {
        val icon = when (category) {
            AssetCategory.WEIGHTS -> Icons.Default.Memory
            AssetCategory.PROJECTOR -> Icons.Default.AutoAwesome
            AssetCategory.DRAFT -> Icons.Default.Bolt
            AssetCategory.SIDECAR -> Icons.Default.Description
            AssetCategory.GRAPH -> Icons.Default.Hub
            AssetCategory.CONFIG -> Icons.Default.Tune
            AssetCategory.VOICES -> Icons.Default.RecordVoiceOver
        }
        return icon to Color(0xFFFF7043)
    }
    return when (category) {
        AssetCategory.WEIGHTS -> Icons.Default.Memory to Color(0xFF80D8FF)
        AssetCategory.PROJECTOR -> Icons.Default.AutoAwesome to Color(0xFFCE93D8)
        AssetCategory.DRAFT -> Icons.Default.Bolt to Color(0xFFFFCC80)
        AssetCategory.SIDECAR -> Icons.Default.Description to Color(0xFF81C784)
        AssetCategory.GRAPH -> Icons.Default.Hub to if (status == AssetLoadStatus.UNUSED) Color(0xFF78909C) else Color(0xFF4DD0E1)
        AssetCategory.CONFIG -> Icons.Default.Tune to Color(0xFF90A4AE)
        AssetCategory.VOICES -> Icons.Default.RecordVoiceOver to Color(0xFFA5D6A7)
    }
}

private fun architectureExplainer(family: String): Pair<String, String> {
    val clean = family.trim()
    val norm = clean.lowercase()
    val familyNote = when {
        norm.startsWith("gemma") ->
            "\n\nGemma models use Google's Gemma transformer architecture (with sliding-window / global attention and multimodal vision/audio projectors on Gemma 3n / Gemma 4)."
        norm.startsWith("qwen") ->
            "\n\nQwen models use Alibaba's Qwen transformer architecture with grouped-query attention (GQA) and extended context support."
        norm.startsWith("llama") ->
            "\n\nLlama models use Meta's Llama transformer architecture with RoPE positional embeddings and grouped-query attention."
        norm.startsWith("lfm") ->
            "\n\nLFM (Liquid Foundation Model) uses Liquid AI's hybrid convolutional/attention architecture, with optional vision, audio, and speech-out graphs."
        norm.startsWith("phi") ->
            "\n\nPhi models use Microsoft's compact transformer architecture tuned for reasoning efficiency on mobile hardware."
        norm.startsWith("mistral") ->
            "\n\nMistral models use Mistral AI's transformer architecture with grouped-query and sliding-window attention."
        norm.startsWith("deepseek") ->
            "\n\nDeepSeek models use DeepSeek's transformer/MoE architecture, often paired with multi-head latent attention or reasoning templates."
        else -> ""
    }
    return "Architecture: $clean" to
        "The model architecture (family) identifier is parsed directly from the model's weight headers. " +
        "It determines the tensor layout, attention and KV-cache memory math, and which runtime engine backends can load it.$familyNote"
}

internal fun humanizeEngineName(engine: String): String = when (engine.trim().uppercase()) {
    "PHONON_ONNX" -> "Phonon ONNX"
    "LLAMA_CPP" -> "llama.cpp"
    "SHERPA_ONNX" -> "Sherpa ONNX"
    "WHISPER_CPP" -> "whisper.cpp"
    "GENIE_QAIRT", "GENIE" -> "Genie NPU"
    "EPCONTEXT_INPAINT" -> "EPContext"
    "STABLE_DIFFUSION_CPP" -> "SD.cpp"
    "PIPER" -> "Piper"
    "QNN" -> "QNN"
    "TENSORFOLD", "TENSORFOLD VULKAN" -> "TensorFold"
    else -> engine
}

private fun humanizeApiProtocol(apiProtocol: String): String = when (apiProtocol.trim().uppercase()) {
    "OPENAI_CHAT" -> "OpenAI Chat"
    "OPENAI_RESPONSES" -> "OpenAI Resp"
    "ANTHROPIC_MESSAGES" -> "Anthropic"
    "GEMINI" -> "Gemini"
    "" -> "Web API"
    else -> apiProtocol
}

internal fun formatBytesCompact(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.0f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

internal fun formatContextCompact(tokens: Int): String {
    if (tokens <= 0) return "—"
    return if (tokens >= 1024 && tokens % 1024 == 0) {
        "${tokens / 1024}K"
    } else {
        String.format(Locale.US, "%,d", tokens)
    }
}
