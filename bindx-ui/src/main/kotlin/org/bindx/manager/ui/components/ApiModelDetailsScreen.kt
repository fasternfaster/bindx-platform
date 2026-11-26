package org.bindx.manager.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.cloud.HuggingFaceModalityResolver
import org.bindx.manager.cloud.RegisteredApiModel
import org.bindx.manager.cloud.WebApiEndpoint
import org.bindx.manager.marketplace.HuggingFaceMarketplace
import org.bindx.manager.marketplace.HuggingFaceRepoDetails
import org.bindx.manager.ui.components.playground.BenchmarkStorageManager
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.readme.ReadmeHtml
import org.bindx.manager.ui.readme.ReadmeRemoteImage
import org.bindx.runtime.common.ui.CommonFormatBadge
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.ToolCallCapability
import org.bindx.runtime.common.ui.CommonModalityFlowGraphic
import org.bindx.runtime.common.ui.InfoTooltipDialog
import org.bindx.runtime.common.ui.markdown.CommonMarkdownRenderer
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
import org.bindx.runtime.engine.HardwareAssetMatrix

private val LAN_IP_REGEX = Regex(
    """^(?:localhost|127\.\d+\.\d+\.\d+|10\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+|172\.(?:1[6-9]|2\d|3[01])\.\d+\.\d+|0\.0\.0\.0|\[::1\]|\.local$).*""",
    RegexOption.IGNORE_CASE,
)

private fun isCommercialProviderHost(host: String): Boolean {
    if (host.isBlank()) return false
    return !LAN_IP_REGEX.matches(host) && !host.endsWith(".local", ignoreCase = true) && !host.endsWith(".lan", ignoreCase = true)
}

internal fun resolveProviderWebUrl(
    extraMetadata: Map<String, String>,
    baseUrl: String?,
    modelId: String = "",
): String? {
    val extraUrl = extraMetadata["provider_url"] ?: extraMetadata["model_url"]
    if (!extraUrl.isNullOrBlank()) {
        return extraUrl.trim()
    }
    val rawBase = baseUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val host = runCatching {
        val withScheme = if (rawBase.contains("://")) rawBase else "https://$rawBase"
        java.net.URI(withScheme).host.orEmpty().lowercase(Locale.US)
    }.getOrDefault("")
    if (!isCommercialProviderHost(host)) return null

    return when (host) {
        "generativelanguage.googleapis.com" -> "https://ai.google.dev/gemini-api/docs/models"
        "api.openai.com" -> "https://platform.openai.com/docs/models"
        "api.anthropic.com" -> "https://docs.anthropic.com/en/docs/about-claude/models/overview"
        "openrouter.ai" -> {
            val slug = modelId.trim()
            if (slug.isNotEmpty()) "https://openrouter.ai/$slug" else "https://openrouter.ai/models"
        }
        "api.groq.com" -> "https://console.groq.com/docs/models"
        "api.mistral.ai" -> "https://docs.mistral.ai/getting-started/models/"
        "api.deepseek.com" -> "https://api-docs.deepseek.com/"
        "api.x.ai" -> "https://docs.x.ai/docs/models"
        "api.together.xyz" -> "https://docs.together.ai/docs/serverless-models"
        "api.fireworks.ai" -> "https://fireworks.ai/models"
        else -> {
            if (host.startsWith("api.") || host.endsWith(".googleapis.com")) null else "https://$host"
        }
    }
}

