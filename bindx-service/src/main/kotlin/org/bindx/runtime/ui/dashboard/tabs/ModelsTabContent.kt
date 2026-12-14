package org.bindx.runtime.ui.dashboard.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.AppIconImage
import org.bindx.runtime.common.ui.ModalityFilterBar
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.ModelListKeys
import org.bindx.runtime.common.ui.availableHardwareBackendFilters
import org.bindx.runtime.common.ui.availableModalityFiltersOf
import org.bindx.runtime.common.ui.detectHardwareBackendTags
import org.bindx.runtime.common.ui.filterAndSortModels
import org.bindx.runtime.common.ui.formatModelListCount
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator
import org.bindx.runtime.common.ui.rememberModalityListState
import org.bindx.runtime.common.ui.resolveDefaultCurrentAccel
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.AccelerationPreference
import org.bindx.runtime.engine.HardwareAssetMatrix
import org.bindx.runtime.engine.OptimizationTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.runtime.storage.SafModelLoader
import org.bindx.runtime.storage.localModelCanCallTools
import org.bindx.runtime.ui.dashboard.ModelStorageCard
import org.bindx.runtime.ui.dashboard.rememberScannedFolderTotalBytes
import org.bindx.runtime.ui.dashboard.resolveTotalModelStorageBytes
import org.bindx.runtime.ui.models.ModelItemRow
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.bindx.runtime.ui.models.detectModelFormat
import org.bindx.runtime.ui.models.rememberModelCacheRevision

