package org.bindx.manager.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.marketplace.HuggingFaceMarketplace
import org.bindx.manager.marketplace.MarketplaceModel
import org.bindx.manager.ui.components.*
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.InstalledFileInfo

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

    val prefs = remember { context.getSharedPreferences("model_manager_prefs", Context.MODE_PRIVATE) }
    var selectedTreeUri by remember {
        mutableStateOf(prefs.getString("selected_tree_uri", null)?.let { Uri.parse(it) })
    }
    var pendingDownload by remember { mutableStateOf<((Uri) -> Unit)?>(null) }
    var showLegend by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showStatusChromePrototype by remember { mutableStateOf(false) }

    var liveSearchQuery by remember { mutableStateOf("") }
    var liveMarketplaceResults by remember { mutableStateOf<List<MarketplaceModel>>(emptyList()) }
    var isSearchingLive by remember { mutableStateOf(false) }

    var installedFiles by remember { mutableStateOf<List<InstalledFileInfo>>(emptyList()) }
    var fileToDelete by remember { mutableStateOf<InstalledFileInfo?>(null) }

    if (showStatusChromePrototype) {
        StatusChromePrototypeScreen(onBack = { showStatusChromePrototype = false })
        return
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
        }
    }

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
            DashboardTopBar(
                onHelp = { showLegend = !showLegend },
                onSettingsToggle = { showSettings = !showSettings },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (showLegend) {
                item { TaxonomyLegendCard() }
            }
            if (showSettings) {
                item {
                    StatusChromePrototypeEntry(onClick = { showStatusChromePrototype = true })
                }
                item {
                    StorageFolderCard(
                        selectedTreeUri = selectedTreeUri,
                        onSelectFolder = { folderLauncher.launch(null) },
                    )
                }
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

            // Catalog
            val filtered = catalog.filter { true } // keep filter hook for future tag filtering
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
                            taskColor = androidx.compose.ui.graphics.Color(0xFFF59E0B),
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

            item { SettingsSection(app = app) }
        }
    }
}