/**
 * Details sheet for a registered external Web API model.
 * Matches the visual design and layout of ModelDetailsScreen:
 * - Top navigation bar: "Model Details" with back arrow and single green "External Web API" badge
 * - Summary Header Card: Title, modality badge, format, context window, pricing/free tier chips,
 *   benchmark metrics, and Hugging Face / Provider links
 * - Capabilities & Modalities: Full Modality Flow Graphic ([Inputs] -> [Model Task] -> [Outputs])
 * - Verified Benchmarks Section: Collapsible benchmark metrics if available
 * - Readme / Model Card Section: Markdown renderer using CommonMarkdownRenderer if available
 * - Action buttons: Test in Playground, Tune in BindX, and Remove model
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApiModelDetailsScreen(
    model: RegisteredApiModel,
    endpoint: WebApiEndpoint?,
    catalogModels: List<CatalogModel> = emptyList(),
    deviceSoc: String = HardwareAssetMatrix.getSocModel(),
    onBack: () -> Unit,
    onTestInPlayground: () -> Unit,
    onTuneInHub: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = true, onBack = onBack)
    val context = LocalContext.current
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showApiExplainer by remember { mutableStateOf(false) }
    var benchmarksExpanded by remember { mutableStateOf(true) }

    val authorLabel = endpoint?.name ?: model.author
    val isFreeTier = model.extraMetadata["is_free_tier"] == "true"
    val pricing = model.extraMetadata["pricing"]
    val expiration = model.extraMetadata["expiration_date"]
    val ownedBy = model.extraMetadata["owned_by"]
    val description = model.extraMetadata["description"]

    val displayContext = when {
        model.contextWindow >= 1_000_000 -> "${model.contextWindow / 1_000_000}M"
        model.contextWindow >= 1000 -> "${model.contextWindow / 1000}k"
        else -> "${model.contextWindow}"
    }

    // Resolve Hugging Face repo ID dynamically if open-source model (zero hardcoded model names)
    val initialRepoId = remember(model.modelId, model.extraMetadata, catalogModels) {
        if (org.bindx.manager.cloud.ApiModelMetadataParser.isProprietaryCloudModel(model.modelId)) {
            ""
        } else {
            val extraRepo = model.extraMetadata["hf_repo"]
            if (!extraRepo.isNullOrBlank()) {
                extraRepo.trim()
            } else {
                val cached = HuggingFaceModalityResolver.cachedRepoId(model.modelId)
                if (!cached.isNullOrBlank()) {
                    cached
                } else {
                    val clean = model.modelId.substringAfterLast("/").removeSuffix(".gguf").lowercase(Locale.US)
                    val catMatch = catalogModels.firstOrNull { cat ->
                        cat.id.equals(model.modelId, ignoreCase = true) ||
                            cat.id.substringAfterLast("/").equals(clean, ignoreCase = true) ||
                            cat.downloadUrl.substringAfterLast("/").removeSuffix(".gguf").equals(clean, ignoreCase = true) ||
                            cat.variants.any { v -> v.downloadUrl.substringAfterLast("/").removeSuffix(".gguf").equals(clean, ignoreCase = true) }
                    }
                    when {
                        catMatch != null && catMatch.hfRepo.isNotBlank() -> catMatch.hfRepo

                        catMatch != null && catMatch.downloadUrl.contains("huggingface.co/") ->
                            catMatch.downloadUrl.substringAfter("huggingface.co/").substringBefore("/resolve").substringBefore("/blob").trimEnd('/')

                        model.modelId.count { it == '/' } == 1 && !model.modelId.endsWith(".gguf", ignoreCase = true) ->
                            model.modelId.trim()

                        else -> ""
                    }
                }
            }
        }
    }

    var resolvedRepoId by remember(model.modelId, initialRepoId) { mutableStateOf(initialRepoId) }
    var hfDetails by remember(model.modelId) { mutableStateOf<HuggingFaceRepoDetails?>(null) }

    LaunchedEffect(model.modelId, initialRepoId) {
        val app = context.applicationContext as? ModelManagerApp
        val hfToken = app?.vault?.getHfToken()
        val activeRepo = if (initialRepoId.isNotBlank()) {
            initialRepoId
        } else {
            HuggingFaceModalityResolver.resolveRepoId(model.modelId, hfToken).orEmpty()
        }
        if (activeRepo.isNotBlank()) {
            resolvedRepoId = activeRepo
            hfDetails = HuggingFaceMarketplace.fetchRepoDetails(activeRepo)
        }
    }

    // Resolve Provider / About link (only for commercial cloud providers when not an HF repo)
    val providerUrl = remember(model.extraMetadata, endpoint?.baseUrl, model.modelId) {
        resolveProviderWebUrl(model.extraMetadata, endpoint?.baseUrl, model.modelId)
    }

    // Resolve saved Playground / Benchmark runs specifically for this Web API model (never local device SoC benchmarks)
    val savedBenchmarkResults = remember(model.modelId, model.endpointId) {
        runCatching {
            val allConfigs = BenchmarkStorageManager.loadAllMergedBenchmarks(context)
            allConfigs.flatMap { it.savedResults }.filter { result ->
                // Local on-device benchmarks tag hardware acceleration (|accel=CPU/GPU/NPU) and on-device formats (GGUF, LITERT, ONNX, QNN, PLATFORM).
                // They must NEVER be reported for Web API endpoints.
                val isLocalHardwareRun = result.candidateKey.contains("|accel=") ||
                    listOf("GGUF", "LITERT", "ONNX", "QNN", "GENIE", "PLATFORM").any { fmt ->
                        result.modelFormat.equals(fmt, ignoreCase = true)
                    }
                if (isLocalHardwareRun) return@filter false

                val isApiModelResult = result.modelFormat.equals("API", ignoreCase = true) ||
                    result.candidateKey.startsWith("api::", ignoreCase = true) ||
                    result.candidateKey.contains("::${model.endpointId}::", ignoreCase = true)

                isApiModelResult && (
                    result.candidateKey.equals(model.modelId, ignoreCase = true) ||
                        result.candidateKey.equals("api::${model.modelId}", ignoreCase = true) ||
                        result.candidateKey.equals("api::${model.endpointId}::${model.modelId}", ignoreCase = true) ||
                        result.candidateKey.startsWith("${model.modelId}::", ignoreCase = true) ||
                        result.candidateKey.startsWith("api::${model.modelId}::", ignoreCase = true)
                    )
            }
        }.getOrDefault(emptyList())
    }

    val metricText = remember(savedBenchmarkResults) {
        if (savedBenchmarkResults.isNotEmpty()) {
            val latest = savedBenchmarkResults.firstOrNull { it.turns.isNotEmpty() }
            val tps = latest?.turns?.mapNotNull { it.tokPerSec.takeIf { t -> t > 0 } }?.average()
            if (tps != null && !tps.isNaN() && tps > 0) {
                "⚡ ${String.format(Locale.US, "%.1f", tps)} t/s"
            } else {
                null
            }
        } else {
            null
        }
    }

    val modalityList = remember(model.supportedModalities) { model.supportedModalities.toList() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF141414))
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        // Fixed Top App Bar (matching ModelDetailsScreen)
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
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Model Details",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        maxLines = 1,
                    )
                }

                // Blue External Web API badge with interactive help dialog
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = Color(0xFF1E2836),
                    border = BorderStroke(1.dp, Color(0xFF80D8FF).copy(alpha = 0.6f)),
                    modifier = Modifier.clickable { showApiExplainer = true },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Cloud,
                            contentDescription = null,
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "External Web API",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF80D8FF),
                        )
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
            // Summary Header Card (Matches Level 1 card layout from catalog)
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Line 1: Header (Display Name + Modality Badge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = model.displayName,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 16.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (model.displayName != model.modelId) {
                                Text(
                                    text = model.modelId,
                                    color = Color(0xFF888888),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        CommonModalityBadge(
                            modalityCode = modalityList.firstOrNull() ?: "TEXT",
                            modalitiesCsv = if (modalityList.size > 1) modalityList.drop(1).joinToString(",") else "",
                            callsTools = endpoint != null && ToolCallCapability.showsIcon(
                                ToolCallCapability.fact(
                                    "API",
                                    "",
                                    webApi = true,
                                    protocol = endpoint.protocol.name,
                                    ggufSupportsTools = null,
                                ),
                            ),
                        )
                    }

                    // Line 2: Format & Context Specs + Free Tier / Pricing Badges
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            CommonFormatBadge(formatLabel = endpoint?.protocol?.displayName ?: "API")
                            Text(text = "• Context $displayContext", fontSize = 11.sp, color = Color(0xFFAAAAAA))

                            if (model.maxOutputTokens != null && model.maxOutputTokens > 0) {
                                Text(text = "• Max ${model.maxOutputTokens}", fontSize = 11.sp, color = Color(0xFF888888))
                            }
                        }

                        if (isFreeTier) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF1B5E20),
                                border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.6f)),
                            ) {
                                Text(
                                    text = "Free Tier",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF00E676),
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                            }
                        } else if (!pricing.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF263238),
                                border = BorderStroke(1.dp, Color(0xFF78909C)),
                            ) {
                                Text(
                                    text = pricing,
                                    fontSize = 10.sp,
                                    color = Color(0xFFCFD8DC),
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }

                    // Line 3: Metric (Left) | HF / Provider Links (Right)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        if (metricText != null) {
                            Text(
                                text = metricText,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF00E676),
                            )
                        } else {
                            Text(
                                text = authorLabel,
                                fontSize = 11.sp,
                                color = Color(0xFF888888),
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val details = hfDetails
                            if (details != null && (details.downloads > 0 || details.likes > 0)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    if (details.downloads > 0) {
                                        Text("⬇ ${details.downloads}", fontSize = 11.sp, color = Color(0xFF90CAF9))
                                    }
                                    if (details.likes > 0) {
                                        Text("❤ ${details.likes}", fontSize = 11.sp, color = Color(0xFFF48FB1))
                                    }
                                }
                            }

                            if (resolvedRepoId.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF2C323D),
                                    border = BorderStroke(1.dp, Color(0xFF475569)),
                                    modifier = Modifier.clickable {
                                        runCatching {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://huggingface.co/$resolvedRepoId")))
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
                            } else if (!providerUrl.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF2C323D),
                                    border = BorderStroke(1.dp, Color(0xFF475569)),
                                    modifier = Modifier.clickable {
                                        runCatching {
                                            val target = if (providerUrl.startsWith("http://") || providerUrl.startsWith("https://")) providerUrl else "https://$providerUrl"
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                                        }
                                    },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text("🌐 Provider ↗", fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Test / Tune / Remove Action Row directly above Modality Flow Card
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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

                IconButton(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Remove Model from BindX",
                        tint = Color(0xFFFF5252),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Capabilities & Modality Section with Modality Flow Graphic (No "Source: DEFAULT_TEXT")
            CommonModalityFlowGraphic(
                tags = modalityList,
                modifier = Modifier.fillMaxWidth(),
            )

            // Collapsible Benchmarks Section (only if saved Playground/Benchmark test runs exist for this Web API model)
            if (savedBenchmarkResults.isNotEmpty()) {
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
                            Text("Benchmark Results (Web API)", color = Color(0xFF00E676), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Icon(
                                if (benchmarksExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = Color(0xFFAAAAAA),
                            )
                        }

                        AnimatedVisibility(visible = benchmarksExpanded) {
                            Column(modifier = Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                savedBenchmarkResults.forEach { saved ->
                                    val tps = saved.turns.mapNotNull { it.tokPerSec.takeIf { t -> t > 0 } }.average()
                                    val stat = if (!tps.isNaN() && tps > 0) {
                                        "${String.format(Locale.US, "%.1f", tps)} t/s"
                                    } else {
                                        "${saved.totalDurationMs} ms"
                                    }
                                    Text("• ${saved.displayLabel}: $stat", fontSize = 11.sp, color = Color(0xFF80D8FF))
                                }
                            }
                        }
                    }
                }
            }

            // Endpoint & Protocol Specs
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Endpoint & Protocol Specs",
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        fontSize = 13.sp,
                    )

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Protocol", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                        Text(endpoint?.protocol?.displayName ?: "API", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }

                    if (endpoint != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Base URL", endpoint.baseUrl))
                                    Toast.makeText(context, "Copied base URL", Toast.LENGTH_SHORT).show()
                                },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Base URL", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                            Row(
                                modifier = Modifier.weight(1f).padding(start = 12.dp),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    endpoint.baseUrl,
                                    color = Color(0xFF80D8FF),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy base URL",
                                    tint = Color(0xFF80D8FF),
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Context Window", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                        Text("${model.contextWindow} tokens", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }

                    if (model.maxOutputTokens != null && model.maxOutputTokens > 0) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Max Output Limit", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                            Text("${model.maxOutputTokens} tokens", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Top-K Sampling", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                        Text(if (model.supportsTopK) "Supported" else "Hidden (Protocol default)", color = Color.White, fontSize = 12.sp)
                    }
                }
            }

            // Upstream Metadata & Description
            if (!description.isNullOrBlank() || !expiration.isNullOrBlank() || !ownedBy.isNullOrBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Upstream Metadata",
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            fontSize = 13.sp,
                        )

                        if (!expiration.isNullOrBlank()) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Expiration / Deprecation", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                                Text(expiration, color = Color(0xFFFFB74D), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            }
                        }

                        if (!ownedBy.isNullOrBlank()) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Upstream Owner", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                                Text(ownedBy, color = Color.White, fontSize = 12.sp)
                            }
                        }

                        if (!description.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = description,
                                color = Color(0xFFCCCCCC),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                    }
                }
            }

            // Model Card / README Markdown Card (Matches ModelDetailsScreen)
            val readme = hfDetails?.cardText
            val readmeMarkdown = remember(readme, resolvedRepoId, description) {
                if (!readme.isNullOrBlank()) {
                    ReadmeHtml.toMarkdown(readme, resolvedRepoId)
                } else if (!description.isNullOrBlank()) {
                    description
                } else {
                    null
                }
            }

            if (!readmeMarkdown.isNullOrBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF2D2D2D)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = if (resolvedRepoId.isNotBlank()) "Model Card & Readme" else "Model Description",
                            color = Color(0xFF80D8FF),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        CommonMarkdownRenderer(
                            markdown = readmeMarkdown,
                            renderImageBlock = { alt, url -> ReadmeRemoteImage(alt = alt, url = url) },
                        )
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Remove API Model?", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove \"${model.displayName}\" from BindX? You can re-add it from Settings at any time.",
                    color = Color(0xFFCCCCCC),
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        onRemove()
                        onBack()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252), contentColor = Color.White),
                ) {
                    Text("Remove", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel", color = Color(0xFFAAAAAA))
                }
            },
            containerColor = Color(0xFF222222),
        )
    }

    if (showApiExplainer) {
        val epName = endpoint?.name ?: model.author
        InfoTooltipDialog(
            title = "External Web API",
            infoText = "This model is hosted remotely by $epName. All inference requests route through the Model Manager gateway with zero-internet permissions granted to the core BindX daemon.",
            onDismiss = { showApiExplainer = false },
        )
    }
}
