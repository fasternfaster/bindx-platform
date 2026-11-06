package org.bindx.manager.ui

import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.client.DiscoveredModel
import org.bindx.core.Modality
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.marketplace.HuggingFaceMarketplace
import org.bindx.manager.marketplace.MarketplaceModel
import org.bindx.manager.ui.components.*
import org.bindx.manager.ui.components.playground.ImagePlaygroundHarness
import org.bindx.manager.ui.components.playground.SttPlaygroundHarness
import org.bindx.manager.ui.components.playground.TextPlaygroundHarness
import org.bindx.manager.ui.components.playground.TtsPlaygroundHarness
import org.bindx.manager.ui.components.playground.VisionPlaygroundHarness
import org.bindx.manager.ui.data.CatalogConfig
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.InstalledFileInfo
import org.bindx.manager.ui.model.ManagerTab
import org.bindx.manager.ui.model.PlaygroundCatalog
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.manager.ui.model.playgroundSurface
import org.bindx.runtime.common.ui.ModalityFilterBar
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.ModelListKeys
import org.bindx.runtime.common.ui.availableHardwareBackendFilters
import org.bindx.runtime.common.ui.availableModalityFilters
import org.bindx.runtime.common.ui.detectHardwareBackendTags
import org.bindx.runtime.common.ui.filterAndSortModels
import org.bindx.runtime.common.ui.rememberModalityListState
import org.bindx.runtime.common.ui.resolveDefaultCurrentAccel
import org.bindx.runtime.common.ui.sizeTextToBytes
import org.bindx.runtime.engine.HardwareAssetMatrix

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManagerDashboard(
    app: ModelManagerApp,
    catalog: List<CatalogModel>,
    catalogConfig: CatalogConfig?,
    catalogError: String?,
    isRecipeMode: Boolean,
    isDownloadMode: Boolean = false,
    recipeCallingApp: String,
    recipePurpose: String,
    recipeSuggestedModel: String,
    recipeModality: String,
    onFulfillComplete: () -> Unit,
    onDismissDownload: () -> Unit = onFulfillComplete,
    onDownload: (CatalogModel, Uri) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var currentTab by remember { mutableStateOf(ManagerTab.CATALOG) }
    var isTabsCompact by remember { mutableStateOf(false) }

    val prefs = remember { context.getSharedPreferences("model_manager_prefs", Context.MODE_PRIVATE) }
    var selectedTreeUri by remember {
        mutableStateOf(prefs.getString("selected_tree_uri", null)?.let { Uri.parse(it) })
    }
    var pendingDownload by remember { mutableStateOf<((Uri) -> Unit)?>(null) }
    var showLegend by remember { mutableStateOf(false) }

    var liveSearchQuery by remember { mutableStateOf("") }
    var liveMarketplaceResults by remember { mutableStateOf<List<MarketplaceModel>>(emptyList()) }
    var isSearchingLive by remember { mutableStateOf(false) }

    var installedFiles by remember { mutableStateOf<List<InstalledFileInfo>>(emptyList()) }
    var fileToDelete by remember { mutableStateOf<InstalledFileInfo?>(null) }
    val installedModelIds = remember(installedFiles) { installedFiles.map { it.modelId }.toSet() }

    // BindX Client connection & Daemon models
    var bindxClient by remember { mutableStateOf<BindXClient?>(null) }
    var serviceConnection by remember { mutableStateOf<ServiceConnection?>(null) }
    var daemonModels by remember { mutableStateOf<List<DiscoveredModel>>(emptyList()) }

    fun refreshDaemonModels(client: BindXClient) {
        coroutineScope.launch(Dispatchers.IO) {
            val all = Modality.ALL.flatMap { modality ->
                client.getAvailableModels(modality)
            }.distinctBy { it.id }
            daemonModels = all
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                bindxClient?.let { refreshDaemonModels(it) }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(Unit) {
        if (BindXClient.isInstalled(context)) {
            serviceConnection = BindXClient.connect(
                context = context,
                requestedModalities = Modality.ALL.toSet(),
                onReady = { client ->
                    bindxClient = client
                    refreshDaemonModels(client)
                },
                onError = {
                    bindxClient = null
                },
            )
        }
        onDispose {
            serviceConnection?.let {
                try {
                    context.unbindService(it)
                } catch (_: Exception) {}
            }
        }
    }

    LaunchedEffect(Unit) {
        isSearchingLive = true
        liveMarketplaceResults = HuggingFaceMarketplace.searchModels("")
        isSearchingLive = false
    }

    fun refreshInstalledFiles(uri: Uri?) {
        if (uri == null) {
            installedFiles = emptyList()
            return
        }
        coroutineScope.launch(Dispatchers.IO) {
            try {
                val dir = DocumentFile.fromTreeUri(context, uri)
                val files = mutableListOf<InstalledFileInfo>()
                dir?.listFiles()?.forEach { file ->
                    if (file.isDirectory) {
                        val modelChild = file.listFiles().firstOrNull { child ->
                            val n = child.name?.lowercase() ?: ""
                            n.endsWith(".gguf") || n.endsWith(".bin") || n.endsWith(".onnx") ||
                                n.endsWith(".litertlm") || n.endsWith(".tflite") || n == "bindx.json"
                        }
                        if (modelChild != null) {
                            files.add(
                                InstalledFileInfo(
                                    modelChild.name ?: file.name ?: "model",
                                    modelChild.length(),
                                    modelChild,
                                    modelId = file.name ?: modelChild.name ?: "model",
                                ),
                            )
                        }
                    } else {
                        val n = file.name?.lowercase() ?: ""
                        if (n.endsWith(".gguf") || n.endsWith(".bin") || n.endsWith(".onnx") ||
                            n.endsWith(".litertlm") || n.endsWith(".tflite")
                        ) {
                            files.add(InstalledFileInfo(file.name ?: "model.gguf", file.length(), file))
                        }
                    }
                }
                installedFiles = files
            } catch (_: Exception) {
                installedFiles = emptyList()
            }
        }
    }

    val folderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (_: Exception) {}
            prefs.edit().putString("selected_tree_uri", uri.toString()).apply()
            selectedTreeUri = uri
            refreshInstalledFiles(uri)
            pendingDownload?.invoke(uri)
            pendingDownload = null
        }
    }

    fun requireFolderAndDownload(downloadAction: (Uri) -> Unit) {
        if (selectedTreeUri != null) {
            downloadAction(selectedTreeUri!!)
        } else {
            pendingDownload = downloadAction
            folderLauncher.launch(null)
        }
    }

    LaunchedEffect(selectedTreeUri) {
        if (selectedTreeUri != null) refreshInstalledFiles(selectedTreeUri)
    }

    val workInfos by WorkManager.getInstance(context)
        .getWorkInfosByTagFlow("model_download")
        .collectAsState(initial = emptyList())

    val activeDownloads = remember(workInfos) {
        workInfos.filter { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
    }

    LaunchedEffect(workInfos) {
        if (workInfos.any { it.state == WorkInfo.State.SUCCEEDED }) {
            refreshInstalledFiles(selectedTreeUri)
            bindxClient?.let { refreshDaemonModels(it) }
        }
    }

    val playgroundModels = remember(daemonModels, installedFiles, catalog) {
        PlaygroundCatalog.entries(daemonModels, installedFiles, catalog)
    }

    var selectedPlaygroundModel by remember { mutableStateOf<PlaygroundModel?>(null) }
    LaunchedEffect(playgroundModels) {
        val current = selectedPlaygroundModel
        if (current == null && playgroundModels.isNotEmpty()) {
            selectedPlaygroundModel = playgroundModels.first()
        } else if (current != null && playgroundModels.none { it.id == current.id }) {
            selectedPlaygroundModel = playgroundModels.firstOrNull()
        }
    }

    var playgroundTelemetry by remember { mutableStateOf(PlaygroundTelemetry()) }

    // Dialogs
    if (isRecipeMode || (isDownloadMode && recipeSuggestedModel.isNotBlank())) {
        RecipeSetupDialog(
            callingApp = recipeCallingApp,
            purpose = recipePurpose,
            suggestedModelId = recipeSuggestedModel,
            model = RecipeSetup.match(catalog, recipeSuggestedModel),
            hasFolder = selectedTreeUri != null,
            onDismiss = onDismissDownload,
            onConfirm = { matched ->
                requireFolderAndDownload { uri ->
                    onDownload(matched, uri)
                    onFulfillComplete()
                }
            },
        )
    }

    if (fileToDelete != null) {
        DeleteModelDialog(
            target = fileToDelete!!,
            onDismiss = { fileToDelete = null },
            onConfirmDelete = { toDelete ->
                fileToDelete = null
                coroutineScope.launch(Dispatchers.IO) {
                    ManagerModelDeleter.deleteInstalledModel(
                        toDelete = toDelete,
                        selectedTreeUri = selectedTreeUri,
                        installedFiles = installedFiles,
                    )
                    refreshInstalledFiles(selectedTreeUri)
                }
            },
        )
    }

    Scaffold(
        topBar = {
            DashboardHeaderTabs(
                currentTab = currentTab,
                onTabSelected = { tab ->
                    if (currentTab == tab && isTabsCompact) {
                        isTabsCompact = false
                    } else {
                        currentTab = tab
                    }
                },
                isCompact = isTabsCompact,
            )
        },
        contentWindowInsets = WindowInsets.navigationBars,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(pass = PointerEventPass.Initial, requireUnconsumed = false)
                        isTabsCompact = true
                    }
                },
        ) {
            when (currentTab) {
                ManagerTab.CATALOG -> {
                    val catalogFilterState = rememberModalityListState()
                    LaunchedEffect(recipeModality, isDownloadMode, recipeSuggestedModel) {
                        if (isDownloadMode && recipeSuggestedModel.isBlank() && recipeModality.isNotBlank()) {
                            val mappedFilter = when (recipeModality.trim().uppercase()) {
                                "STT" -> org.bindx.runtime.common.ui.ModalityFilter.STT
                                "TTS" -> org.bindx.runtime.common.ui.ModalityFilter.TTS
                                "VISION", "VIDEO" -> org.bindx.runtime.common.ui.ModalityFilter.VISION
                                "TEXT_TO_IMAGE" -> org.bindx.runtime.common.ui.ModalityFilter.IMAGE_GEN
                                "IMAGE_EDIT" -> org.bindx.runtime.common.ui.ModalityFilter.IMAGE_EDIT
                                "EMBEDDINGS" -> org.bindx.runtime.common.ui.ModalityFilter.EMBEDDINGS
                                else -> null
                            }
                            if (mappedFilter != null) {
                                catalogFilterState.filter = mappedFilter
                            }
                        }
                    }
                    val catalogTutorial = org.bindx.manager.ui.components.rememberTutorialState(org.bindx.manager.ui.components.FeatureTutorials.CATALOG)
                    val detectedSoc = remember { HardwareAssetMatrix.getSocModel() }
                    var filterIncompatibleSoC by remember { mutableStateOf(false) }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(innerPadding).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        if (showLegend) {
                            item { TaxonomyLegendCard() }
                        }

                        item { ActiveDownloadsCard(activeDownloads = activeDownloads) }

                        if (catalogError != null) {
                            item {
                                Text(
                                    "Catalog config error: $catalogError",
                                    color = Color(0xFFFF5252),
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(vertical = 4.dp),
                                )
                            }
                        }

                        if (catalogTutorial.visible) {
                            item { org.bindx.manager.ui.components.FeatureTutorialCard(catalogTutorial) }
                        }

                        item {
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text("Get Started in BindX", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
                                org.bindx.manager.ui.components.TutorialInfoButton(catalogTutorial)
                            }
                        }

                        val visibleCuratedSets = catalogConfig?.curatedSets?.filterNot { set ->
                            set.models.all { model -> model.id in installedModelIds }
                        }
                        visibleCuratedSets?.forEach { curatedSet ->
                            item(key = "curated_set_${curatedSet.id}") {
                                CuratedSetCard(
                                    curatedSet = curatedSet,
                                    deviceSoc = detectedSoc,
                                    isFolderSelected = selectedTreeUri != null,
                                    installedModelIds = installedModelIds,
                                    onDownloadSet = {
                                        requireFolderAndDownload { uri ->
                                            curatedSet.models.filter { model ->
                                                model.id !in installedModelIds
                                            }.forEach { model ->
                                                onDownload(model, uri)
                                            }
                                        }
                                    },
                                    onDownloadModel = { model ->
                                        requireFolderAndDownload { uri ->
                                            onDownload(model, uri)
                                        }
                                    },
                                )
                            }
                        }

                        item {
                            InstalledModelsSection(
                                installedFiles = installedFiles,
                                catalog = catalog,
                                deviceSoc = detectedSoc,
                                onDelete = { fileToDelete = it },
                            )
                        }

                        // Hardware status banner and SoC filter toggle (AST-05.6)
                        item {
                            Surface(
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                                color = Color(0xFF1E293B),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF334155)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "DETECTED HARDWARE",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFF94A3B8),
                                            letterSpacing = 0.8.sp,
                                        )
                                        Text(
                                            HardwareAssetMatrix.getSocDisplayName(detectedSoc),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFF38BDF8),
                                        )
                                    }
                                    FilterChip(
                                        selected = filterIncompatibleSoC,
                                        onClick = { filterIncompatibleSoC = !filterIncompatibleSoC },
                                        label = {
                                            Text(
                                                if (filterIncompatibleSoC) "Compatible Only" else "All Hardware",
                                                fontSize = 11.sp,
                                            )
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = Color(0xFF0369A1),
                                            selectedLabelColor = Color.White,
                                            containerColor = Color(0xFF0F172A),
                                            labelColor = Color(0xFFCBD5E1),
                                        ),
                                        border = androidx.compose.foundation.BorderStroke(
                                            1.dp,
                                            if (filterIncompatibleSoC) Color(0xFF38BDF8) else Color(0xFF475569),
                                        ),
                                    )
                                }
                            }
                        }

                        // Catalog items
                        // EPIC_MULTIMODAL_UX & AST-05.3: filter / sort the catalog by modality, hardware backend, and format.
                        val catalogKeys = { m: CatalogModel ->
                            val cleanUrl = m.downloadUrl.lowercase().substringBefore('?').substringBefore('#')
                            val fmt = when {
                                cleanUrl.endsWith(".gguf") -> "GGUF"
                                cleanUrl.endsWith(".litertlm") || cleanUrl.endsWith(".tflite") -> "LiteRT"
                                cleanUrl.endsWith(".onnx") -> "ONNX"
                                cleanUrl.endsWith(".safetensors") -> "Safetensors"
                                cleanUrl.endsWith(".serialized.bin") -> "QNN"
                                cleanUrl.endsWith(".bin") -> if (m.modalityCode.equals("STT", ignoreCase = true)) "GGML" else "BIN"
                                else -> cleanUrl.substringAfterLast('.', "").uppercase()
                            }
                            ModelListKeys(
                                tags = ModalityTags.of(m.modalityCode),
                                name = m.name,
                                sizeBytes = sizeTextToBytes(m.sizeText),
                                format = fmt,
                                backendTags = detectHardwareBackendTags(
                                    uriOrPath = m.downloadUrl,
                                    modality = m.modalityCode,
                                    format = fmt,
                                ),
                                tier = m.tier,
                                currentAccel = resolveDefaultCurrentAccel(m.downloadUrl, m.modalityCode, fmt),
                            )
                        }
                        val eligibleCatalog = if (filterIncompatibleSoC) {
                            catalog.filter { it.isCompatibleWith(detectedSoc) }
                        } else {
                            catalog
                        }
                        val keyedCatalog = eligibleCatalog.map { catalogKeys(it) }
                        val catalogFilters = availableModalityFilters(keyedCatalog.map { it.tags })
                        val catalogHardwareFilters = availableHardwareBackendFilters(keyedCatalog.map { it.backendTags })
                        val filtered = filterAndSortModels(
                            items = eligibleCatalog,
                            state = catalogFilterState,
                            keys = catalogKeys,
                            availableModalities = catalogFilters,
                        )
                        item {
                            ModalityFilterBar(
                                state = catalogFilterState,
                                available = catalogFilters,
                                modelCount = eligibleCatalog.size,
                                availableHardware = catalogHardwareFilters,
                                keyedModels = keyedCatalog,
                            )
                        }
                        items(filtered.size) { idx ->
                            val model = filtered[idx]
                            ModelCatalogCard(
                                model = model,
                                isFolderSelected = selectedTreeUri != null,
                                deviceSoc = detectedSoc,
                                isInstalled = model.id in installedModelIds,
                                onDownload = { requireFolderAndDownload { uri -> onDownload(model, uri) } },
                            )
                        }

                        item {
                            MarketplaceSearchSection(
                                query = liveSearchQuery,
                                onQueryChange = { liveSearchQuery = it },
                                isSearching = isSearchingLive,
                                results = liveMarketplaceResults,
                                onSearch = {
                                    coroutineScope.launch {
                                        isSearchingLive = true
                                        liveMarketplaceResults = HuggingFaceMarketplace.searchModels(liveSearchQuery)
                                        isSearchingLive = false
                                    }
                                },
                                onDownloadLiveModel = { liveModel ->
                                    val converted = CatalogModel(
                                        id = liveModel.id.replace("/", "-"),
                                        name = liveModel.name,
                                        taskTag = "Text Gen",
                                        taskColor = Color(0xFFF59E0B),
                                        modalityCode = "TEXT_LLM",
                                        tier = "SMALL",
                                        sizeText = liveModel.estimatedSizeText,
                                        compatibilityBadge = "Live from Hugging Face",
                                        isFeatured = false,
                                        description = "Downloaded from Hugging Face marketplace",
                                        downloadUrl = liveModel.downloadUrl ?: "",
                                    )
                                    requireFolderAndDownload { uri -> onDownload(converted, uri) }
                                },
                            )
                        }
                    }
                }

                ManagerTab.TEST_WORKSPACE -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = innerPadding.calculateTopPadding())
                            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
                    ) {
                        TestWorkspaceSection(
                            models = playgroundModels,
                            selectedModel = selectedPlaygroundModel,
                            onSelectModel = { selectedPlaygroundModel = it },
                            telemetry = playgroundTelemetry,
                            onNavigateToCatalog = { currentTab = ManagerTab.CATALOG },
                            onClearContext = {
                                when (playgroundSurface(selectedPlaygroundModel?.modality)) {
                                    "vision" -> app.playgroundVisionMessages.clear()
                                    else -> app.playgroundChatMessages.clear()
                                }
                                playgroundTelemetry = PlaygroundTelemetry(sessionTurns = emptyList())
                            },
                            textPlaygroundContent = {
                                if (selectedPlaygroundModel != null) {
                                    TextPlaygroundHarness(
                                        selectedModel = selectedPlaygroundModel!!,
                                        bindxClient = bindxClient,
                                        onTelemetryUpdate = { playgroundTelemetry = it },
                                        app = app,
                                    )
                                }
                            },
                            ttsPlaygroundContent = {
                                if (selectedPlaygroundModel != null) {
                                    TtsPlaygroundHarness(
                                        selectedModel = selectedPlaygroundModel!!,
                                        bindxClient = bindxClient,
                                        onTelemetryUpdate = { playgroundTelemetry = it },
                                    )
                                }
                            },
                            sttPlaygroundContent = {
                                if (selectedPlaygroundModel != null) {
                                    SttPlaygroundHarness(
                                        selectedModel = selectedPlaygroundModel!!,
                                        bindxClient = bindxClient,
                                        onTelemetryUpdate = { playgroundTelemetry = it },
                                    )
                                }
                            },
                            imagePlaygroundContent = {
                                if (selectedPlaygroundModel != null) {
                                    ImagePlaygroundHarness(
                                        selectedModel = selectedPlaygroundModel!!,
                                        bindxClient = bindxClient,
                                        onTelemetryUpdate = { playgroundTelemetry = it },
                                    )
                                }
                            },
                            visionPlaygroundContent = {
                                if (selectedPlaygroundModel != null) {
                                    VisionPlaygroundHarness(
                                        selectedModel = selectedPlaygroundModel!!,
                                        bindxClient = bindxClient,
                                        onTelemetryUpdate = { playgroundTelemetry = it },
                                        app = app,
                                    )
                                }
                            },
                        )
                    }
                }

                ManagerTab.BENCHMARK -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = innerPadding.calculateTopPadding())
                            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
                    ) {
                        org.bindx.manager.ui.components.playground.BenchmarkWorkspaceView(
                            availableModels = playgroundModels,
                            bindxClient = bindxClient,
                            onNavigateBack = { currentTab = ManagerTab.TEST_WORKSPACE },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                ManagerTab.SETTINGS -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(innerPadding).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        item {
                            StorageFolderCard(
                                selectedTreeUri = selectedTreeUri,
                                onSelectFolder = { folderLauncher.launch(null) },
                            )
                        }
                        item { TaxonomyLegendCard() }
                        item { SettingsSection(app = app) }
                    }
                }
            }
        }
    }
}