@Composable
fun ModelsTabContent(
    models: List<LocalModelEntity>,
    isManagerInstalled: Boolean,
    requestedModality: String? = null,
    onClearRequestedModality: () -> Unit = {},
    onDownloadModel: (modelId: String?, modality: String?) -> Unit,
    onOpenStarterGuide: () -> Unit,
    onRenameModel: (LocalModelEntity) -> Unit,
    onTuneModel: (LocalModelEntity) -> Unit,
    onDeleteModel: (LocalModelEntity) -> Unit,
    configuredFolderUris: Set<String>,
    onAddFolder: () -> Unit,
    onRescan: () -> Unit,
    onRemoveFolder: (String) -> Unit,
    modifier: Modifier = Modifier,
    totalStorageBytes: Long? = null,
    onOpenManager: () -> Unit = { onDownloadModel(null, null) },
    wishlistItems: List<org.bindx.runtime.data.db.RecipeWishlistEntity> = emptyList(),
    onOpenWishlist: () -> Unit = {},
    onWishlistAppIconClick: (String) -> Unit = {},
    onboardingHeader: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val foldersToShow = remember(configuredFolderUris) {
        SafModelLoader.dedupeByDisplayLabel(configuredFolderUris).toSet()
    }
    val scannedTotalBytes = rememberScannedFolderTotalBytes(context)
    val cacheRevision = rememberModelCacheRevision()
    val cacheTotalBytes = remember(models, cacheRevision) {
        models.sumOf { SafModelLoader.getModelCacheSizeBytes(context, it) }
    }
    val effectiveTotalBytes = remember(models, configuredFolderUris, totalStorageBytes, scannedTotalBytes, cacheTotalBytes) {
        totalStorageBytes ?: resolveTotalModelStorageBytes(
            models = models,
            scannedTotalBytes = scannedTotalBytes,
            cacheTotalBytes = cacheTotalBytes,
        )
    }
    val tuningPrefs = remember { ModelTuningPrefs.prefs(context) }
    var toolPrefsVersion by remember { mutableStateOf(0) }
    androidx.compose.runtime.DisposableEffect(tuningPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key?.startsWith("can_call_tools_") == true) {
                toolPrefsVersion++
            }
        }
        tuningPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { tuningPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val filterState = rememberModalityListState()
    var toolFacts by remember { mutableStateOf<Map<String, Boolean?>>(emptyMap()) }
    LaunchedEffect(models.map { it.modelId to it.fileUriString }, toolPrefsVersion) {
        val snapshot = models
        toolFacts = withContext(Dispatchers.IO) {
            snapshot.associate { it.modelId to localModelCanCallTools(context, it) }
        }
    }
    val modelKeys = { m: LocalModelEntity ->
        val fmt = detectModelFormat(m.fileUriString, m.modality)
        val accelPref = ModelTuningPrefs.resolveAccelerationPreference(tuningPrefs, m.modelId)
        val preferredBackend = when (accelPref) {
            AccelerationPreference.PREFER_GPU -> "GPU"
            AccelerationPreference.CPU_ONLY -> "CPU"
            AccelerationPreference.PREFER_NPU -> "NPU"
            AccelerationPreference.AUTO -> null
        }
        val optReport = HardwareAssetMatrix.evaluate(
            modelUriOrPath = m.fileUriString,
            hasSidecar = m.hasSidecar,
            modality = m.modality,
            activeBackend = preferredBackend,
            preference = accelPref,
        )
        val currentAccel = when (optReport.tier) {
            OptimizationTier.FULLY_ACCELERATED -> when {
                optReport.badge.contains("NPU", ignoreCase = true) -> "NPU"
                optReport.badge.contains("GPU", ignoreCase = true) -> "GPU"
                else -> "NPU"
            }

            OptimizationTier.SUB_OPTIMAL_FALLBACK,
            OptimizationTier.PLATFORM_NATIVE,
            -> "CPU"
        }.ifBlank { resolveDefaultCurrentAccel(m.fileUriString, m.modality, fmt, preferredBackend) }
        val webApi = m.isCloud || m.fileUriString.startsWith("webapi://")
        ModelListKeys(
            tags = ModalityTags.of(m.modality, m.modalitiesCsv),
            name = m.displayName,
            sizeBytes = m.sizeBytes,
            format = fmt,
            backendTags = detectHardwareBackendTags(
                uriOrPath = m.fileUriString,
                modality = m.modality,
                format = fmt,
                activeOrPreferredBackend = preferredBackend,
            ),
            tier = m.tier,
            currentAccel = currentAccel,
            isWebApi = webApi,
            webApiConnected = webApi && org.bindx.runtime.common.ui.webApiLivenessSucceeded(m.isAvailable, m.classificationError),
            canCallTools = toolFacts[m.modelId],
        )
    }
    val keyedAll = models.map { modelKeys(it) }
    val availableFilters = availableModalityFiltersOf(keyedAll)
    val availableHardware = availableHardwareBackendFilters(keyedAll.map { it.backendTags })
    val shownModels = filterAndSortModels(
        items = models,
        state = filterState,
        keys = modelKeys,
        availableModalities = availableFilters,
    )
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .lazyScrollPositionIndicator(listState)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 16.dp),
    ) {
        if (onboardingHeader != null) {
            item {
                onboardingHeader()
            }
        }

        // Capability Wishlist / Request Banner
        if (wishlistItems.isNotEmpty()) {
            item {
                org.bindx.runtime.ui.models.RecipeWishlistSummaryCard(
                    items = wishlistItems,
                    onOpenSheet = onOpenWishlist,
                    onAppIconClick = onWishlistAppIconClick,
                )
            }
        }

        if (requestedModality != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2638)),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0xFF4285F4)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = Color(0xFF64B5F6),
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                "Capability Wishlist: $requestedModality",
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 15.sp,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = onClearRequestedModality,
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Dismiss",
                                    tint = Color(0xFF888888),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "A connected spoke app requested '$requestedModality' capability. To satisfy this request, download or place a compatible model into your model folder.",
                            fontSize = 13.sp,
                            color = Color(0xFFCCCCCC),
                            lineHeight = 18.sp,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Button(
                                onClick = { onDownloadModel(null, requestedModality) },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1976D2)),
                            ) {
                                Text(if (isManagerInstalled) "Open BindX Manager" else "Download Model", fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }

        // Models Management Section Header
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        formatModelListCount(
                            "Installed Models",
                            models.size,
                            shownModels.size,
                            filterState.nameQuery,
                            filterState.hasNarrowingChip(),
                            filterState.isOriginNarrowed(),
                        ),
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        fontSize = 16.sp,
                    )
                    if (models.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = { onDownloadModel(null, null) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            AppIconImage(packageName = "org.bindx.manager", modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isManagerInstalled) "BindX Manager" else "Get Models", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // Models List or Empty State
        if (models.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "No Models Installed",
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            fontSize = 15.sp,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "BindX ships lean with zero weight bloat. Connect a folder containing GGUF or ONNX neural weights, or select from the Starter Pack.",
                            fontSize = 12.sp,
                            color = Color(0xFF999999),
                            lineHeight = 16.sp,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Button(
                                onClick = { onDownloadModel(null, null) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF1E2638),
                                    contentColor = Color.White,
                                ),
                                border = BorderStroke(1.dp, Color(0xFFB388FF)),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                AppIconImage(packageName = "org.bindx.manager", modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isManagerInstalled) "BindX Manager" else "Download Models", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = onOpenStarterGuide,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF00E676)),
                                border = BorderStroke(1.dp, Color(0xFF00E676)),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Icon(
                                    Icons.Default.Bolt,
                                    contentDescription = null,
                                    tint = Color(0xFF00E676),
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Starter Pack (<500MB)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        } else {
            // EPIC_MULTIMODAL_UX & AST-05.3: hierarchical filter / sort by modality, tier, format, and hardware backend.
            item(key = "modality-filter") {
                ModalityFilterBar(
                    state = filterState,
                    available = availableFilters,
                    modelCount = models.size,
                    shownCount = shownModels.size,
                    originNarrowed = filterState.isOriginNarrowed(),
                    availableHardware = availableHardware,
                    keyedModels = keyedAll,
                )
            }
            items(shownModels, key = { it.modelId }) { model ->
                ModelItemRow(
                    model = model,
                    onClick = {
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                        onTuneModel(it)
                    },
                    cacheRevision = cacheRevision,
                    callsTools = toolFacts[model.modelId] == true,
                )
            }
        }

        // Consolidated Model Storage Directories Card
        item {
            ModelStorageCard(
                models = models,
                configuredFolderUris = foldersToShow,
                onAddFolder = onAddFolder,
                onRescan = onRescan,
                onRemoveFolder = onRemoveFolder,
                onOpenStarterSuite = onOpenStarterGuide,
                totalStorageBytes = effectiveTotalBytes,
            )
        }
    }
}
