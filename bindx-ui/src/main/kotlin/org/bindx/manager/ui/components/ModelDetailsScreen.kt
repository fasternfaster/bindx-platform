package org.bindx.manager.ui.components

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.auth.HuggingFaceAccessChecker
import org.bindx.manager.auth.HuggingFaceOAuthClient
import org.bindx.manager.auth.ModelAccessStatus
import org.bindx.manager.downloader.downloadFraction
import org.bindx.manager.downloader.downloadStatusLine
import org.bindx.manager.downloader.optionalAddLabel
import org.bindx.manager.downloader.scanOptionalFolder
import org.bindx.manager.marketplace.HubSearch
import org.bindx.manager.marketplace.HuggingFaceMarketplace
import org.bindx.manager.marketplace.HuggingFaceRepoDetails
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.ModelVariant
import org.bindx.manager.ui.model.OptionalFile
import org.bindx.manager.ui.readme.ReadmeHtml
import org.bindx.manager.ui.readme.ReadmeRemoteImage
import org.bindx.runtime.common.ui.CommonFormatBadge
import org.bindx.runtime.common.ui.CommonGatedBadge
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.CommonRtfBadge
import org.bindx.runtime.common.ui.ToolCallCapability
import org.bindx.runtime.common.ui.CommonModalityFlowGraphic
import org.bindx.runtime.common.ui.CommonSttModeBadge
import org.bindx.runtime.common.ui.CommonTierBadge
import org.bindx.runtime.common.ui.ModelTierBars
import org.bindx.runtime.common.ui.RamEstimatorDialog
import org.bindx.runtime.common.ui.commonFormatIcon
import org.bindx.runtime.common.ui.commonModalityIcon
import org.bindx.runtime.common.ui.estimateCommonModelRam
import org.bindx.runtime.common.ui.markdown.CommonMarkdownRenderer
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
import org.bindx.runtime.engine.HardwareAssetMatrix

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelDetailsScreen(
    model: CatalogModel,
    isFolderSelected: Boolean,
    deviceSoc: String = HardwareAssetMatrix.getSocModel(),
    isInstalled: Boolean = false,
    downloadProgress: Int? = null,
    downloadPaused: Boolean = false,
    downloadBytes: Long = 0L,
    downloadTotalBytes: Long = 0L,
    downloadBytesPerSecond: Long = 0L,
    showAccessPreview: Boolean = false,
    modifier: Modifier = Modifier,
    modelsTreeUri: Uri? = null,
    onBack: () -> Unit,
    onDownload: (ModelVariant) -> Unit,
    onAddOptional: (List<OptionalFile>) -> Unit = {},
    onStopDownload: (pause: Boolean) -> Unit = {},
    onTestInPlayground: (() -> Unit)? = null,
    onTuneInHub: (() -> Unit)? = null,
) {
    BackHandler(enabled = true, onBack = onBack)
    val context = LocalContext.current
    val app = context.applicationContext as? ModelManagerApp
    var hasHfToken by remember { mutableStateOf(app?.vault?.hasHfToken() == true) }
    var showHfAuthDialog by remember { mutableStateOf(false) }
    var showStopDownload by remember { mutableStateOf(false) }
    val tokenRevision by (app?.vault?.hfTokenRevision)?.collectAsState() ?: remember { mutableIntStateOf(0) }
    var resumeTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val canonicalDeviceSoc = remember(deviceSoc) { HardwareAssetMatrix.canonicalSocModel(deviceSoc) }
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
    var addingOptional by remember { mutableStateOf(false) }
    var optionalFolderFound by remember(model.id) { mutableStateOf(false) }
    var presentOptional by remember(model.id) { mutableStateOf(emptySet<String>()) }
    val downloadActive = downloadPaused || downloadProgress != null
    LaunchedEffect(model.id, modelsTreeUri, isInstalled, downloadProgress, downloadPaused, resumeTick) {
        val uri = modelsTreeUri
        if (!isInstalled || uri == null || model.optionalFiles.isEmpty()) {
            optionalFolderFound = false
            presentOptional = emptySet()
            return@LaunchedEffect
        }
        val scan = withContext(Dispatchers.IO) {
            scanOptionalFolder(context, uri, model.id, model.optionalFiles)
        }
        optionalFolderFound = scan.folderFound
        presentOptional = scan.present
    }
    val missingOptional = model.optionalFiles.any { it.path !in presentOptional }
    val showAddOptional = optionalFolderFound && isInstalled && missingOptional && !downloadActive
    // Resolve HF Repo identifier
    val repoId = remember(model.hfRepo, model.downloadUrl) {
        if (model.hfRepo.isNotBlank()) {
            model.hfRepo
        } else if (model.downloadUrl.contains("huggingface.co/")) {
            model.downloadUrl.substringAfter("huggingface.co/").substringBefore("/resolve").substringBefore("/blob").trimEnd('/')
        } else {
            ""
        }
    }
    var treeSizes by remember(repoId) { mutableStateOf<Map<String, Long>>(emptyMap()) }
    LaunchedEffect(repoId) {
        treeSizes = if (repoId.isBlank()) emptyMap() else HuggingFaceMarketplace.fetchFileSizes(repoId)
    }
    val filesList = remember(selectedVariant, model.packageFiles, treeSizes) {
        val fromVariant = HubSearch.detailPackageFiles(selectedVariant)
        val listed = if (selectedVariant.packageFiles.isEmpty() && model.packageFiles.isNotEmpty()) {
            model.packageFiles
        } else {
            fromVariant
        }
        HubSearch.withFileSizes(listed, treeSizes).filter { it.isCompatibleWith() }
    }
    val hasDownloadFiles = filesList.isNotEmpty() ||
        selectedVariant.downloadUrl.isNotBlank() ||
        selectedVariant.packageFiles.isNotEmpty()
    val canSelectManually = !hasDownloadFiles && repoId.isNotBlank()
    fun beginPackageDownload() {
        addingOptional = false
        when {
            model.optionalFiles.isNotEmpty() -> showOptional = true
            model.confirmDownload || canSelectManually -> if (repoId.isNotBlank()) showManifest = true
            hasDownloadFiles -> onDownload(selectedVariant)
        }
    }
    var showRamEstimator by remember { mutableStateOf(false) }
    var manifestExpanded by remember { mutableStateOf(false) }
    var benchmarksExpanded by remember { mutableStateOf(false) }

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
        if (bytes > 0L) bytes else parseSize(model.sizeText)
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

    // HF details & access state

    var hfDetails by remember(repoId) { mutableStateOf<HuggingFaceRepoDetails?>(null) }
    var isLoadingHf by remember { mutableStateOf(false) }
    var detectedTags by remember(model.id, selectedVariant.downloadUrl, selectedVariant.packageFiles) {
        mutableStateOf(HuggingFaceMarketplace.cachedModalities(repoId, selectedVariant))
    }
    val modalityTags = detectedTags ?: model.displayTags
    val modalityCode = modalityTags.firstOrNull() ?: model.modalityCode
    val modalitiesCsv = modalityTags.drop(1).joinToString(",")
    var accessStatus by remember { mutableStateOf(ModelAccessStatus.GRANTED) }
    val debuggable = remember(context) {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
    var accessPreview by remember { mutableStateOf<ModelAccessStatus?>(null) }

    val activeUrl = remember(selectedVariant.downloadUrl, model.downloadUrl) {
        selectedVariant.downloadUrl.ifBlank { model.downloadUrl }
    }

    LaunchedEffect(activeUrl, tokenRevision, resumeTick, accessPreview) {
        val preview = accessPreview
        if (preview != null) {
            accessStatus = preview
            return@LaunchedEffect
        }
        hasHfToken = app?.vault?.hasHfToken() == true
        if (model.isGated || activeUrl.contains("huggingface.co")) {
            val token = app?.vault?.getHfToken()
            accessStatus = HuggingFaceAccessChecker.checkAccess(activeUrl, token)
        } else {
            accessStatus = ModelAccessStatus.GRANTED
        }
    }

    LaunchedEffect(repoId, selectedVariant.downloadUrl, selectedVariant.packageFiles) {
        if (repoId.isBlank()) return@LaunchedEffect
        isLoadingHf = hfDetails == null
        val details = hfDetails ?: HuggingFaceMarketplace.fetchRepoDetails(repoId)
        hfDetails = details
        isLoadingHf = false
        detectedTags = HuggingFaceMarketplace.modalitiesFor(repoId, selectedVariant, model.displayTags)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF141414))
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        // Fixed Top App Bar
        Surface(
            color = Color(0xFF1A1A1A),
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, Color(0xFF262626)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        "Model Details",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        softWrap = false,
                    )

                    // Quant name uses the leftover width. Download keeps its own line.
                    Row(
                        modifier = Modifier.weight(1f).padding(start = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        if (variants.size > 1 && !isInstalled) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF262626),
                                border = BorderStroke(1.dp, Color(0xFF3F4756)),
                                modifier = Modifier.weight(1f, fill = false).clickable { showQuantDialog = true },
                            ) {
                                QuantChipLabel(selectedVariant.quant)
                            }
                        }

                        if (isInstalled) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0x2200E676),
                                border = BorderStroke(1.dp, Color(0xFF00E676)),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Default.Check, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        "Installed",
                                        color = Color(0xFF00E676),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        } else if (!downloadActive && accessStatus == ModelAccessStatus.AUTH_REQUIRED) {
                            Button(
                                onClick = { showHfAuthDialog = true },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFD21E), contentColor = Color.Black),
                                shape = RoundedCornerShape(6.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text("🤗 Connect HF", fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1, softWrap = false)
                            }
                        } else if (!downloadActive && accessStatus == ModelAccessStatus.LICENSE_REQUIRED) {
                            Button(
                                onClick = {
                                    HuggingFaceOAuthClient.openLicenseAgreement(context, repoId)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFB74D), contentColor = Color.Black),
                                shape = RoundedCornerShape(6.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text("📜 Accept License", fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1, softWrap = false)
                            }
                        } else if (!downloadActive) {
                            Button(
                                onClick = { beginPackageDownload() },
                                enabled = hasDownloadFiles || canSelectManually,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (canSelectManually) Color(0xFFFFB74D) else Color(0xFF00E676),
                                    contentColor = Color.Black,
                                ),
                                shape = RoundedCornerShape(6.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    if (isFolderSelected || canSelectManually) Icons.Default.Download else Icons.Default.Folder,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    when {
                                        canSelectManually -> "Select Files"
                                        isFolderSelected -> "Download"
                                        else -> "Set Folder"
                                    },
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
                if (showAddOptional) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Button(
                            onClick = {
                                addingOptional = true
                                showOptional = true
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676), contentColor = Color.Black),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                optionalAddLabel(model.optionalFiles.map { it.path }),
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                if (downloadActive) {
                    Spacer(modifier = Modifier.height(8.dp))
                    DownloadActionRow(
                        paused = downloadPaused,
                        percent = downloadProgress ?: 0,
                        downloadedBytes = downloadBytes,
                        totalBytes = downloadTotalBytes,
                        bytesPerSecond = downloadBytesPerSecond.toDouble(),
                        onResume = { onDownload(selectedVariant) },
                        onCancel = { showStopDownload = true },
                    )
                }
            }
        }

        // Scrollable Content
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScrollWithIndicator(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (debuggable && showAccessPreview) {
                AccessPreviewRow(selected = accessPreview, onSelect = { accessPreview = it })
            }
            // Summary Header Card (Matches Level 1 card layout with badges, metrics, likes/downloads, and HF button)
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Line 1: Header (Model Name + Modality Badge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = model.name,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 16.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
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
                                modalityCode = modalityCode,
                                taskTag = if (detectedTags == null) model.taskTag else "",
                                taskColor = model.taskColor,
                                modalitiesCsv = modalitiesCsv,
                                callsTools = ToolCallCapability.showsIcon(
                                    ToolCallCapability.fact(
                                        formatLabel,
                                        activeUrl,
                                        webApi = false,
                                        protocol = "",
                                        ggufSupportsTools = null,
                                    ),
                                ),
                            )
                        }
                    }

                    // Line 2: Specs (Format Badge, Size, RAM Badge, Context, Tier Badge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (formatLabel.isNotBlank()) {
                                CommonFormatBadge(formatLabel = formatLabel)
                            }
                            if (displaySize.isNotBlank()) {
                                Text(text = "• $displaySize", fontSize = 11.sp, color = Color(0xFFAAAAAA))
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
                                Text(text = "• ${model.verifiedContext} ctx", fontSize = 11.sp, color = Color(0xFF80CBC4))
                            }
                        }

                        if (model.tier.isNotBlank()) {
                            CommonTierBadge(tier = model.tier)
                        }
                    }

                    // Line 3: Metric (Left) | Likes/Downloads + 🤗 View on HF Link (Right)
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

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val details = hfDetails
                            if (details != null && (details.downloads > 0 || details.likes > 0)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    if (details.downloads > 0) {
                                        Text("⬇ ${formatStatsCount(details.downloads)}", fontSize = 11.sp, color = Color(0xFF90CAF9))
                                    }
                                    if (details.likes > 0) {
                                        Text("❤ ${formatStatsCount(details.likes)}", fontSize = 11.sp, color = Color(0xFFF48FB1))
                                    }
                                }
                            }

                            if (repoId.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF2C323D),
                                    border = BorderStroke(1.dp, Color(0xFF475569)),
                                    modifier = Modifier.clickable {
                                        runCatching {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://huggingface.co/$repoId")))
                                        }
                                    },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text("🤗 HF ↗", fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Test / Tune Action Row directly above Modality Flow Card
            if (isInstalled && (onTestInPlayground != null || onTuneInHub != null)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onTestInPlayground != null) {
                        Button(
                            onClick = onTestInPlayground,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00B0FF), contentColor = Color.Black),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Test in Playground", fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
                        }
                    }

                    if (onTuneInHub != null) {
                        OutlinedButton(
                            onClick = onTuneInHub,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF80D8FF)),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Icon(imageVector = Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Tune in BindX", fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }
            }

            // Modality Flow Graphic
            CommonModalityFlowGraphic(
                tags = modalityTags,
                modifier = Modifier.fillMaxWidth(),
            )

            // Collapsible Benchmarks Section
            if (model.benchmarks.isNotEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF202020)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { benchmarksExpanded = !benchmarksExpanded },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column {
                                Text("Verified Benchmarks", color = Color(0xFF00E676), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                matchingBenchmark?.let { bm ->
                                    val dev = if (bm.device.isNotBlank()) " (${bm.device})" else ""
                                    Text("Top Match: ${canonicalDeviceSoc}$dev", color = Color.White, fontSize = 12.sp)
                                }
                            }
                            Icon(
                                if (benchmarksExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = Color(0xFFAAAAAA),
                            )
                        }

                        AnimatedVisibility(visible = benchmarksExpanded) {
                            Column(modifier = Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                model.benchmarks.forEach { (soc, bm) ->
                                    val stat = when {
                                        bm.tokensPerSec != null -> "${bm.tokensPerSec} t/s"
                                        bm.rtf != null -> "RTF ${bm.rtf}x"
                                        bm.secondsPerImage != null -> "${bm.secondsPerImage}s/img"
                                        bm.latencyMs != null -> "${bm.latencyMs.toInt()} ms"
                                        else -> "N/A"
                                    }
                                    val devStr = if (bm.device.isNotBlank()) " (${bm.device})" else ""
                                    val srcStr = if (bm.source.isNotBlank()) " [Src: ${bm.source}]" else ""
                                    Text("• $soc$devStr: $stat$srcStr", fontSize = 11.sp, color = Color(0xFFB0BEC5))
                                }
                            }
                        }
                    }
                }
            }

            // Collapsible Download Manifest Section
            if (filesList.isNotEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF202020)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { manifestExpanded = !manifestExpanded },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "Download Package Manifest (${filesList.size} ${if (filesList.size == 1) "file" else "files"})",
                                color = Color(0xFF90CAF9),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Icon(
                                if (manifestExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = Color(0xFFAAAAAA),
                            )
                        }

                        AnimatedVisibility(visible = manifestExpanded) {
                            Column(modifier = Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                filesList.forEach { f ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        ManifestFileLabel(
                                            path = f.path.ifBlank { f.downloadUrl },
                                            modifier = Modifier.weight(1f).clipToBounds(),
                                            nameColor = Color(0xFFB0BEC5),
                                            nameSize = 11.sp,
                                            bullet = true,
                                            nameMaxLines = 2,
                                        )
                                        val sizeLabel = HubSearch.sizeText(f.sizeBytes)
                                        if (sizeLabel.isNotBlank()) {
                                            Text(
                                                sizeLabel,
                                                color = Color(0xFFAAAAAA),
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(start = 8.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (repoId.isNotBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF202020)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "Download Package Manifest (0 files)",
                            color = Color(0xFFFFB74D),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "No compatible model files were detected automatically. You can pick files manually from the repository.",
                            color = Color(0xFFB0BEC5),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                        OutlinedButton(
                            onClick = { showManifest = true },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF80D8FF)),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("Select files manually", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // Download Notice Banner
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFF2A2315),
                border = BorderStroke(1.dp, Color(0xFFFFB74D).copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "⚠️ Note: Links in the readme below may download unbundled raw weights missing BindX sidecars or tokenizer components. Use the Download button above for verified on-device bundles.",
                        fontSize = 11.sp,
                        color = Color(0xFFFFCC80),
                        lineHeight = 15.sp,
                    )
                }
            }

            // Live Model Card / README Markdown Card
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Color(0xFF2D2D2D)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Model Card & Readme", color = Color(0xFF80D8FF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    val readme = hfDetails?.cardText
                    val readmeMarkdown = remember(readme, repoId) {
                        readme?.let { ReadmeHtml.toMarkdown(it, repoId) }
                    }
                    if (!readmeMarkdown.isNullOrBlank()) {
                        CommonMarkdownRenderer(
                            markdown = readmeMarkdown,
                            renderImageBlock = { alt, url -> ReadmeRemoteImage(alt = alt, url = url) },
                        )
                    } else if (isLoadingHf) {
                        Text("Loading README from Hugging Face...", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                    } else {
                        Text(model.description, color = Color(0xFFCBD5E1), fontSize = 12.sp, lineHeight = 16.sp)
                    }
                }
            }

            // Model License & Repository Information Card (At the very bottom)
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF202020)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("License & Source", color = Color(0xFF80D8FF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    val licenseName = hfDetails?.license?.ifBlank { null } ?: "Open model license (refer to source repository)"
                    Text("• License: $licenseName", fontSize = 12.sp, color = Color.White)
                    if (repoId.isNotBlank()) {
                        Text("• Repository: $repoId", fontSize = 12.sp, color = Color(0xFFB0BEC5))
                    }
                    val authorName = hfDetails?.author?.ifBlank { null } ?: model.author.ifBlank { null }
                    if (authorName != null) {
                        Text("• Author / Organization: $authorName", fontSize = 12.sp, color = Color(0xFFB0BEC5))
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
            installedPaths = if (addingOptional) presentOptional else emptySet(),
            onConfirm = { selected ->
                showOptional = false
                if (addingOptional) {
                    addingOptional = false
                    if (selected.isNotEmpty()) onAddOptional(selected)
                } else {
                    val merged = model.withOptional(selected, selectedVariant)
                    val bytes = merged.sizeBytes
                    onDownload(
                        merged.copy(sizeText = if (bytes > 0L) HubSearch.sizeText(bytes) else merged.sizeText),
                    )
                }
            },
            onDismiss = {
                showOptional = false
                addingOptional = false
            },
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
                onStopDownload(true)
            },
            onCancel = {
                showStopDownload = false
                onStopDownload(false)
            },
            onDismiss = { showStopDownload = false },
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
private fun DownloadActionRow(
    paused: Boolean,
    percent: Int,
    downloadedBytes: Long,
    totalBytes: Long,
    bytesPerSecond: Double,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val shown = percent.coerceIn(0, 100)
    val status = downloadStatusLine(paused, shown, downloadedBytes, totalBytes, bytesPerSecond)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (paused) {
            HeaderActionButton("Resume", Color(0xFF00E676), Color.Black, onResume)
        }
        HeaderActionButton("Cancel", Color(0xFFFF5252), Color.White, onCancel)
    }
    Text(
        text = status,
        color = Color(0xFFECEFF1),
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 2,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    )
    LinearProgressIndicator(
        progress = { downloadFraction(downloadedBytes, totalBytes, shown, paused) },
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp),
        color = DownloadProgressGreen,
        trackColor = Color(0xFF333333),
    )
}

@Composable
private fun QuantChipLabel(label: String) {
    Layout(
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
        content = {
            Text(
                label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF00E676),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
            Icon(
                Icons.Default.ArrowDropDown,
                contentDescription = null,
                tint = Color(0xFF00E676),
                modifier = Modifier.size(16.dp),
            )
        },
    ) { measurables, constraints ->
        val icon = measurables[1].measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = constraints.maxHeight))
        val textMax = (constraints.maxWidth - icon.width).coerceAtLeast(0)
        val text = measurables[0].measure(Constraints(maxWidth = textMax, maxHeight = constraints.maxHeight))
        val width = (text.width + icon.width).coerceAtMost(constraints.maxWidth)
        val height = maxOf(text.height, icon.height)
        layout(width, height) {
            text.placeRelative(0, (height - text.height) / 2)
            icon.placeRelative(text.width, (height - icon.height) / 2)
        }
    }
}

@Composable
private fun HeaderActionButton(
    label: String,
    container: Color,
    content: Color,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.height(28.dp),
        colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content),
        shape = RoundedCornerShape(6.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
    ) {
        Text(label, fontWeight = FontWeight.Bold, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun AccessPreviewRow(
    selected: ModelAccessStatus?,
    onSelect: (ModelAccessStatus?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Access preview", color = Color(0xFF888888), fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "Live" to null,
                "Sign-in" to ModelAccessStatus.AUTH_REQUIRED,
                "License" to ModelAccessStatus.LICENSE_REQUIRED,
                "Granted" to ModelAccessStatus.GRANTED,
            ).forEach { (label, status) ->
                val on = selected == status
                TextButton(
                    onClick = { onSelect(status) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(28.dp),
                ) {
                    Text(
                        label,
                        color = if (on) Color(0xFF80D8FF) else Color(0xFF888888),
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

private fun parseSize(sizeText: String): Long {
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