object ManagerModelDeleter {
    data class ShardInfo(
        val isShard: Boolean,
        val groupKey: String,
    )

    fun extractShardInfo(fileName: String): ShardInfo {
        val partOfRegex = Regex("""^(.*?)(?:^|[-._])part0*(\d+)[-._]of[-._]0*(\d+)\.(bin|gguf)$""", RegexOption.IGNORE_CASE)
        val ggufShardRegex = Regex("""^(.*?)-0*(\d{1,5})-of-0*(\d{1,5})\.(gguf|bin)$""", RegexOption.IGNORE_CASE)
        val partNumRegex = Regex("""^(.*?)[-._]part[-._]?0*(\d+)\.(bin|gguf)$""", RegexOption.IGNORE_CASE)

        partOfRegex.matchEntire(fileName)?.let {
            val prefix = it.groupValues[1].trimEnd('-', '.', '_')
            return ShardInfo(true, prefix.ifBlank { "part" })
        }
        ggufShardRegex.matchEntire(fileName)?.let {
            val prefix = it.groupValues[1].trimEnd('-', '.', '_')
            return ShardInfo(true, prefix)
        }
        partNumRegex.matchEntire(fileName)?.let {
            val prefix = it.groupValues[1].trimEnd('-', '.', '_')
            return ShardInfo(true, prefix)
        }
        return ShardInfo(false, fileName.substringBeforeLast('.'))
    }

