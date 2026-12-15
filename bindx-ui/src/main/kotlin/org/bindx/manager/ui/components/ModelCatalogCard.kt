package org.bindx.manager.ui.components

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.marketplace.HubSearch
import org.bindx.manager.marketplace.HuggingFaceMarketplace
import org.bindx.manager.marketplace.HuggingFaceRepoDetails
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.ModelVariant
import org.bindx.runtime.common.ui.CommonFormatBadge
import org.bindx.runtime.common.ui.CommonGatedBadge
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.CommonRtfBadge
import org.bindx.runtime.common.ui.ToolCallCapability
import org.bindx.runtime.common.ui.CommonSttModeBadge
import org.bindx.runtime.common.ui.CommonTierBadge
import org.bindx.runtime.common.ui.InfoTooltipDialog
import org.bindx.runtime.common.ui.ModelTierBars
import org.bindx.runtime.common.ui.RamEstimatorDialog
import org.bindx.runtime.common.ui.commonFormatIcon
import org.bindx.runtime.common.ui.commonModalityIcon
import org.bindx.runtime.common.ui.estimateCommonModelRam
import org.bindx.runtime.common.ui.formatExplainer
import org.bindx.runtime.common.ui.tierExplainer
import org.bindx.runtime.engine.HardwareAssetMatrix

/**
 * Hugging Face model page for a catalog download URL: `https://huggingface.co/<repo>/resolve/<rev>/<file>` becomes
 * `https://huggingface.co/<repo>`. Non-Hugging-Face URLs are returned unchanged.
 */
fun huggingFaceModelPage(downloadUrl: String): String {
    val url = downloadUrl.substringBefore('?')
    if (!url.contains("huggingface.co")) return downloadUrl
    val repo = url.substringAfter("huggingface.co/")
        .substringBefore("/resolve")
        .substringBefore("/blob")
        .trimEnd('/')
    return if (repo.isBlank()) downloadUrl else "https://huggingface.co/$repo"
}

fun formatStatsCount(count: Int): String = when {
    count >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", count / 1_000_000.0)
    count >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", count / 1_000.0)
    count > 0 -> count.toString()
    else -> ""
}

/**
 * Publisher shown above a catalog model name. A named author wins. Otherwise the owner is the
 * repository id before the first slash, so two cards with the same name stay distinct.
 */
