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
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.InstalledFileInfo
import org.bindx.manager.ui.model.ManagerTab
import org.bindx.manager.ui.model.ModalityClassifier
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.ui.ModalityFilterBar
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.ModelListKeys
import org.bindx.runtime.common.ui.availableModalityFilters
import org.bindx.runtime.common.ui.filterAndSortModels
import org.bindx.runtime.common.ui.rememberModalityListState
import org.bindx.runtime.common.ui.sizeTextToBytes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManagerDashboard(
    app: ModelManagerApp,
    catalog: List<CatalogModel>,
    isRecipeMode: Boolean,
    recipeCallingApp: String,
    recipePurpose: String,
    recipeSuggestedModel: String,
    recipeModality: String,
    onFulfillComplete: () -> Unit,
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
                val files = dir?.listFiles()?.filter {
                    it.name?.endsWith(".gguf", ignoreCase = true) == true ||
                        it.name?.endsWith(".bin", ignoreCase = true) == true ||
                        it.name?.endsWith(".onnx", ignoreCase = true) == true
                }?.map {
                    InstalledFileInfo(it.name ?: "model.gguf", it.length(), it)
                } ?: emptyList()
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

    // Combine daemon discovered models and SAF installed files into unified Playground models
    val playgroundModels = remember(daemonModels, installedFiles, catalog) {
        val result = mutableListOf<PlaygroundModel>()
        daemonModels.forEach { dm ->
            val detected = ModalityClassifier.detectModality(dm.id, dm.modality)
            val baseName = dm.displayName.ifBlank { dm.id }
            result.add(
                PlaygroundModel(
                    id = dm.id,
                    displayName = baseName,
                    modality = detected,
                    tier = dm.tier.ifBlank { "STANDARD" },
                    sizeBytes = dm.sizeBytes,
                    contextWindow = dm.contextWindow,
                    format = dm.format.ifBlank { "GGUF" },
                    voices = dm.voices,
                    modalitiesCsv = dm.modalitiesCsv,
                    maxImageEdge = dm.maxImageEdge.takeIf { it > 0 } ?: 1024,
                ),
            )
            if (ModalityClassifier.speaksAsSecondaryModality(detected, dm.modalitiesCsv)) {
                result.add(
                    PlaygroundModel(
                        id = dm.id,
                        displayName = "$baseName (Speech)",
                        modality = Modality.TTS,
                        tier = dm.tier.ifBlank { "STANDARD" },
                        sizeBytes = dm.sizeBytes,
                        contextWindow = dm.contextWindow,
                        format = dm.format.ifBlank { "GGUF" },
                        voices = dm.voices,
                        modalitiesCsv = dm.modalitiesCsv,
                    ),
                )
            }
            // Expose a Vision Playground entry for multimodal models whose primary modality is TEXT_LLM
            if (detected != Modality.VISION && ModalityClassifier.supportsVision(dm.id, dm.modality, dm.modalitiesCsv)) {
                result.add(
                    PlaygroundModel(
                        id = dm.id,
                        displayName = "$baseName (Vision)",
                        modality = Modality.VISION,
                        tier = dm.tier.ifBlank { "STANDARD" },
                        sizeBytes = dm.sizeBytes,
                        contextWindow = dm.contextWindow,
                        format = dm.format.ifBlank { "GGUF" },
                        modalitiesCsv = dm.modalitiesCsv,
                        maxImageEdge = dm.maxImageEdge.takeIf { it > 0 } ?: 1024,
                    ),
                )
            }
        }
        installedFiles.forEach { file ->
            val baseName = file.name.substringBeforeLast(".")
            if (result.none { it.id.equals(baseName, ignoreCase = true) || it.displayName.equals(file.name, ignoreCase = true) }) {
                val matchedCatalog = catalog.find { it.id.equals(baseName, ignoreCase = true) || it.name.equals(baseName, ignoreCase = true) }
                val detected = ModalityClassifier.detectModality(file.name, matchedCatalog?.modalityCode)
                val displayName = matchedCatalog?.name ?: file.name
                result.add(
                    PlaygroundModel(
                        id = baseName,
                        displayName = displayName,
                        modality = detected,
                        tier = matchedCatalog?.tier ?: "STANDARD",
                        sizeBytes = file.sizeBytes,
                        contextWindow = if (detected == Modality.TEXT_TO_IMAGE) 77 else 2048,
                    ),
                )
                if (detected != Modality.VISION && ModalityClassifier.supportsVision(file.name, matchedCatalog?.modalityCode)) {
                    result.add(
                        PlaygroundModel(
                            id = baseName,
                            displayName = "$displayName (Vision)",
                            modality = Modality.VISION,
                            tier = matchedCatalog?.tier ?: "STANDARD",
                            sizeBytes = file.sizeBytes,
                            contextWindow = 2048,
                        ),
                    )
                }
            }
        }
        // Built-in Android Platform Options
        result.add(
            PlaygroundModel(
                id = "platform-speech-recognizer",
                displayName = "Android Platform SpeechRecognizer",
                modality = Modality.STT,
                tier = "SYSTEM",
                format = "PLATFORM",
            ),
        )
        result.add(
            PlaygroundModel(
                id = "platform-text-to-speech",
                displayName = "Android Platform TextToSpeech",
                modality = Modality.TTS,
                tier = "SYSTEM",
                format = "PLATFORM",
            ),
        )
        result
    }

    var selectedPlaygroundModel by remember { mutableStateOf<PlaygroundModel?>(null) }
    LaunchedEffect(playgroundModels) {
        if (selectedPlaygroundModel == null && playgroundModels.isNotEmpty()) {
            selectedPlaygroundModel = playgroundModels.first()
        } else if (selectedPlaygroundModel != null &&
            playgroundModels.none {
                it.id == selectedPlaygroundModel?.id && it.modality == selectedPlaygroundModel?.modality
            }
        ) {
            selectedPlaygroundModel = playgroundModels.firstOrNull()
        }
    }

    var playgroundTelemetry by remember { mutableStateOf(PlaygroundTelemetry()) }

    // Dialogs
    if (isRecipeMode) {
        RecipeSetupDialog(
            callingApp = recipeCallingApp,
            purpose = recipePurpose,
            suggestedModelId = recipeSuggestedModel,
            hasFolder = selectedTreeUri != null,
            onDismiss = onFulfillComplete,
            onConfirm = {
                val matched = catalog.find { it.id == recipeSuggestedModel } ?: catalog.first()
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
                    try {
                        val baseName = toDelete.name.substringBeforeLast(".")
                        val parent = toDelete.documentFile.parentFile
                        parent?.findFile("$baseName.json")?.delete()
                    } catch (_: Exception) {}
                    toDelete.documentFile.delete()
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
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(innerPadding).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        if (showLegend) {
                            item { TaxonomyLegendCard() }
                        }

                        item { ActiveDownloadsCard(activeDownloads = activeDownloads) }

                        item { Text("Get Started in BindX", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp) }

                        item {
                            QuickStarterCard(
                                onDownloadStarter = {
                                    val starter = catalog.find { it.id.contains("smollm2") } ?: catalog.first()
                                    requireFolderAndDownload { uri -> onDownload(starter, uri) }
                                },
                            )
                        }

                        item {
                            SuiteCard(catalog = catalog, onDownload = { model ->
                                requireFolderAndDownload { uri -> onDownload(model, uri) }
                            })
                        }

                        item {
                            InstalledModelsSection(
                                installedFiles = installedFiles,
                                onDelete = { fileToDelete = it },
                            )
                        }

                        // Catalog items
                        // EPIC_MULTIMODAL_UX: filter / sort the catalog by modality.
                        val catalogKeys = { m: CatalogModel -> ModelListKeys(ModalityTags.of(m.modalityCode), m.name, sizeTextToBytes(m.sizeText)) }
                        val catalogFilters = availableModalityFilters(catalog.map { catalogKeys(it).tags })
                        val filtered = filterAndSortModels(catalog, catalogFilterState.filterIn(catalogFilters), catalogFilterState.sort, catalogKeys)
                        item {
                            ModalityFilterBar(state = catalogFilterState, available = catalogFilters, modelCount = catalog.size)
                        }
                        items(filtered.size) { idx ->
                            val model = filtered[idx]
                            ModelCatalogCard(
                                model = model,
                                isFolderSelected = selectedTreeUri != null,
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
                                        taskTag = "Text Generation",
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
                                when (selectedPlaygroundModel?.modality) {
                                    Modality.VISION -> app.playgroundVisionMessages.clear()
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