    /**
     * Safely deletes an installed model from SAF storage.
     * - If model has its own dedicated directory (documentFile.isDirectory or parent is dedicated folder):
     *   deletes the directory, ensuring parent is not selectedTreeUri.
     * - If model is a loose file in selectedTreeUri or a shared folder:
     *   deletes weight file and same-stem companions ($stem.*, $stem.json, shards).
     *   Strictly preserves selectedTreeUri and other installed models.
     */
    fun deleteInstalledModel(
        toDelete: InstalledFileInfo,
        selectedTreeUri: Uri?,
        installedFiles: List<InstalledFileInfo> = emptyList(),
    ): Boolean {
        try {
            val doc = toDelete.documentFile
            if (doc.isDirectory) {
                // If the selected item itself is a directory (e.g. dedicated directory pack)
                if (selectedTreeUri != null && doc.uri == selectedTreeUri) {
                    // NEVER delete selected tree root!
                    return false
                }
                return doc.delete()
            }

            val parent = doc.parentFile ?: return doc.delete()

            val isParentTreeRoot = selectedTreeUri != null && parent.uri == selectedTreeUri
            val otherInstalledModelsInParent = installedFiles
                .filter { it.documentFile.uri != doc.uri }
                .any { other ->
                    other.documentFile.parentFile?.uri == parent.uri ||
                        other.documentFile.uri == parent.uri
                }

            if (!isParentTreeRoot && !otherInstalledModelsInParent) {
                // Dedicated directory: parent contains no other installed models and is not the tree root
                return parent.delete()
            } else {
                // Loose file in selectedTreeUri or shared directory containing other models
                val targetDeleted = doc.delete()
                val baseName = toDelete.name.substringBeforeLast(".")
                val shardInfo = extractShardInfo(toDelete.name)
                val groupKey = if (shardInfo.isShard) shardInfo.groupKey else baseName

                // Delete same-stem companions and companion shards in parent
                val siblings = runCatching { parent.listFiles() }.getOrDefault(emptyArray())
                for (sibling in siblings) {
                    if (!sibling.isDirectory && sibling.uri != doc.uri) {
                        val sName = sibling.name ?: ""
                        val isSameStem = sName.startsWith("$baseName.", ignoreCase = true) ||
                            (baseName.isNotBlank() && sName.equals("$baseName.json", ignoreCase = true)) ||
                            (shardInfo.isShard && (sName.startsWith("$groupKey.", ignoreCase = true) || sName.equals("$groupKey.json", ignoreCase = true)))
                        val isCompanionShard = shardInfo.isShard && extractShardInfo(sName).let {
                            it.isShard && it.groupKey.equals(shardInfo.groupKey, ignoreCase = true)
                        }
                        if (isSameStem || isCompanionShard) {
                            runCatching { sibling.delete() }
                        }
                    }
                }
                return targetDeleted
            }
        } catch (_: Exception) {
            return false
        }
    }
}