fun catalogRepoAuthor(author: String, repoId: String): String {
    val named = author.trim()
    if (named.isNotEmpty()) return named
    val repo = repoId.trim().trim('/')
    val slash = repo.indexOf('/')
    if (slash <= 0) return ""
    return repo.substring(0, slash).trim()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelCatalogCard(
    model: CatalogModel,
    isFolderSelected: Boolean,
    deviceSoc: String = HardwareAssetMatrix.getSocModel(),
    isInstalled: Boolean = false,
    downloadProgress: Int? = null,
    downloadPaused: Boolean = false,
    onDelete: (() -> Unit)? = null,
    onOpenDetails: (() -> Unit)? = null,
    onDownload: (ModelVariant) -> Unit,
    onStopDownload: ((pause: Boolean) -> Unit)? = null,
) {
    val canonicalDeviceSoc = remember(deviceSoc) { HardwareAssetMatrix.canonicalSocModel(deviceSoc) }
    val context = LocalContext.current
    val app = context.applicationContext as? ModelManagerApp
    var hasHfToken by remember { mutableStateOf(app?.vault?.hasHfToken() == true) }
    var showHfAuthDialog by remember { mutableStateOf(false) }
    var showStopDownload by remember { mutableStateOf(false) }
    val isCompatible = remember(model.targetSoc, deviceSoc) { model.isCompatibleWith(deviceSoc) }

    val variants = rememberSizedVariants(model, deviceSoc)
    var selectedVariant by remember(model.id) {
        mutableStateOf(variants.firstOrNull { it.isDefault } ?: model.activeVariant)
    }
    var userPickedQuant by remember(model.id) { mutableStateOf(false) }
    LaunchedEffect(variants) {
        if (!userPickedQuant) {
            val recommended = variants.firstOrNull { it.isDefault } ?: variants.firstOrNull()
            if (recommended != null && recommended != selectedVariant) selectedVariant = recommended
        } else {
            val match = variants.firstOrNull { it.quant == selectedVariant.quant && it.downloadUrl == selectedVariant.downloadUrl }
            if (match != null && match != selectedVariant) selectedVariant = match
        }
    }
    var showQuantDialog by remember { mutableStateOf(false) }
    var showManifest by remember { mutableStateOf(false) }
    var showOptional by remember { mutableStateOf(false) }
    // Resolve HF Repo identifier for downloads & likes
    val repoId = remember(model.hfRepo, model.downloadUrl) {
        if (model.hfRepo.isNotBlank()) {
            model.hfRepo
        } else if (model.downloadUrl.contains("huggingface.co/")) {
            model.downloadUrl.substringAfter("huggingface.co/").substringBefore("/resolve").substringBefore("/blob").trimEnd('/')
        } else {
            ""
        }
    }
    val hasDownloadFiles = selectedVariant.downloadUrl.isNotBlank() ||
        selectedVariant.packageFiles.isNotEmpty() ||
        model.downloadUrl.isNotBlank() ||
        model.packageFiles.isNotEmpty()
    val canSelectManually = !hasDownloadFiles && repoId.isNotBlank()
    val canDownload = isCompatible && (hasDownloadFiles || canSelectManually)
    fun beginPackageDownload() {
        when {
            model.optionalFiles.isNotEmpty() -> showOptional = true
            model.confirmDownload || canSelectManually -> if (repoId.isNotBlank()) showManifest = true
            hasDownloadFiles -> onDownload(selectedVariant)
        }
    }
    var showRamEstimator by remember { mutableStateOf(false) }
    var showIncompatible by remember { mutableStateOf(false) }

    val formatLabel = remember(selectedVariant.format, model) {
        selectedVariant.format.ifBlank { model.detectFormat() }
    }
    val displaySize = HubSearch.sizeRangeLabel(variants).ifBlank {
        selectedVariant.sizeText.ifBlank { model.sizeText }
    }

    val matchingBenchmark = remember(model.benchmarks, deviceSoc, canonicalDeviceSoc) {
        model.benchmarks[deviceSoc] ?: model.benchmarks[canonicalDeviceSoc]
    }

    val metricText = remember(matchingBenchmark, model.modalityCode) {
        when {
            matchingBenchmark?.tokensPerSec != null -> "⚡ ${matchingBenchmark.tokensPerSec} t/s"

            matchingBenchmark?.rtf != null -> {
                val streamTag = if (matchingBenchmark.isStreaming) " • Stream" else ""
                "⚡ RTF ${matchingBenchmark.rtf}x$streamTag"
            }

            matchingBenchmark?.secondsPerImage != null -> {
                val resTag = if (matchingBenchmark.resolution.isNotBlank()) " (${matchingBenchmark.resolution})" else ""
                "⚡ ${matchingBenchmark.secondsPerImage}s/img$resTag"
            }

            matchingBenchmark?.latencyMs != null -> "⚡ ${matchingBenchmark.latencyMs.toInt()} ms"

            else -> when (model.modalityCode.uppercase()) {
                "STT", "TTS" -> "- RTF"
                "TEXT_TO_IMAGE" -> "- s/img"
                else -> "- t/s"
            }
        }
    }
    val isRtfMetric = remember(matchingBenchmark, model.modalityCode) {
        matchingBenchmark?.rtf != null || (matchingBenchmark == null && model.modalityCode.uppercase() in setOf("STT", "TTS"))
    }

    val weightBytes = HubSearch.cardWeightBytes(variants, selectedVariant, userPickedQuant).let { bytes ->
        if (bytes > 0L) bytes else parseSizeToBytes(model.sizeText)
    }
    val moeCacheMb = remember(model, formatLabel) { model.estimatedMoeCacheMb(formatLabel) }
    val ramEst = remember(context, weightBytes, model.verifiedContext, model.cacheOverheadMb, moeCacheMb) {
        estimateCommonModelRam(
            context = context,
            weightBytes = weightBytes,
            contextSize = model.verifiedContext,
            cacheOverheadMb = model.cacheOverheadMb,
            moeCacheMb = moeCacheMb,
        )
    }

    // HF details & availability state

    var hfDetails by remember { mutableStateOf<HuggingFaceRepoDetails?>(null) }
    var isRemoteAvailable by remember { mutableStateOf(true) }
    var detectedTags by remember(model.id, selectedVariant.downloadUrl, selectedVariant.packageFiles) {
        mutableStateOf(HuggingFaceMarketplace.cachedModalities(repoId, selectedVariant))
    }
    val modalityTags = detectedTags ?: model.displayTags
    LaunchedEffect(repoId) {
        if (repoId.isNotBlank()) {
            hfDetails = HuggingFaceMarketplace.fetchRepoDetails(repoId)
        }
    }
    LaunchedEffect(repoId, selectedVariant.downloadUrl, selectedVariant.packageFiles) {
        if (repoId.isBlank() && selectedVariant.downloadUrl.isBlank()) return@LaunchedEffect
        detectedTags = HuggingFaceMarketplace.modalitiesFor(repoId, selectedVariant, model.displayTags)
    }
    LaunchedEffect(selectedVariant.downloadUrl, model.downloadUrl, isInstalled) {
        val checkUrl = selectedVariant.downloadUrl.ifBlank { model.downloadUrl }
        if (checkUrl.isNotBlank() && !isInstalled) {
            isRemoteAvailable = HuggingFaceMarketplace.probeDownloadUrl(checkUrl)
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = onOpenDetails != null) { onOpenDetails?.invoke() },
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Line 1: author and compatibility badge, then the model name and modality badge
            val authorLabel = catalogRepoAuthor(model.author, repoId)
            val incompatibleLabel = model.incompatibleLabel?.trim().orEmpty()
            Column(modifier = Modifier.fillMaxWidth()) {
                if (authorLabel.isNotEmpty() || incompatibleLabel.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = authorLabel,
                            color = Color(0xFFB0BEC5),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (incompatibleLabel.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            IncompatibleBadge(
                                label = incompatibleLabel,
                                onClick = { showIncompatible = true },
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = model.name,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (model.verified) {
                            Text(
                                "Verified",
                                color = Color(0xFF80D8FF),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp,
                            )
                        }
                        if (model.isGated) {
                            CommonGatedBadge(
                                hasToken = hasHfToken,
                                onClick = { showHfAuthDialog = true },
                            )
                        }
                        if (model.sttMode.isNotBlank()) {
                            CommonSttModeBadge(sttMode = model.sttMode)
                        }
                        CommonModalityBadge(
                            modalityCode = modalityTags.firstOrNull() ?: model.modalityCode,
                            taskTag = if (detectedTags == null) model.taskTag else "",
                            taskColor = model.taskColor,
                            modalitiesCsv = if (detectedTags == null) model.modalitiesCsv else modalityTags.drop(1).joinToString(","),
                            callsTools = ToolCallCapability.showsIcon(
                                ToolCallCapability.fact(
                                    formatLabel,
                                    selectedVariant.downloadUrl.ifBlank { model.downloadUrl },
                                    webApi = false,
                                    protocol = "",
                                    ggufSupportsTools = null,
                                ),
                            ),
                        )
                    }
                }
            }

            // Line 2: Specs (Format Badge leading, Size, RAM Badge, Context, Tier Badge trailing)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (formatLabel.isNotBlank()) {
                        CommonFormatBadge(formatLabel = formatLabel)
                    }

                    if (displaySize.isNotBlank()) {
                        Text(
                            text = "• $displaySize",
                            fontSize = 11.sp,
                            color = Color(0xFFAAAAAA),
                        )
                    }

                    if (weightBytes > 0L) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = when {
                                ramEst.isHighPressure -> Color(0xFF3B1818)
                                ramEst.isMildPressure -> Color(0xFF332A15)
                                else -> Color(0xFF1E2822)
                            },
                            border = BorderStroke(
                                1.dp,
                                when {
                                    ramEst.isHighPressure -> Color(0xFFFF5252).copy(alpha = 0.6f)
                                    ramEst.isMildPressure -> Color(0xFFFFB74D).copy(alpha = 0.6f)
                                    else -> Color(0xFF00E676).copy(alpha = 0.4f)
                                },
                            ),
                            modifier = Modifier.clickable { showRamEstimator = true },
                        ) {
                            Text(
                                text = "RAM ~${ramEst.totalEstimatedMb}M",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = when {
                                    ramEst.isHighPressure -> Color(0xFFFF8A80)
                                    ramEst.isMildPressure -> Color(0xFFFFB74D)
                                    else -> Color(0xFF81C784)
                                },
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        }
                    }

                    if (model.verifiedContext > 0 && model.modalityCode.contains("LLM", ignoreCase = true)) {
                        Text(
                            text = "• ${model.verifiedContext} ctx",
                            fontSize = 11.sp,
                            color = Color(0xFF80CBC4),
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                if (model.tier.isNotBlank()) {
                    CommonTierBadge(tier = model.tier)
                }
            }

            // Line 3: Metric (Left) | Likes/Downloads + Quant + Actions (Right)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (isRtfMetric) {
                    CommonRtfBadge(text = metricText)
                } else {
                    Text(
                        text = metricText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF00E676),
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val details = hfDetails
                    if (details != null && (details.downloads > 0 || details.likes > 0)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            if (details.downloads > 0) {
                                Text(
                                    "⬇ ${formatStatsCount(details.downloads)}",
                                    fontSize = 11.sp,
                                    color = Color(0xFF90CAF9),
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            if (details.likes > 0) {
                                Text(
                                    "❤ ${formatStatsCount(details.likes)}",
                                    fontSize = 11.sp,
                                    color = Color(0xFFF48FB1),
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                    if (variants.size > 1 && !isInstalled) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF1E293B),
                            border = BorderStroke(1.dp, Color(0xFF475569)),
                            modifier = Modifier.clickable { showQuantDialog = true },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    selectedVariant.quant,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF94A3B8),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 140.dp),
                                )
                                Icon(
                                    Icons.Default.ArrowDropDown,
                                    contentDescription = "Select Quant",
                                    tint = Color(0xFF94A3B8),
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }

                    if (onDelete != null) {
                        IconButton(onClick = onDelete, modifier = Modifier.size(26.dp)) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Delete ${model.name}",
                                tint = Color(0xFFFF5252),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    } else if (isInstalled) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = "Installed",
                            tint = Color(0xFF00E676),
                            modifier = Modifier.size(18.dp),
                        )
                    } else if (downloadPaused) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Pause,
                                contentDescription = "Paused",
                                tint = Color(0xFFFFB74D),
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                "${downloadProgress ?: 0}%",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFFB74D),
                                maxLines = 1,
                            )
                            IconButton(
                                onClick = { onDownload(selectedVariant) },
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(
                                    Icons.Default.Download,
                                    contentDescription = "Resume download",
                                    tint = Color(0xFF00E676),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            if (onStopDownload != null) {
                                TextButton(
                                    onClick = { showStopDownload = true },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    modifier = Modifier.height(26.dp),
                                ) {
                                    Text("Cancel", color = Color(0xFFFF5252), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    } else if (downloadProgress != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                progress = { if (downloadProgress > 0) downloadProgress / 100f else 0.1f },
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color(0xFF00B0FF),
                            )
                            if (downloadProgress > 0) {
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    "$downloadProgress%",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF00B0FF),
                                    maxLines = 1,
                                )
                            }
                            if (onStopDownload != null) {
                                Spacer(modifier = Modifier.width(4.dp))
                                TextButton(
                                    onClick = { showStopDownload = true },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    modifier = Modifier.height(26.dp),
                                ) {
                                    Text("Cancel", color = Color(0xFFFF5252), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            } else if (downloadProgress <= 0) {
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    "...",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF00B0FF),
                                )
                            }
                        }
                    } else if (!isRemoteAvailable) {
                        IconButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.size(26.dp),
                        ) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = "Remote model asset not yet available on Hugging Face",
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        IconButton(
                            onClick = { beginPackageDownload() },
                            enabled = canDownload,
                            modifier = Modifier.size(26.dp),
                        ) {
                            Icon(
                                if (isFolderSelected || canSelectManually) Icons.Default.Download else Icons.Default.Folder,
                                contentDescription = when {
                                    canSelectManually -> "Select files"
                                    isFolderSelected -> "Download"
                                    else -> "Set folder"
                                },
                                tint = if (canDownload) model.taskColor else Color(0xFF757575),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showOptional && model.optionalFiles.isNotEmpty()) {
        OptionalFilesDialog(
            modelName = model.name,
            description = model.optionalDescription,
            files = model.optionalFiles,
            confirmLabel = if (isFolderSelected) "Download" else "Continue",
            onConfirm = { selected ->
                showOptional = false
                val merged = model.withOptional(selected, selectedVariant)
                val bytes = merged.sizeBytes
                onDownload(
                    merged.copy(sizeText = if (bytes > 0L) HubSearch.sizeText(bytes) else merged.sizeText),
                )
            },
            onDismiss = { showOptional = false },
        )
    }

    if (showManifest && (model.confirmDownload || canSelectManually) && repoId.isNotBlank()) {
        DownloadManifestDialog(
            modelName = model.name,
            repoId = repoId,
            variant = selectedVariant,
            confirmLabel = if (isFolderSelected) "Download" else "Continue",
            onConfirm = { edited ->
                showManifest = false
                selectedVariant = edited
                onDownload(edited)
            },
            onDismiss = { showManifest = false },
        )
    }

    if (showQuantDialog && variants.isNotEmpty()) {
        QuantSelectionDialog(
            modelName = model.name,
            variants = variants,
            selectedVariant = selectedVariant,
            onVariantSelected = {
                selectedVariant = it
                userPickedQuant = true
            },
            onDismiss = { showQuantDialog = false },
        )
    }

    if (showRamEstimator) {
        RamEstimatorDialog(
            context = context,
            modelName = model.name,
            weightBytes = weightBytes,
            initialContext = model.verifiedContext,
            cacheOverheadMb = model.cacheOverheadMb,
            moeCacheMb = moeCacheMb,
            onDismiss = { showRamEstimator = false },
        )
    }

    if (showStopDownload) {
        DownloadStopDialog(
            onPause = {
                showStopDownload = false
                onStopDownload?.invoke(true)
            },
            onCancel = {
                showStopDownload = false
                onStopDownload?.invoke(false)
            },
            onDismiss = { showStopDownload = false },
        )
    }

    if (showIncompatible) {
        InfoTooltipDialog(
            title = "Not compatible: ${model.incompatibleLabel.orEmpty()}",
            infoText = model.incompatibleReason.orEmpty(),
            onDismiss = { showIncompatible = false },
        )
    }

    if (showHfAuthDialog) {
        HuggingFaceAuthDialog(
            modelName = model.name,
            repoId = repoId,
            onDismiss = { showHfAuthDialog = false },
            onTokenUpdated = {
                hasHfToken = app?.vault?.hasHfToken() == true
            },
        )
    }
}

