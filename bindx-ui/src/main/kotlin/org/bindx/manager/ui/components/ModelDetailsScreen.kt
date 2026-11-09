package org.bindx.manager.ui.components

import android.content.Intent
import android.net.Uri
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
import androidx.activity.compose.BackHandler
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.auth.HuggingFaceAccessChecker
import org.bindx.manager.auth.HuggingFaceOAuthClient
import org.bindx.manager.auth.ModelAccessStatus
import org.bindx.manager.marketplace.HuggingFaceMarketplace
import org.bindx.manager.marketplace.HuggingFaceRepoDetails
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.ModelVariant
import org.bindx.runtime.common.ui.CommonFormatBadge
import org.bindx.runtime.common.ui.CommonGatedBadge
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.CommonModalityFlowGraphic
import org.bindx.runtime.common.ui.CommonSttModeBadge
import org.bindx.runtime.common.ui.CommonTierBadge
import org.bindx.runtime.common.ui.ModelTierBars
import org.bindx.runtime.common.ui.RamEstimatorDialog
import org.bindx.runtime.common.ui.commonFormatIcon
import org.bindx.runtime.common.ui.commonModalityIcon
import org.bindx.runtime.common.ui.estimateCommonModelRam
import org.bindx.runtime.common.ui.markdown.CommonMarkdownRenderer
import org.bindx.runtime.engine.HardwareAssetMatrix

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelDetailsScreen(
    model: CatalogModel,
    isFolderSelected: Boolean,
    deviceSoc: String = HardwareAssetMatrix.getSocModel(),
    isInstalled: Boolean = false,
    downloadProgress: Int? = null,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    onDownload: (ModelVariant) -> Unit,
) {
    BackHandler(enabled = true, onBack = onBack)
    val context = LocalContext.current
    val app = context.applicationContext as? ModelManagerApp
    var hasHfToken by remember { mutableStateOf(app?.vault?.hasHfToken() == true) }
    var showHfAuthDialog by remember { mutableStateOf(false) }
    val canonicalDeviceSoc = remember(deviceSoc) { HardwareAssetMatrix.canonicalSocModel(deviceSoc) }
    var selectedVariant by remember(model.id) { mutableStateOf(model.activeVariant) }
    var showQuantDialog by remember { mutableStateOf(false) }
    var showRamEstimator by remember { mutableStateOf(false) }
    var manifestExpanded by remember { mutableStateOf(false) }
    var benchmarksExpanded by remember { mutableStateOf(false) }

    val formatLabel = remember(selectedVariant.format, model) {
        selectedVariant.format.ifBlank { model.detectFormat() }
    }
    val displaySize = remember(selectedVariant.sizeText, model.sizeText) {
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

    val ramEst = remember(context, selectedVariant.sizeBytes, model.verifiedContext, model.cacheOverheadMb) {
        estimateCommonModelRam(
            context = context,
            weightBytes = if (selectedVariant.sizeBytes > 0L) selectedVariant.sizeBytes else parseSize(displaySize),
            contextSize = model.verifiedContext,
            cacheOverheadMb = model.cacheOverheadMb,
        )
    }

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

    var hfDetails by remember { mutableStateOf<HuggingFaceRepoDetails?>(null) }
    var isLoadingHf by remember { mutableStateOf(false) }
    var accessStatus by remember { mutableStateOf(ModelAccessStatus.GRANTED) }

    val activeUrl = remember(selectedVariant.downloadUrl, model.downloadUrl) {
        selectedVariant.downloadUrl.ifBlank { model.downloadUrl }
    }

    LaunchedEffect(activeUrl, hasHfToken) {
        if (model.isGated || activeUrl.contains("huggingface.co")) {
            val token = app?.vault?.getHfToken()
            accessStatus = HuggingFaceAccessChecker.checkAccess(activeUrl, token)
        } else {
            accessStatus = ModelAccessStatus.GRANTED
        }
    }

    LaunchedEffect(repoId) {
        if (repoId.isNotBlank()) {
            isLoadingHf = true
            hfDetails = HuggingFaceMarketplace.fetchRepoDetails(repoId)
            isLoadingHf = false
        }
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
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
                    )
                }

                // Top Right Action Cluster: Quant selector + Download Action
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (model.variants.size > 1 && !isInstalled) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFF262626),
                            border = BorderStroke(1.dp, Color(0xFF3F4756)),
                            modifier = Modifier.clickable { showQuantDialog = true },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    selectedVariant.quant,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF00E676),
                                )
                                Icon(
                                    Icons.Default.ArrowDropDown,
                                    contentDescription = null,
                                    tint = Color(0xFF00E676),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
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
                                Text("Installed", color = Color(0xFF00E676), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                    } else if (downloadProgress != null) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0x2200B0FF),
                            border = BorderStroke(1.dp, Color(0xFF00B0FF)),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                CircularProgressIndicator(
                                    progress = { if (downloadProgress > 0) downloadProgress / 100f else 0.1f },
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFF00B0FF),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("$downloadProgress%", color = Color(0xFF00B0FF), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                    } else if (accessStatus == ModelAccessStatus.AUTH_REQUIRED) {
                        Button(
                            onClick = {
                                HuggingFaceOAuthClient.startOAuthFlow(context)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFD21E), contentColor = Color.Black),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("🤗 Connect HF", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    } else if (accessStatus == ModelAccessStatus.LICENSE_REQUIRED) {
                        Button(
                            onClick = {
                                HuggingFaceOAuthClient.openLicenseAgreement(context, repoId)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFB74D), contentColor = Color.Black),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("📜 Accept License", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    } else {
                        Button(
                            onClick = { onDownload(selectedVariant) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676), contentColor = Color.Black),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                if (isFolderSelected) Icons.Default.Download else Icons.Default.Folder,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isFolderSelected) "Download" else "Set Folder", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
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
                                modalityCode = model.modalityCode,
                                taskTag = model.taskTag,
                                taskColor = model.taskColor,
                                modalitiesCsv = model.modalitiesCsv,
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
                            CommonFormatBadge(formatLabel = formatLabel)
                            Text(text = "• $displaySize", fontSize = 11.sp, color = Color(0xFFAAAAAA))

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

                            if (model.verifiedContext > 0 && model.modalityCode.contains("LLM", ignoreCase = true)) {
                                Text(text = "• ${model.verifiedContext} ctx", fontSize = 11.sp, color = Color(0xFF80CBC4))
                            }
                        }

                        CommonTierBadge(tier = model.tier)
                    }

                    // Line 3: Metric (Left) | Likes/Downloads + 🤗 View on HF Link (Right)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = metricText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF00E676),
                        )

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

            // Modality Flow Graphic
            CommonModalityFlowGraphic(
                tags = model.displayTags,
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
            val filesList = remember(selectedVariant, model) {
                if (selectedVariant.packageFiles.isNotEmpty()) {
                    selectedVariant.packageFiles
                } else if (model.packageFiles.isNotEmpty()) {
                    model.packageFiles
                } else {
                    emptyList()
                }
            }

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
                            Text("Download Package Manifest (${filesList.size} files)", color = Color(0xFF90CAF9), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Icon(
                                if (manifestExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = Color(0xFFAAAAAA),
                            )
                        }

                        AnimatedVisibility(visible = manifestExpanded) {
                            Column(modifier = Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                filesList.forEach { f ->
                                    Text("• ${f.path}", fontSize = 11.sp, color = Color(0xFFB0BEC5))
                                }
                            }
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
                    if (!readme.isNullOrBlank()) {
                        CommonMarkdownRenderer(markdown = readme)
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

    if (showQuantDialog && model.variants.isNotEmpty()) {
        QuantSelectionDialog(
            modelName = model.name,
            variants = model.variants,
            selectedVariant = selectedVariant,
            onVariantSelected = { selectedVariant = it },
            onDismiss = { showQuantDialog = false },
        )
    }

    if (showRamEstimator) {
        RamEstimatorDialog(
            context = context,
            modelName = model.name,
            weightBytes = if (selectedVariant.sizeBytes > 0L) selectedVariant.sizeBytes else parseSize(displaySize),
            initialContext = model.verifiedContext,
            cacheOverheadMb = model.cacheOverheadMb,
            onDismiss = { showRamEstimator = false },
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

private fun parseSize(sizeText: String): Long {
    val clean = sizeText.trim().uppercase()
    return when {
        clean.endsWith("GB") -> {
            val num = clean.removeSuffix("GB").trim().toDoubleOrNull() ?: 1.0
            (num * 1024.0 * 1024.0 * 1024.0).toLong()
        }
        clean.endsWith("MB") -> {
            val num = clean.removeSuffix("MB").trim().toDoubleOrNull() ?: 500.0
            (num * 1024.0 * 1024.0).toLong()
        }
        else -> 500L * 1024 * 1024
    }
}
