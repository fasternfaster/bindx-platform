package org.bindx.manager.ui

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.client.DiscoveredModel
import org.bindx.core.Modality
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.data.db.DownloadFailureDatabase
import org.bindx.manager.downloader.DownloadControl
import org.bindx.manager.downloader.DownloadStatusNotifier
import org.bindx.manager.downloader.RepoSidecar
import org.bindx.manager.downloader.finishedCatalogDownloadIds
import org.bindx.manager.marketplace.HubFileIdentity
import org.bindx.manager.marketplace.HubSearch
import org.bindx.manager.marketplace.HuggingFaceMarketplace
import org.bindx.manager.marketplace.LiveQuery
import org.bindx.manager.ui.components.*
import org.bindx.manager.ui.components.playground.ImagePlaygroundHarness
import org.bindx.manager.ui.components.playground.SttPlaygroundHarness
import org.bindx.manager.ui.components.playground.TextPlaygroundHarness
import org.bindx.manager.ui.components.playground.TtsPlaygroundHarness
import org.bindx.manager.ui.components.playground.VisionPlaygroundHarness
import org.bindx.manager.ui.data.CatalogConfig
import org.bindx.manager.ui.data.CatalogCuratedSet
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.ManagerTab
import org.bindx.manager.ui.model.ModelVariant
import org.bindx.manager.ui.model.OptionalFile
import org.bindx.manager.ui.model.PlaygroundCatalog
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.manager.ui.model.findPlaygroundApiModel
import org.bindx.manager.ui.model.installedFileCard
import org.bindx.manager.ui.model.playgroundSelection
import org.bindx.manager.ui.model.playgroundSurface
import org.bindx.runtime.common.ModelFileIdentity
import org.bindx.runtime.common.R as CommonR
import org.bindx.runtime.common.folder.FolderOffer
import org.bindx.runtime.common.folder.ModelFolderShare
import org.bindx.runtime.common.folder.SharedFolderDialog
import org.bindx.runtime.common.ui.ChromeTab
import org.bindx.runtime.common.ui.DashboardBrandHeader
import org.bindx.runtime.common.ui.DismissKeyboardOnChange
import org.bindx.runtime.common.ui.LocalScrollCollapseState
import org.bindx.runtime.common.ui.ModalityFilterBar
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.ModelListKeys
import org.bindx.runtime.common.ui.ScrollAwareTopBar
import org.bindx.runtime.common.ui.availableHardwareBackendFilters
import org.bindx.runtime.common.ui.ToolCallCapability
import org.bindx.runtime.common.ui.availableModalityFiltersOf
import org.bindx.runtime.common.ui.detectHardwareBackendTags
import org.bindx.runtime.common.ui.filterAndSortModels
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator
import org.bindx.runtime.common.ui.rememberModalityListState
import org.bindx.runtime.common.ui.rememberScrollCollapseState
import org.bindx.runtime.common.ui.resolveDefaultCurrentAccel
import org.bindx.runtime.common.ui.sizeTextToBytes
import org.bindx.runtime.engine.HardwareAssetMatrix