@Composable
private fun IncompatibleBadge(label: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = Color(0x33FFB74D),
        border = BorderStroke(1.dp, Color(0xFFFFB74D)),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
        ) {
            Icon(
                Icons.Default.Warning,
                contentDescription = "Not compatible: $label",
                tint = Color(0xFFFFB74D),
                modifier = Modifier.size(10.dp),
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = label,
                color = Color(0xFFFFB74D),
                fontWeight = FontWeight.Bold,
                fontSize = 9.sp,
            )
        }
    }
}

private fun parseSizeToBytes(sizeText: String): Long {
    val clean = sizeText.trim().uppercase()
    return when {
        clean.endsWith("GB") -> {
            val num = clean.removeSuffix("GB").trim().toDoubleOrNull() ?: return 0L
            (num * 1024.0 * 1024.0 * 1024.0).toLong()
        }

        clean.endsWith("MB") -> {
            val num = clean.removeSuffix("MB").trim().toDoubleOrNull() ?: return 0L
            (num * 1024.0 * 1024.0).toLong()
        }

        else -> 0L
    }
}

/** Fills blank variant sizes from that repository's file tree, then marks the quant that fits this phone. */
@Composable
fun rememberSizedVariants(model: CatalogModel, deviceSoc: String): List<ModelVariant> {
    val context = LocalContext.current
    val ramBytes = remember {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager?.getMemoryInfo(info)
        info.totalMem
    }
    val repoId = remember(model.hfRepo, model.downloadUrl) {
        when {
            model.hfRepo.isNotBlank() -> model.hfRepo

            model.downloadUrl.contains("huggingface.co/") ->
                model.downloadUrl
                    .substringAfter("huggingface.co/")
                    .substringBefore("/resolve")
                    .substringBefore("/blob")
                    .trimEnd('/')

            else -> ""
        }
    }
    var variants by remember(model.id, model.variants, deviceSoc, ramBytes) {
        mutableStateOf(HubSearch.markRecommended(model.variants, deviceSoc, ramBytes))
    }
    LaunchedEffect(repoId, model.id, deviceSoc, ramBytes) {
        if (repoId.isBlank()) return@LaunchedEffect
        if (model.variants.none { it.sizeBytes <= 0L && it.sizeText.isBlank() }) return@LaunchedEffect
        val sizes = HuggingFaceMarketplace.fetchFileSizes(repoId)
        if (sizes.isEmpty()) return@LaunchedEffect
        variants = HubSearch.markRecommended(HubSearch.applyFileSizes(model.variants, sizes), deviceSoc, ramBytes)
    }
    return variants
}