private data class DownloadUiState(
    val progress: Int?,
    val paused: Boolean,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val bytesPerSecond: Long = 0L,
)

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
    wishlistPayload: String? = null,
    onFulfillComplete: () -> Unit,
    onDismissDownload: () -> Unit = onFulfillComplete,
    onDownload: (CatalogModel, Uri) -> Unit,
    pendingModelId: String? = null,
    pendingModelSha: String? = null,
    pendingModelFile: String? = null,
    openDownloadsNonce: Int = 0,
    onOpenDownloadsHandled: () -> Unit = {},
    openLocalApiServerNonce: Int = 0,
    onOpenLocalApiServerHandled: () -> Unit = {},
    onPendingModelHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val deviceRamBytes = remember {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager?.getMemoryInfo(info)
        info.totalMem
    }

    var currentTab by remember { mutableStateOf(ManagerTab.CATALOG) }
    val chrome = rememberScrollCollapseState()

    val prefs = remember { context.getSharedPreferences("model_manager_prefs", Context.MODE_PRIVATE) }
    val debuggable = remember(context) {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
    var showAccessPreview by remember { mutableStateOf(prefs.getBoolean(SHOW_ACCESS_PREVIEW_PREF, true)) }
    var selectedTreeUri by remember {
        mutableStateOf(prefs.getString("selected_tree_uri", null)?.let { Uri.parse(it) })
    }
    var pendingDownload by remember { mutableStateOf<((Uri) -> Unit)?>(null) }
    var showLegend by remember { mutableStateOf(false) }
    var openCuratedSet by remember { mutableStateOf<CatalogCuratedSet?>(null) }
    var openDetailsModel by remember { mutableStateOf<CatalogModel?>(null) }
    var openApiModelDetails by remember { mutableStateOf<org.bindx.manager.cloud.RegisteredApiModel?>(null) }
    val detectedSoc = remember { HardwareAssetMatrix.getSocModel() }

    var catalogBrowse by remember { mutableStateOf(CatalogBrowse.BINDX) }

    DismissKeyboardOnChange(
        currentTab,
        catalogBrowse,
        openDetailsModel?.id,
        openApiModelDetails != null,
        openCuratedSet != null,
        showLegend,
        pendingDownload != null,
    )
    var liveQuery by remember { mutableStateOf(LiveQuery()) }
    var liveDraft by remember { mutableStateOf("") }
    var liveModels by remember { mutableStateOf<List<CatalogModel>>(emptyList()) }
    var liveNextUrl by remember { mutableStateOf<String?>(null) }
    var liveOmittedForRam by remember { mutableIntStateOf(0) }
    var isSearchingLive by remember { mutableStateOf(false) }
    var liveJob by remember { mutableStateOf<Job?>(null) }
    val liveSearchToken = remember { intArrayOf(0) }

    fun loadLivePages(urls: List<String>) {
        val token = ++liveSearchToken[0]
        liveJob?.cancel()
        val repos = catalog.mapNotNull { model -> model.hfRepo.ifBlank { null } }.toSet()
        val ramBytes = deviceRamBytes
        val compatibleOnly = liveQuery.compatibleOnly
        val sort = liveQuery.sort
        val ascending = liveQuery.ascending
        val job = coroutineScope.launch {
            isSearchingLive = true
            liveModels = emptyList()
            liveNextUrl = null
            liveOmittedForRam = 0
            try {
                var pendingUrls: List<String>? = urls
                var skips = 0
                var fitted = emptyList<CatalogModel>()
                var nextUrl: String? = null
                var omitted = 0
                while (pendingUrls != null && pendingUrls.isNotEmpty() && isActive && token == liveSearchToken[0]) {
                    val page = HuggingFaceMarketplace.fetchLivePages(
                        urls = pendingUrls,
                        deviceSoc = detectedSoc,
                        verifiedRepos = repos,
                        sort = sort,
                        ascending = ascending,
                    )
                    if (!isActive || token != liveSearchToken[0]) return@launch
                    val slots = arrayOfNulls<CatalogModel>(page.models.size)
                    val kept = HuggingFaceMarketplace.applyDeviceRam(
                        page.models,
                        detectedSoc,
                        ramBytes,
                        compatibleOnly,
                    ) { index, model ->
                        if (!isActive || token != liveSearchToken[0]) return@applyDeviceRam
                        liveModels = HubSearch.publishKept(slots, index, model)
                    }
                    if (!isActive || token != liveSearchToken[0]) return@launch
                    val hasNext = !page.nextUrl.isNullOrBlank()
                    if (compatibleOnly && HubSearch.skipFilteredPage(page.models.size, kept.size, skips, hasNext)) {
                        skips++
                        pendingUrls = listOfNotNull(page.nextUrl)
                        liveModels = emptyList()
                        continue
                    }
                    fitted = kept
                    nextUrl = page.nextUrl
                    omitted = page.models.size - kept.size
                    break
                }
                if (!isActive || token != liveSearchToken[0]) return@launch
                liveOmittedForRam = omitted
                liveModels = fitted
                liveNextUrl = nextUrl
            } finally {
                if (isActive && token == liveSearchToken[0]) isSearchingLive = false
            }
        }
        liveJob = job
    }

    fun loadLivePage(url: String) = loadLivePages(listOf(url))

    // BindX Client connection & Daemon models
    var bindxClient by remember { mutableStateOf<BindXClient?>(null) }
    var serviceConnection by remember { mutableStateOf<ServiceConnection?>(null) }
    var daemonModels by remember { mutableStateOf<List<DiscoveredModel>>(emptyList()) }

    var folderInstalledIds by remember { mutableStateOf(emptySet<String>()) }
    val catalogIds = remember(catalog) { catalog.map { it.id } }
    val knownModelIds = remember(catalogIds, liveModels, openDetailsModel?.id) {
        (catalogIds + liveModels.map { it.id } + listOfNotNull(openDetailsModel?.id)).distinct()
    }

    suspend fun readFolderInstalled(uri: Uri?, ids: Collection<String> = knownModelIds): Set<String> {
        if (uri == null || ids.isEmpty()) return emptySet()
        return withContext(Dispatchers.IO) {
            val root = DocumentFile.fromTreeUri(context, uri) ?: return@withContext emptySet()
            finishedCatalogDownloadIds(root, ids)
        }
    }

    LaunchedEffect(selectedTreeUri, knownModelIds) {
        folderInstalledIds = readFolderInstalled(selectedTreeUri, knownModelIds)
    }

    val installedModelIds = remember(daemonModels, catalog, folderInstalledIds) {
        buildSet {
            addAll(daemonModels.map { it.id })
            addAll(folderInstalledIds)
            addAll(
                ModelFileIdentity.matchingCatalogIds(
                    daemonModels.flatMap { it.fileSha256s },
                    catalog.map { it.id to it.identityDigests() },
                ),
            )
        }
    }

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

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == "org.bindx.runtime.action.SYNC_CLOUD_MODELS") {
                    bindxClient?.let { refreshDaemonModels(it) }
                }
            }
        }
        val filter = IntentFilter("org.bindx.runtime.action.SYNC_CLOUD_MODELS")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    val digestPending = daemonModels.any { !it.digestSettled }
    LaunchedEffect(digestPending) {
        if (!digestPending) return@LaunchedEffect
        while (true) {
            delay(3_000)
            bindxClient?.let { refreshDaemonModels(it) }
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

    LaunchedEffect(liveQuery, catalogBrowse) {
        if (catalogBrowse == CatalogBrowse.BINDX) return@LaunchedEffect
        loadLivePages(HubSearch.pageUrls(liveQuery))
    }

    var folderOffer by remember { mutableStateOf<FolderOffer?>(null) }
    var handoffUri by remember { mutableStateOf<String?>(null) }

    fun saveTree(uri: Uri) {
        ModelFolderShare.takeGrantedFolder(context, uri, needWrite = true)
        prefs.edit().putString("selected_tree_uri", uri.toString()).apply()
        selectedTreeUri = uri
        pendingDownload?.invoke(uri)
        pendingDownload = null
    }

    val folderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) saveTree(uri)
    }

    val handoffLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val granted = result.data?.data
        val wanted = handoffUri
        if (result.resultCode == Activity.RESULT_OK && granted != null &&
            ModelFolderShare.takeGrantedFolder(context, granted, needWrite = true)
        ) {
            saveTree(granted)
        } else if (wanted != null) {
            Toast.makeText(context, "Select that folder to allow access", Toast.LENGTH_LONG).show()
            folderLauncher.launch(Uri.parse(ModelFolderShare.pickerInitialUri(wanted)))
        }
    }

    LaunchedEffect(Unit) {
        val remote = withContext(Dispatchers.IO) { ModelFolderShare.readRemoteFolder(context) }
        val dismissed = prefs.getString(ModelFolderShare.DISMISSED_REMOTE_FOLDER_KEY, null)
        folderOffer = ModelFolderShare.offer(
            listOfNotNull(selectedTreeUri?.toString()),
            remote,
            addAlongside = false,
            dismissedUri = dismissed,
        )
    }

    fun useSharedFolder(offer: FolderOffer) {
        folderOffer = null
        prefs.edit().remove(ModelFolderShare.DISMISSED_REMOTE_FOLDER_KEY).apply()
        Toast.makeText(context, "Select: ${offer.label}", Toast.LENGTH_LONG).show()
        // Primary SAF folder grants must originate from the system document tree picker
        // so that workers have full persistable read/write access.
        folderLauncher.launch(Uri.parse(ModelFolderShare.pickerInitialUri(offer.uri)))
    }

    fun dismissSharedFolder(offer: FolderOffer) {
        folderOffer = null
        prefs.edit().putString(ModelFolderShare.DISMISSED_REMOTE_FOLDER_KEY, offer.uri).apply()
    }

    val queuedDownloads = remember { mutableStateMapOf<String, CatalogModel>() }

    fun requireFolderAndDownload(downloadAction: (Uri) -> Unit) {
        if (selectedTreeUri != null) {
            downloadAction(selectedTreeUri!!)
        } else {
            pendingDownload = downloadAction
            folderLauncher.launch(null)
        }
    }

    fun enqueueDownload(model: CatalogModel) {
        queuedDownloads[model.id] = model
        requireFolderAndDownload { uri -> onDownload(model, uri) }
    }

    val workManager = remember { WorkManager.getInstance(context) }
    val workInfos by workManager
        .getWorkInfosByTagFlow("model_download")
        .collectAsState(initial = null)

    val activeDownloads = remember(workInfos) {
        workInfos.orEmpty().filter { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
    }
    remember(context) { DownloadControl.ensureLoaded(context) }
    val pauseTick by DownloadControl.updates.collectAsState()
    val pausedDownloads = remember(pauseTick) { DownloadControl.pausedList() }

    fun downloadLabel(modelId: String): String = pausedDownloads.firstOrNull { it.modelId == modelId }?.name?.takeIf { it.isNotBlank() }
        ?: catalog.firstOrNull { it.id == modelId }?.name
        ?: liveModels.firstOrNull { it.id == modelId }?.name
        ?: openDetailsModel?.takeIf { it.id == modelId }?.name
        ?: modelId

    fun modelForDownload(modelId: String): CatalogModel? = queuedDownloads[modelId]
        ?: catalog.firstOrNull { it.id == modelId }
        ?: liveModels.firstOrNull { it.id == modelId }
        ?: openDetailsModel?.takeIf { it.id == modelId }

    fun knownTotal(modelId: String): Long {
        val model = modelForDownload(modelId) ?: return 0L
        return HubSearch.catalogBytes(model)
    }

    fun withKnownTotal(reported: Long, modelId: String): Long = org.bindx.manager.downloader.preferDownloadTotal(reported, knownTotal(modelId))

    fun downloadState(modelId: String): DownloadUiState {
        val running = activeDownloads.firstOrNull { it.tags.contains(modelId) }
        if (running != null) {
            val data = running.progress
            val bytes = data.getLong(org.bindx.manager.downloader.ModelDownloadWorker.KEY_BYTES, 0L)
            val reported = data.getLong(org.bindx.manager.downloader.ModelDownloadWorker.KEY_TOTAL, 0L)
            return DownloadUiState(
                progress = data.getInt(org.bindx.manager.downloader.ModelDownloadWorker.KEY_PROGRESS, 0),
                paused = false,
                downloadedBytes = bytes,
                totalBytes = withKnownTotal(reported, modelId),
                bytesPerSecond = data.getLong(org.bindx.manager.downloader.ModelDownloadWorker.KEY_RATE, 0L),
            )
        }
        val paused = pausedDownloads.firstOrNull { it.modelId == modelId } ?: return DownloadUiState(null, false)
        return DownloadUiState(
            paused.percent,
            true,
            paused.downloadedBytes,
            withKnownTotal(paused.totalBytes, modelId),
        )
    }

    /** A paused resume keeps the file list already confirmed. A new pick replaces it. */
    fun enqueueVariant(model: CatalogModel, variant: ModelVariant) {
        val selected = model.forDownload(variant)
        val queued = queuedDownloads[model.id]
        val state = downloadState(model.id)
        val active = state.progress != null || state.paused
        val sameFiles = selected.packageFiles.map { it.path }.toSet() == model.packageFiles.map { it.path }.toSet()
        enqueueDownload(if (queued != null && active && sameFiles) queued else selected)
    }

    fun enqueueIncoming(incoming: CatalogModel) {
        val original = catalog.firstOrNull { it.id == incoming.id } ?: incoming
        val queued = queuedDownloads[incoming.id]
        val state = downloadState(incoming.id)
        val active = state.progress != null || state.paused
        val sameFiles = incoming.packageFiles.map { it.path }.toSet() == original.packageFiles.map { it.path }.toSet()
        enqueueDownload(if (queued != null && active && sameFiles) queued else incoming)
    }

    /** Missing optional files go into the installed folder. A running or paused download keeps its file list. */
    fun enqueueOptional(model: CatalogModel, selected: List<OptionalFile>) {
        if (selected.isEmpty()) return
        val state = downloadState(model.id)
        if (state.progress != null || state.paused) return
        enqueueDownload(model.optionalDownload(selected))
    }

    fun stopDownload(modelId: String, name: String, pause: Boolean) {
        if (pause) {
            val running = activeDownloads.firstOrNull { it.tags.contains(modelId) }
            val saved = DownloadControl.pausedOf(modelId)
            val data = running?.progress
            val percent = data?.getInt(org.bindx.manager.downloader.ModelDownloadWorker.KEY_PROGRESS, 0)
                ?: saved?.percent
                ?: 0
            val bytes = data?.getLong(org.bindx.manager.downloader.ModelDownloadWorker.KEY_BYTES, 0L)
                ?: saved?.downloadedBytes
                ?: 0L
            val reportedTotal = data?.getLong(org.bindx.manager.downloader.ModelDownloadWorker.KEY_TOTAL, 0L)
                ?: saved?.totalBytes
                ?: 0L
            val total = withKnownTotal(reportedTotal, modelId)
            DownloadControl.requestPause(modelId)
            DownloadControl.markPaused(context, modelId, name, percent, bytes, total)
        } else {
            DownloadControl.requestCancel(modelId)
            DownloadControl.forgetPaused(context, modelId)
            val stillRunning = activeDownloads.any { it.tags.contains(modelId) }
            if (!stillRunning) {
                val tree = selectedTreeUri
                coroutineScope.launch(Dispatchers.IO) {
                    DownloadControl.deletePartialFiles(context, tree, modelId)
                }
            }
        }
        workManager.cancelAllWorkByTag(modelId)
    }

    val notificationPermission = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { }
    var askedNotifications by remember { mutableStateOf(false) }
    LaunchedEffect(activeDownloads.isNotEmpty(), pausedDownloads.isNotEmpty()) {
        val needsShade = activeDownloads.isNotEmpty() || pausedDownloads.isNotEmpty()
        if (!needsShade || askedNotifications || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@LaunchedEffect
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            askedNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(workInfos, pauseTick) {
        if (workInfos == null || activeDownloads.isNotEmpty()) return@LaunchedEffect
        val next = pausedDownloads.lastOrNull()
        if (next != null) {
            DownloadStatusNotifier.showPaused(
                context,
                next.modelId,
                next.name,
                next.percent,
                next.downloadedBytes,
                withKnownTotal(next.totalBytes, next.modelId),
            )
        } else {
            DownloadStatusNotifier.clearShade(context)
        }
    }

    fun openDownloadModel(modelId: String) {
        val model = modelForDownload(modelId) ?: return
        currentTab = ManagerTab.CATALOG
        openCuratedSet = null
        openDetailsModel = model
    }

    fun modelByIdentity(id: String?, sha: String?): CatalogModel? {
        val want = ModelFileIdentity.normalizeAll(sha)
        if (want.isNotEmpty()) {
            val found = catalog.firstOrNull { model -> model.identityDigests().any { it in want } }
                ?: liveModels.firstOrNull { model -> model.identityDigests().any { it in want } }
            if (found == null) return null
            val match = found.variants.firstOrNull { variant ->
                ModelFileIdentity.normalizeSha256(variant.sha256) in want ||
                    variant.packageFiles.any { ModelFileIdentity.normalizeSha256(it.sha256) in want }
            }
            return if (match == null) found else found.forDownload(match)
        }
        if (!id.isNullOrBlank()) return modelForDownload(id)
        return null
    }

    LaunchedEffect(openDownloadsNonce) {
        if (openDownloadsNonce <= 0) return@LaunchedEffect
        currentTab = ManagerTab.CATALOG
        catalogBrowse = CatalogBrowse.BINDX
        openCuratedSet = null
        openApiModelDetails = null
        if (pendingModelId.isNullOrBlank()) {
            openDetailsModel = null
        }
        chrome.expand()
        onOpenDownloadsHandled()
    }

    LaunchedEffect(openLocalApiServerNonce) {
        if (openLocalApiServerNonce <= 0) return@LaunchedEffect
        currentTab = ManagerTab.SETTINGS
        openCuratedSet = null
        openDetailsModel = null
        openApiModelDetails = null
        chrome.expand()
        onOpenLocalApiServerHandled()
    }

    var localInstalledIds by remember { mutableStateOf(setOf<String>()) }
    var appliedPending by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pendingModelId, pendingModelSha, pendingModelFile, openDownloadsNonce, catalog, liveModels) {
        if (pendingModelId.isNullOrBlank() && pendingModelSha.isNullOrBlank() && pendingModelFile.isNullOrBlank()) {
            appliedPending = null
            return@LaunchedEffect
        }
        val token = "$openDownloadsNonce|${pendingModelId.orEmpty()}|${pendingModelSha.orEmpty()}|${pendingModelFile.orEmpty()}"
        if (appliedPending != token) {
            appliedPending = token
            currentTab = ManagerTab.CATALOG
            catalogBrowse = CatalogBrowse.BINDX
            openCuratedSet = null
            openApiModelDetails = null
            chrome.expand()
        }
        val apiMatch = if (!pendingModelId.isNullOrBlank()) {
            app.webApiRepo.registeredModels.value.firstOrNull { it.modelId == pendingModelId }
        } else {
            null
        }
        if (apiMatch != null) {
            currentTab = ManagerTab.API
            openApiModelDetails = apiMatch
            openDetailsModel = null
            onPendingModelHandled()
            return@LaunchedEffect
        }

        val catalogMatch = modelByIdentity(pendingModelId, pendingModelSha)
        val model = catalogMatch ?: installedFileCard(pendingModelId, pendingModelFile, pendingModelSha)
        if (model == null) {
            openDetailsModel = null
            onPendingModelHandled()
            return@LaunchedEffect
        }
        if (catalogMatch == null) localInstalledIds = localInstalledIds + model.id
        openCuratedSet = null
        openDetailsModel = model
        onPendingModelHandled()
    }

    LaunchedEffect(openDetailsModel?.id, openDetailsModel?.hfRepo, openDetailsModel?.sourceFileName) {
        val model = openDetailsModel ?: return@LaunchedEffect
        if (model.hfRepo.isNotBlank() || model.downloadUrl.contains("huggingface.co/")) return@LaunchedEffect
        if (model.sourceFileName.isBlank() || model.sha256.isBlank()) return@LaunchedEffect
        val token = app.vault.getHfToken()
        val tree = selectedTreeUri
        val match = withContext(Dispatchers.IO) {
            val found = runCatching { HubFileIdentity.findRepo(model.sourceFileName, model.sha256, token) }.getOrNull()
            if (found != null && tree != null) {
                runCatching {
                    RepoSidecar.save(context, tree, model.id, model.sourceFileName, found.repoId, found.downloadUrl)
                }
            }
            found
        }
        val current = openDetailsModel
        if (match != null && current?.id == model.id && current.hfRepo.isBlank()) {
            openDetailsModel = current.copy(
                hfRepo = match.repoId,
                downloadUrl = match.downloadUrl,
                author = match.repoId.substringBefore('/', ""),
            )
        }
    }

    val failureDao = remember { DownloadFailureDatabase.getInstance(context).downloadFailureDao() }
    val failedDownloads by failureDao.getAllFlow().collectAsState(initial = emptyList())

    val webApiEndpoints by app.webApiRepo.endpoints.collectAsState()
    val registeredApiModels by app.webApiRepo.registeredModels.collectAsState()
    val hasApiModels = remember(webApiEndpoints, registeredApiModels) {
        webApiEndpoints.isNotEmpty() || registeredApiModels.isNotEmpty()
    }

    val visibleTabs = remember(hasApiModels) {
        if (hasApiModels) {
            ManagerTab.entries
        } else {
            ManagerTab.entries.filter { it != ManagerTab.API }
        }
    }

    LaunchedEffect(hasApiModels, currentTab) {
        if (!hasApiModels && currentTab == ManagerTab.API) {
            currentTab = ManagerTab.CATALOG
        }
    }

    LaunchedEffect(workInfos, selectedTreeUri, knownModelIds) {
        val infos = workInfos ?: return@LaunchedEffect
        if (infos.any { it.state == WorkInfo.State.SUCCEEDED }) {
            bindxClient?.let { refreshDaemonModels(it) }
            folderInstalledIds = readFolderInstalled(selectedTreeUri, knownModelIds)
        }
    }

    val playgroundModels = remember(daemonModels) { PlaygroundCatalog.entries(daemonModels) }

    var selectedPlaygroundModel by remember { mutableStateOf<PlaygroundModel?>(null) }
    var pendingPlaygroundApiTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(playgroundModels, pendingPlaygroundApiTarget) {
        val pending = pendingPlaygroundApiTarget
        if (pending != null) {
            val match = findPlaygroundApiModel(playgroundModels, pending.first, pending.second)
            if (match != null) {
                selectedPlaygroundModel = match
                pendingPlaygroundApiTarget = null
                return@LaunchedEffect
            }
        }
        selectedPlaygroundModel = playgroundSelection(selectedPlaygroundModel, playgroundModels)
    }

    LaunchedEffect(currentTab, bindxClient) {
        if (currentTab == ManagerTab.TEST_WORKSPACE) {
            bindxClient?.let { refreshDaemonModels(it) }
        }
    }

    fun openApiModelInPlayground(endpointId: String, modelId: String) {
        val match = findPlaygroundApiModel(playgroundModels, endpointId, modelId)
        if (match != null) {
            pendingPlaygroundApiTarget = null
            selectedPlaygroundModel = match
        } else {
            pendingPlaygroundApiTarget = endpointId to modelId
            bindxClient?.let { refreshDaemonModels(it) }
        }
        currentTab = ManagerTab.TEST_WORKSPACE
    }

    var playgroundTelemetry by remember { mutableStateOf(PlaygroundTelemetry()) }

    // In-place requirements state (AST-04.2, AST-04.3)
    val hasActiveRequirements = isRecipeMode || (isDownloadMode && recipeSuggestedModel.isNotBlank())
    val wishlistGroups = remember(wishlistPayload) {
        org.bindx.manager.ui.components.RecipeFulfillmentMatcher.parseWishlistPayload(wishlistPayload)
    }
    val matchedGroups = remember(wishlistGroups, catalog, installedModelIds, detectedSoc) {
        if (wishlistGroups.isEmpty()) {
            emptyList()
        } else {
            org.bindx.manager.ui.components.RecipeFulfillmentMatcher.matchGroups(
                groups = wishlistGroups,
                catalog = catalog,
                installedModelIds = installedModelIds,
                deviceSoc = detectedSoc,
            )
        }
    }
    val recommendedRequirementModels = remember(matchedGroups, catalog, recipeSuggestedModel, installedModelIds) {
        val fromGroups = matchedGroups
            .flatMap { it.candidates }
            .filter { !it.isInstalled && it.model.id !in installedModelIds }
            .map { it.model }
        val singleMatch = RecipeSetup.match(catalog, recipeSuggestedModel)
            ?.takeIf { it.id !in installedModelIds }
        (fromGroups + listOfNotNull(singleMatch)).distinctBy { it.id }
    }

    CompositionLocalProvider(LocalScrollCollapseState provides chrome) {
        Scaffold(
        topBar = {
            val catalogPercent = if (currentTab == ManagerTab.CATALOG) {
                null
            } else {
                val running = activeDownloads.firstOrNull()
                when {
                    running != null -> "${running.progress.getInt(org.bindx.manager.downloader.ModelDownloadWorker.KEY_PROGRESS, 0)}%"
                    pausedDownloads.isNotEmpty() -> "${pausedDownloads.last().percent}%"
                    else -> null
                }
            }
            val selectedIndex = visibleTabs.indexOf(currentTab).coerceAtLeast(0)
            ScrollAwareTopBar(
                tabs = visibleTabs.map { tab ->
                    val title = if (tab == ManagerTab.CATALOG && catalogPercent != null) {
                        "${tab.title} $catalogPercent"
                    } else {
                        tab.title
                    }
                    ChromeTab(title, tab.icon)
                },
                selectedTabIndex = selectedIndex,
                state = chrome,
                onTabSelected = { index ->
                    val tab = visibleTabs[index]
                    if (tab == currentTab) {
                        chrome.expand()
                    } else {
                        currentTab = tab
                        openCuratedSet = null
                        openDetailsModel = null
                        openApiModelDetails = null
                    }
                },
                header = {
                    DashboardBrandHeader(
                        title = "BindX Manager",
                        tagline = "Model Downloader & Cloud Bridge",
                        iconRes = CommonR.drawable.ic_bindx_manager_logo,
                    )
                },
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(chrome.connection)
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (currentTab) {
                    ManagerTab.CATALOG -> {
                        val catalogFilterState = rememberModalityListState()
                        LaunchedEffect(recipeModality, isDownloadMode, recipeSuggestedModel, catalog) {
                            if (recipeSuggestedModel.isNotBlank()) {
                                val targetTab = when (recipeModality.trim().uppercase()) {
                                    "STT" -> CatalogBrowse.STT
                                    "TTS" -> CatalogBrowse.TTS
                                    "VISION", "VIDEO" -> CatalogBrowse.MULTI
                                    else -> CatalogBrowse.TEXT
                                }
                                catalogBrowse = targetTab
                                val resolved = resolveHfSearchQuery(recipeSuggestedModel, catalog)
                                liveDraft = resolved
                                liveQuery = HubSearch.withModality(liveQuery, targetTab.modality!!).copy(search = resolved)
                            } else if (isDownloadMode && recipeModality.isNotBlank()) {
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
                        // contentPadding is vertical only so the curated row can draw to the screen edges; every other item
                        // adds its own side gutter.
                        val sidePadding = 16.dp
                        val sideGutter = Modifier.padding(horizontal = sidePadding)
                        val catalogListState = rememberLazyListState()
                        val browseBarClearance = 72.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                        LaunchedEffect(catalogBrowse) {
                            catalogListState.scrollToItem(0)
                        }
                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyColumn(
                                state = catalogListState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .windowInsetsPadding(WindowInsets.ime)
                                    .lazyScrollPositionIndicator(catalogListState),
                                contentPadding = PaddingValues(top = 0.dp, bottom = browseBarClearance),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                if (hasActiveRequirements) {
                                    item {
                                        Box(sideGutter) {
                                            org.bindx.manager.ui.components.RequirementsFulfillmentBanner(
                                                callingApp = recipeCallingApp,
                                                matchedGroups = matchedGroups,
                                                isSearchingHf = catalogBrowse != CatalogBrowse.BINDX,
                                                hasFolder = selectedTreeUri != null,
                                                folderOffer = folderOffer,
                                                onUseFolderOffer = { useSharedFolder(it) },
                                                onDismissFolderOffer = { dismissSharedFolder(it) },
                                                onSearchModalityOnHf = { group ->
                                                    val targetTab = when (group.request.requiredModality.uppercase()) {
                                                        "STT" -> CatalogBrowse.STT
                                                        "TTS" -> CatalogBrowse.TTS
                                                        "VISION", "VIDEO" -> CatalogBrowse.MULTI
                                                        else -> CatalogBrowse.TEXT
                                                    }
                                                    catalogBrowse = targetTab
                                                    liveDraft = ""
                                                    liveQuery = HubSearch.withModality(liveQuery, targetTab.modality!!).copy(search = "")
                                                },
                                                onSwitchToHfSearch = {
                                                    val firstMod = matchedGroups.firstOrNull { g ->
                                                        g.candidates.none { it.isInstalled }
                                                    }?.request?.requiredModality?.uppercase()
                                                    val targetTab = when (firstMod) {
                                                        "STT" -> CatalogBrowse.STT
                                                        "TTS" -> CatalogBrowse.TTS
                                                        "VISION", "VIDEO" -> CatalogBrowse.MULTI
                                                        else -> CatalogBrowse.TEXT
                                                    }
                                                    catalogBrowse = targetTab
                                                    liveDraft = ""
                                                    liveQuery = HubSearch.withModality(liveQuery, targetTab.modality!!).copy(search = "")
                                                },
                                                onSwitchToCatalog = { catalogBrowse = CatalogBrowse.BINDX },
                                                onDismiss = onDismissDownload,
                                            )
                                        }
                                    }
                                    if (catalogBrowse == CatalogBrowse.BINDX && recommendedRequirementModels.isNotEmpty()) {
                                        item {
                                            Text(
                                                text = "Recommended for ${recipeCallingApp.ifBlank { "this app" }}",
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 15.sp,
                                                modifier = sideGutter,
                                            )
                                        }
                                        items(recommendedRequirementModels.size) { idx ->
                                            val model = recommendedRequirementModels[idx]
                                            val (dlProgress, dlPaused) = downloadState(model.id)
                                            Box(sideGutter) {
                                                ModelCatalogCard(
                                                    model = model,
                                                    isFolderSelected = selectedTreeUri != null,
                                                    deviceSoc = detectedSoc,
                                                    isInstalled = model.id in installedModelIds,
                                                    downloadProgress = dlProgress,
                                                    downloadPaused = dlPaused,
                                                    onOpenDetails = { openDetailsModel = model },
                                                    onDownload = { variant ->
                                                        enqueueVariant(model, variant)
                                                        onFulfillComplete()
                                                    },
                                                    onStopDownload = { pause -> stopDownload(model.id, model.name, pause) },
                                                )
                                            }
                                        }
                                    }
                                }

                                if (catalogBrowse == CatalogBrowse.BINDX && showLegend) {
                                    item { Box(sideGutter) { TaxonomyLegendCard() } }
                                }

                                item {
                                    Box(sideGutter) {
                                        ActiveDownloadsCard(
                                            activeDownloads = activeDownloads,
                                            pausedDownloads = pausedDownloads,
                                            failedDownloads = failedDownloads,
                                            labelFor = { downloadLabel(it) },
                                            onDismissFailed = { failure -> coroutineScope.launch { failureDao.dismiss(failure.workId) } },
                                            onStopDownload = { modelId, pause -> stopDownload(modelId, downloadLabel(modelId), pause) },
                                            onResumeDownload = { modelId ->
                                                modelForDownload(modelId)?.let { enqueueDownload(it) }
                                            },
                                            onOpenModel = { openDownloadModel(it) },
                                            knownTotalFor = { knownTotal(it) },
                                        )
                                    }
                                }

                                if (catalogError != null) {
                                    item {
                                        Box(sideGutter) {
                                            Text(
                                                "Catalog config error: $catalogError",
                                                color = Color(0xFFFF5252),
                                                fontSize = 13.sp,
                                                modifier = Modifier.padding(vertical = 4.dp),
                                            )
                                        }
                                    }
                                }

                                if (catalogBrowse == CatalogBrowse.BINDX && catalogTutorial.visible) {
                                    item { Box(sideGutter) { org.bindx.manager.ui.components.FeatureTutorialCard(catalogTutorial) } }
                                }

                                if (catalogBrowse == CatalogBrowse.BINDX) {
                                    item {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                        ) {
                                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                Text("Get Started", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
                                                org.bindx.manager.ui.components.TutorialInfoButton(catalogTutorial)
                                            }
                                            BindXAppLinkButton(
                                                isBindXInstalled = BindXClient.isInstalled(context),
                                                onOpenBindX = { BindXClient.openBindX(context) },
                                            )
                                        }
                                    }
                                }

                                val curatedSets = catalogConfig?.curatedSets
                                if (catalogBrowse == CatalogBrowse.BINDX && !curatedSets.isNullOrEmpty()) {
                                    item(key = "curated_sets") {
                                        val pagerState = rememberPagerState(pageCount = { curatedSets.size })
                                        val density = LocalDensity.current
                                        var maxCardHeightPx by remember(curatedSets, sidePadding) { mutableIntStateOf(0) }
                                        HorizontalPager(
                                            state = pagerState,
                                            contentPadding = PaddingValues(horizontal = sidePadding),
                                            pageSpacing = 12.dp,
                                            beyondViewportPageCount = curatedSets.size,
                                            verticalAlignment = androidx.compose.ui.Alignment.Top,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) { page ->
                                            val curatedSet = curatedSets[page]
                                            CuratedSetCard(
                                                curatedSet = curatedSet,
                                                deviceSoc = detectedSoc,
                                                isFolderSelected = selectedTreeUri != null,
                                                installedModelIds = installedModelIds,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .onSizeChanged { size ->
                                                        if (size.height > maxCardHeightPx) maxCardHeightPx = size.height
                                                    }
                                                    .then(
                                                        if (maxCardHeightPx > 0) {
                                                            Modifier.heightIn(min = with(density) { maxCardHeightPx.toDp() })
                                                        } else {
                                                            Modifier
                                                        },
                                                    ),
                                                onClick = { openCuratedSet = curatedSet },
                                                onDownloadSet = {
                                                    val pending = curatedSet.models.filter { model ->
                                                        model.id !in installedModelIds
                                                    }
                                                    pending.forEach { queuedDownloads[it.id] = it }
                                                    requireFolderAndDownload { uri ->
                                                        pending.forEach { model -> onDownload(model, uri) }
                                                    }
                                                },
                                                onDownloadModel = { model -> enqueueIncoming(model) },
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
                                    val webApi = m.id.startsWith("webapi://") || m.downloadUrl.startsWith("webapi://")
                                    ModelListKeys(
                                        tags = ModalityTags.of(m.modalityCode, m.modalitiesCsv),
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
                                        isWebApi = webApi,
                                        canCallTools = ToolCallCapability.asNullable(
                                            ToolCallCapability.fact(fmt, m.downloadUrl, webApi, "", null),
                                        ),
                                    )
                                }
                                val eligibleCatalog = catalog.filter { it.isCompatibleWith(detectedSoc) }
                                val keyedCatalog = eligibleCatalog.map { catalogKeys(it) }
                                val catalogFilters = availableModalityFiltersOf(keyedCatalog)
                                val catalogHardwareFilters = availableHardwareBackendFilters(keyedCatalog.map { it.backendTags })
                                val filtered = filterAndSortModels(
                                    items = eligibleCatalog,
                                    state = catalogFilterState,
                                    keys = catalogKeys,
                                    availableModalities = catalogFilters,
                                )
                                if (catalogBrowse == CatalogBrowse.BINDX) {
                                    item {
                                        Box(sideGutter) {
                                            ModalityFilterBar(
                                                state = catalogFilterState,
                                                available = catalogFilters,
                                                modelCount = eligibleCatalog.size,
                                                shownCount = filtered.size,
                                                originNarrowed = catalogFilterState.isOriginNarrowed(),
                                                availableHardware = catalogHardwareFilters,
                                                keyedModels = keyedCatalog,
                                            )
                                        }
                                    }
                                }
                                if (catalogBrowse == CatalogBrowse.BINDX) {
                                    items(filtered.size) { idx ->
                                        val model = filtered[idx]
                                        val (dlProgress, dlPaused) = downloadState(model.id)

                                        Box(sideGutter) {
                                            ModelCatalogCard(
                                                model = model,
                                                isFolderSelected = selectedTreeUri != null,
                                                deviceSoc = detectedSoc,
                                                isInstalled = model.id in installedModelIds,
                                                downloadProgress = dlProgress,
                                                downloadPaused = dlPaused,
                                                onOpenDetails = { openDetailsModel = model },
                                                onDownload = { variant -> enqueueVariant(model, variant) },
                                                onStopDownload = { pause -> stopDownload(model.id, model.name, pause) },
                                            )
                                        }
                                    }
                                }

                                if (catalogBrowse != CatalogBrowse.BINDX) {
                                    item {
                                        Box(sideGutter) {
                                            MarketplaceSearchSection(
                                                query = liveQuery,
                                                draft = liveDraft,
                                                onDraftChange = { liveDraft = it },
                                                onQueryChange = { liveQuery = it },
                                            )
                                        }
                                    }
                                }
                                if (catalogBrowse != CatalogBrowse.BINDX &&
                                    liveModels.isEmpty() &&
                                    liveOmittedForRam > 0 &&
                                    !isSearchingLive
                                ) {
                                    item {
                                        Box(sideGutter) {
                                            androidx.compose.material3.Text(
                                                "Nothing on this page can run on this phone. Turn Compatible off to see those models.",
                                                color = Color(0xFFB0BEC5),
                                                fontSize = 13.sp,
                                                modifier = Modifier.padding(vertical = 8.dp),
                                            )
                                        }
                                    }
                                }
                                if (catalogBrowse != CatalogBrowse.BINDX) {
                                    items(liveModels, key = { model -> model.id }) { model ->
                                        val (dlProgress, dlPaused) = downloadState(model.id)
                                        Box(sideGutter) {
                                            ModelCatalogCard(
                                                model = model,
                                                isFolderSelected = selectedTreeUri != null,
                                                deviceSoc = detectedSoc,
                                                isInstalled = model.id in installedModelIds,
                                                downloadProgress = dlProgress,
                                                downloadPaused = dlPaused,
                                                onOpenDetails = { openDetailsModel = model },
                                                onDownload = { variant -> enqueueVariant(model, variant) },
                                                onStopDownload = { pause -> stopDownload(model.id, model.name, pause) },
                                            )
                                        }
                                    }
                                }
                                if (catalogBrowse != CatalogBrowse.BINDX &&
                                    (isSearchingLive || !liveNextUrl.isNullOrBlank())
                                ) {
                                    item {
                                        Box(sideGutter) {
                                            LiveListFooter(
                                                isSearching = isSearchingLive,
                                                hasMore = !liveNextUrl.isNullOrBlank(),
                                                onLoadMore = { liveNextUrl?.let { loadLivePage(it) } },
                                            )
                                        }
                                    }
                                }
                            }
                            CatalogBrowseBar(
                                selected = catalogBrowse,
                                onSelect = { tab ->
                                    catalogBrowse = tab
                                    val modality = tab.modality ?: return@CatalogBrowseBar
                                    liveQuery = HubSearch.withModality(liveQuery, modality).copy(search = liveDraft.trim())
                                },
                                modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter),
                            )
                        }
                    }

                    ManagerTab.API -> {
                        ApiCatalogSection(
                            app = app,
                            endpoints = webApiEndpoints,
                            registeredModels = registeredApiModels,
                            daemonModels = daemonModels,
                            onOpenDetails = { openApiModelDetails = it },
                            onTestInPlayground = { apiModel ->
                                openApiModelInPlayground(apiModel.endpointId, apiModel.modelId)
                            },
                            onTuneInHub = { apiModel ->
                                BindXClient.openModelTuning(context, apiModel.modelId)
                            },
                        )
                    }

                    ManagerTab.TEST_WORKSPACE -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
                        ) {
                            TestWorkspaceSection(
                                models = playgroundModels,
                                selectedModel = selectedPlaygroundModel,
                                onSelectModel = {
                                    pendingPlaygroundApiTarget = null
                                    selectedPlaygroundModel = it
                                },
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
                        val settingsListState = rememberLazyListState()
                        LazyColumn(
                            state = settingsListState,
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                                .lazyScrollPositionIndicator(settingsListState),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            item {
                                StorageFolderCard(
                                    selectedTreeUri = selectedTreeUri,
                                    onSelectFolder = { folderLauncher.launch(null) },
                                )
                            }
                            if (debuggable) {
                                item {
                                    AccessPreviewSetting(
                                        visible = true,
                                        enabled = showAccessPreview,
                                        onEnabledChange = { enabled ->
                                            showAccessPreview = enabled
                                            prefs.edit().putBoolean(SHOW_ACCESS_PREVIEW_PREF, enabled).apply()
                                        },
                                    )
                                }
                            }
                            item {
                                SettingsSection(
                                    app = app,
                                    expandLocalApiServerNonce = openLocalApiServerNonce,
                                    onNavigateToApiTab = { currentTab = ManagerTab.API },
                                )
                            }
                        }
                    }
                }

                val openApiDetails = openApiModelDetails
                if (currentTab == ManagerTab.API && openApiDetails != null) {
                    val endpoint = webApiEndpoints.firstOrNull { it.id == openApiDetails.endpointId }
                    ApiModelDetailsScreen(
                        model = openApiDetails,
                        endpoint = endpoint,
                        catalogModels = catalog,
                        deviceSoc = detectedSoc,
                        onBack = { openApiModelDetails = null },
                        onTestInPlayground = {
                            openApiModelDetails = null
                            openApiModelInPlayground(openApiDetails.endpointId, openApiDetails.modelId)
                        },
                        onTuneInHub = {
                            BindXClient.openModelTuning(context, openApiDetails.modelId)
                        },
                        onRemove = {
                            app.webApiRepo.removeModel(openApiDetails.endpointId, openApiDetails.modelId)
                            app.livenessChecker.notifyCloudModelsChanged()
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                val detailsModel = openDetailsModel
                if (currentTab == ManagerTab.CATALOG && detailsModel != null) {
                    val download = downloadState(detailsModel.id)

                    org.bindx.manager.ui.components.ModelDetailsScreen(
                        model = detailsModel,
                        isFolderSelected = selectedTreeUri != null,
                        deviceSoc = detectedSoc,
                        isInstalled = detailsModel.id in installedModelIds || detailsModel.id in localInstalledIds,
                        downloadProgress = download.progress,
                        downloadPaused = download.paused,
                        downloadBytes = download.downloadedBytes,
                        downloadTotalBytes = download.totalBytes,
                        downloadBytesPerSecond = download.bytesPerSecond,
                        showAccessPreview = showAccessPreview,
                        modelsTreeUri = selectedTreeUri,
                        modifier = Modifier.fillMaxSize(),
                        onBack = { openDetailsModel = null },
                        onDownload = { variant -> enqueueVariant(detailsModel, variant) },
                        onAddOptional = { selected -> enqueueOptional(detailsModel, selected) },
                        onStopDownload = { pause -> stopDownload(detailsModel.id, detailsModel.name, pause) },
                        onTestInPlayground = {
                            openDetailsModel = null
                            val match = playgroundModels.firstOrNull {
                                it.id.equals(detailsModel.id, ignoreCase = true)
                            }
                            if (match != null) {
                                selectedPlaygroundModel = match
                            }
                            currentTab = ManagerTab.TEST_WORKSPACE
                        },
                        onTuneInHub = {
                            BindXClient.openModelTuning(context, detailsModel.id)
                        },
                    )
                }

                val openSet = openCuratedSet
                if (currentTab == ManagerTab.CATALOG && openSet != null && openDetailsModel == null) {
                    CuratedSetDetailPanel(
                        curatedSet = openSet,
                        deviceSoc = detectedSoc,
                        isFolderSelected = selectedTreeUri != null,
                        installedModelIds = installedModelIds,
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                        onBack = { openCuratedSet = null },
                        onOpenModelDetails = { model -> openDetailsModel = model },
                        onDownloadSet = {
                            val pending = openSet.models.filter { model -> model.id !in installedModelIds }
                            pending.forEach { queuedDownloads[it.id] = it }
                            requireFolderAndDownload { uri ->
                                pending.forEach { model -> onDownload(model, uri) }
                            }
                        },
                        onDownloadModel = { model -> enqueueIncoming(model) },
                    )
                }
            }
        }
    }
    }

    val offer = folderOffer
    if (offer != null && !hasActiveRequirements) {
        SharedFolderDialog(
            otherApp = ModelFolderShare.siblingName(context.packageName),
            label = offer.label,
            adding = offer.adding,
            onUse = { useSharedFolder(offer) },
            onDismiss = { dismissSharedFolder(offer) },
        )
    }
}

private fun resolveHfSearchQuery(
    modelId: String,
    catalog: List<CatalogModel>,
): String {
    val trimmed = modelId.trim()
    if (trimmed.isEmpty() || trimmed.contains('/')) return trimmed
    val match = org.bindx.manager.ui.components.RecipeSetup.match(catalog, trimmed)
    return match?.hfRepo?.takeIf { it.isNotBlank() } ?: trimmed
}
