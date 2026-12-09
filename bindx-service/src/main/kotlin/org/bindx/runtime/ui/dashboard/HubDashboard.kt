package org.bindx.runtime.ui.dashboard

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.common.R as CommonR
import org.bindx.runtime.common.folder.FolderOffer
import org.bindx.runtime.common.folder.ModelFolderShare
import org.bindx.runtime.common.folder.SharedFolderDialog
import org.bindx.runtime.common.ui.ChromeTab
import org.bindx.runtime.common.ui.DashboardBrandHeader
import org.bindx.runtime.common.ui.DismissKeyboardOnChange
import org.bindx.runtime.common.ui.ScrollAwareTopBar
import org.bindx.runtime.common.ui.rememberScrollCollapseState
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.LiteRtAccelAffordance
import org.bindx.runtime.privacy.AuditCapture
import org.bindx.runtime.privacy.AuditRetention
import org.bindx.runtime.privacy.ConsentPrefs
import org.bindx.runtime.storage.ModelStorageDeleter
import org.bindx.runtime.storage.SafModelLoader
import org.bindx.runtime.ui.apps.AppPermissionsDialog
import org.bindx.runtime.ui.dashboard.tabs.AppsTabContent
import org.bindx.runtime.ui.dashboard.tabs.HubTab
import org.bindx.runtime.ui.dashboard.tabs.InspectorTabContent
import org.bindx.runtime.ui.dashboard.tabs.ModelsTabContent
import org.bindx.runtime.ui.dashboard.tabs.SettingsTabContent
import org.bindx.runtime.ui.inspector.InspectorFullscreenImageHostState
import org.bindx.runtime.ui.inspector.InspectorFullscreenImageViewer
import org.bindx.runtime.ui.inspector.LocalInspectorFullscreenImageHost
import org.bindx.runtime.ui.inspector.copyInspectorBitmapToClipboard
import org.bindx.runtime.ui.inspector.saveInspectorBitmapToGallery
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.bindx.runtime.ui.models.ModelTuningSheet
import org.bindx.runtime.ui.models.RenameModelDialog
import org.bindx.runtime.ui.models.StarterModelsDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HubDashboard(
    app: BindXApplication,
    isManagerInstalled: Boolean,
    requestedModality: String? = null,
    onClearRequestedModality: () -> Unit = {},
    requestedTuneModelId: String? = null,
    requestedTuneFocus: String? = null,
    onClearRequestedTune: () -> Unit = {},
    onDownloadModel: (modelId: String?, modality: String?) -> Unit,
    onInstallManager: () -> Unit,
    onOpenManager: () -> Unit = { onDownloadModel(null, null) },
    notificationsEnabled: Boolean = true,
    onEnableNotifications: () -> Unit = {},
) {
    val coroutineScope = rememberCoroutineScope()
    val apps by app.database.authorizedAppDao().getAllAppsFlow().collectAsState(initial = emptyList())
    val models by app.database.localModelDao().getAllModelsFlow().collectAsState(initial = emptyList())
    val wishlistItems by app.database.recipeWishlistDao().getActiveFlow().collectAsState(initial = emptyList())
    var showWishlistDialog by remember { mutableStateOf(false) }
    var wishlistFilterPackage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(models) {
        if (models.isNotEmpty()) org.bindx.runtime.storage.ModelFileDigest.schedule(app, models)
    }
    val auditLogs by app.database.inferenceAuditDao().getRecentLogsFlow().collectAsState(initial = emptyList())
    var auditControlsReady by remember { mutableStateOf(AuditCapture.isSeeded(app)) }
    var auditEnabledPackages by remember {
        mutableStateOf(if (auditControlsReady) AuditCapture.enabledPackages(app) else emptySet())
    }
    LaunchedEffect(Unit) {
        if (!auditControlsReady) {
            withContext(Dispatchers.IO) { AuditCapture.awaitReady() }
            auditEnabledPackages = AuditCapture.enabledPackages(app)
            auditControlsReady = true
        }
    }

    val prefs = remember { app.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE) }
    var auditRetentionDays by remember {
        mutableIntStateOf(AuditRetention.retentionDays(app))
    }
    var toolRetentionDays by remember {
        mutableIntStateOf(AuditRetention.toolRetentionDays(app))
    }
    var keepUserVoice by remember {
        mutableStateOf(AuditRetention.keepUserVoice(app))
    }
    var defaultConsentDurationHours by remember {
        mutableIntStateOf(ConsentPrefs.defaultDurationHours(app))
    }
    var gpuMarginMb by remember {
        mutableIntStateOf(LiteRtAccelAffordance.getMarginMb(app))
    }
    var keepWarm by remember {
        mutableStateOf(org.bindx.runtime.engine.KeepWarm.read(app))
    }
    val tuningPrefs = remember { ModelTuningPrefs.prefs(app) }
    var globalSystemPromptPolicy by remember {
        mutableStateOf(ModelTuningPrefs.loadGlobalSystemPromptPolicy(tuningPrefs))
    }
    var globalVisionTokenBudget by remember {
        mutableIntStateOf(ModelTuningPrefs.resolveGlobalVisionTokenBudget(tuningPrefs))
    }
    var globalVisionMaxEdge by remember {
        mutableIntStateOf(ModelTuningPrefs.resolveGlobalVisionMaxEdge(tuningPrefs))
    }
    var configuredFolderUris by remember {
        mutableStateOf(app.safModelLoader.getConfiguredFolderUris())
    }

    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "configured_folder_uris" || key == "selected_folder_uri") {
                configuredFolderUris = app.safModelLoader.getConfiguredFolderUris()
            } else if (key == LiteRtAccelAffordance.PREF_GPU_MARGIN_MB) {
                gpuMarginMb = LiteRtAccelAffordance.getMarginMb(app)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    fun rescanModels(uris: Set<String>? = null) {
        coroutineScope.launch(Dispatchers.IO) {
            val targetUris = uris ?: app.safModelLoader.getConfiguredFolderUris()
            Log.i("HubDashboard", "rescanModels invoked. targetUris: $targetUris")
            withContext(Dispatchers.Main) {
                configuredFolderUris = targetUris
            }
            val detected = app.safModelLoader.scanAllAvailableModels(targetUris.map { Uri.parse(it) })
            Log.i("HubDashboard", "scanAllAvailableModels returned ${detected.size} models: ${detected.map { it.displayName }}")
            val updated = app.commitIndexedModels(detected)
            Log.i("HubDashboard", "RESCAN_COMPLETE: ${updated.size} models indexed across ${targetUris.size} folders: ${updated.map { it.displayName }}")
        }
    }

    var textEnabled by remember { mutableStateOf(app.lifecycleManager.isTextEnabled) }
    var audioEnabled by remember { mutableStateOf(app.lifecycleManager.isAudioEnabled) }
    var visionEnabled by remember { mutableStateOf(app.lifecycleManager.isVisionEnabled) }
    var showSettings by remember { mutableStateOf(false) }
    var modelToDelete by remember { mutableStateOf<LocalModelEntity?>(null) }
    var modelToTune by remember { mutableStateOf<LocalModelEntity?>(null) }
    var tuneFocus by remember { mutableStateOf<String?>(null) }
    var modelToRename by remember { mutableStateOf<LocalModelEntity?>(null) }
    var selectedAppForPermissions by remember { mutableStateOf<AuthorizedApp?>(null) }
    var highlightedAppPackage by remember { mutableStateOf<String?>(null) }
    var dismissedFirstRunGuide by remember { mutableStateOf(false) }
    var showStarterGuideDialog by remember { mutableStateOf(false) }
    var showMissingManagerDialog by remember { mutableStateOf(false) }

    val handleDownloadModel: (String?, String?) -> Unit = { modelId, modality ->
        if (isManagerInstalled) {
            onDownloadModel(modelId, modality)
        } else {
            showMissingManagerDialog = true
        }
    }

    val allDisplayApps = apps
    val approvedPackageSet = remember(apps) {
        apps.filter { !it.isPendingApproval() && !it.isBlocked }.map { it.packageName }.toSet()
    }
    val gatedWishlistItems = remember(wishlistItems, approvedPackageSet, configuredFolderUris) {
        if (configuredFolderUris.isEmpty()) {
            emptyList()
        } else {
            wishlistItems.filter {
                it.packageName in approvedPackageSet ||
                    it.packageName == org.bindx.runtime.service.RecipeWishlistManager.USER_WISHLIST_PACKAGE
            }
        }
    }

    val tabs = remember { HubTab.entries.toTypedArray() }
    val pagerState = rememberPagerState(pageCount = { tabs.size })
    val chrome = rememberScrollCollapseState()

    DismissKeyboardOnChange(
        pagerState.currentPage,
        showSettings,
        modelToTune?.modelId,
        modelToRename?.modelId,
        modelToDelete?.modelId,
        selectedAppForPermissions?.packageName,
        showWishlistDialog,
        showStarterGuideDialog,
        showMissingManagerDialog,
    )

    // One-shot: collapse file:// + content:// aliases in prefs on Hub start.
    LaunchedEffect(Unit) {
        val migrated = app.safModelLoader.getConfiguredFolderUris()
        configuredFolderUris = migrated
        rescanModels(migrated)
    }

    // Re-migrate when Models tab appears so UI never stays on stale twins.
    LaunchedEffect(pagerState.currentPage) {
        if (tabs[pagerState.currentPage] == HubTab.MODELS) {
            val migrated = app.safModelLoader.getConfiguredFolderUris()
            if (migrated != configuredFolderUris) {
                configuredFolderUris = migrated
            }
        }
    }

    LaunchedEffect(requestedModality) {
        if (requestedModality != null) {
            pagerState.animateScrollToPage(HubTab.MODELS.ordinal)
        }
    }

    // Deep link from a spoke app or Model Manager (e.g. the max-token truncation notice or Tune in Hub): open this model's tuning sheet.
    LaunchedEffect(requestedTuneModelId, models) {
        val id = requestedTuneModelId ?: return@LaunchedEffect
        val target = models.firstOrNull {
            it.modelId.equals(id, ignoreCase = true) ||
                it.displayName.equals(id, ignoreCase = true) ||
                it.fileUriString.endsWith("/$id", ignoreCase = true) ||
                (it.isCloud && it.fileUriString.contains(id, ignoreCase = true))
        }
        if (target != null) {
            pagerState.scrollToPage(HubTab.MODELS.ordinal)
            tuneFocus = requestedTuneFocus
            modelToTune = target
            onClearRequestedTune()
        } else {
            // If model is not yet in Room DB, trigger a sync to pull external cloud models
            withContext(Dispatchers.IO) {
                app.syncCloudModels()
            }
        }
    }

    if (selectedAppForPermissions != null) {
        AppPermissionsDialog(
            app = selectedAppForPermissions!!,
            onDismiss = { selectedAppForPermissions = null },
            onSave = { updated ->
                coroutineScope.launch(Dispatchers.IO) {
                    app.database.authorizedAppDao().insertOrUpdate(updated)
                }
            },
            onRevoke = { revoked ->
                coroutineScope.launch(Dispatchers.IO) {
                    app.database.authorizedAppDao().revokeApp(revoked.packageName)
                }
                selectedAppForPermissions = null
            },
        )
    }

    if (modelToDelete != null) {
        val target = modelToDelete!!
        AlertDialog(
            onDismissRequest = { modelToDelete = null },
            title = {
                Text(
                    if (target.isCloud || target.fileUriString.startsWith("webapi://")) "Remove API Model?" else "Delete Model?",
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            },
            text = {
                Text(
                    if (target.isCloud || target.fileUriString.startsWith("webapi://")) {
                        "Remove Web API model '${target.displayName}'? This unregisters the model from BindX and Model Manager."
                    } else {
                        "Are you sure you want to delete '${target.displayName}' (${target.sizeBytes / (1024 * 1024)} MB)? This will permanently free up device storage."
                    },
                    color = Color(0xFFCCCCCC),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val toRemove = target
                        modelToDelete = null
                        coroutineScope.launch(Dispatchers.IO) {
                            if (toRemove.isCloud || toRemove.fileUriString.startsWith("webapi://")) {
                                val endpointId = org.bindx.runtime.common.WebApiModelIds.endpointId(toRemove.fileUriString)
                                val remoteId = org.bindx.runtime.common.WebApiModelIds.providerModelId(toRemove.modelId)
                                if (endpointId != null) {
                                    app.cloudGatewayBridge.removeCloudModel(endpointId, remoteId)
                                }
                                app.database.localModelDao().deleteModel(toRemove.modelId)
                                if (app.workerResidency.webApiModelId.get() == toRemove.modelId) {
                                    app.workerResidency.clearWebApi()
                                }
                                app.invalidateModelIndex()
                                app.notifySpokesCloudModelsChanged()
                            } else {
                                ModelStorageDeleter.deleteModel(
                                    context = app,
                                    model = toRemove,
                                    localModelDao = app.database.localModelDao(),
                                )
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252)),
                ) {
                    Text(if (target.isCloud || target.fileUriString.startsWith("webapi://")) "Remove" else "Delete", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { modelToDelete = null }) {
                    Text("Cancel", color = Color.White)
                }
            },
        )
    }

    if (modelToRename != null) {
        RenameModelDialog(
            app = app,
            model = modelToRename!!,
            coroutineScope = coroutineScope,
            onDismiss = { modelToRename = null },
        )
    }

    if (showMissingManagerDialog) {
        org.bindx.runtime.ui.models.MissingManagerDialog(
            onDismiss = { showMissingManagerDialog = false },
            onInstallManager = {
                showMissingManagerDialog = false
                onInstallManager()
            },
        )
    }

    if (showStarterGuideDialog) {
        StarterModelsDialog(
            app = app,
            models = models,
            isManagerInstalled = isManagerInstalled,
            coroutineScope = coroutineScope,
            onDismiss = { showStarterGuideDialog = false },
            onDownloadModel = handleDownloadModel,
            onShowMissingManager = {
                showStarterGuideDialog = false
                showMissingManagerDialog = true
            },
            onRescan = { rescanModels() },
        )
    }

    var folderOffer by remember { mutableStateOf<FolderOffer?>(null) }
    var handoffUri by remember { mutableStateOf<String?>(null) }

    fun saveRuntimeFolder(uri: Uri) {
        app.safModelLoader.persistUriPermission(uri)
        val current = app.safModelLoader.getConfiguredFolderUris()
        val updated = app.safModelLoader.dedupeFolderUris(current + uri.toString())
        configuredFolderUris = updated
        prefs.edit()
            .putString("selected_folder_uri", uri.toString())
            .putStringSet("configured_folder_uris", updated.toHashSet())
            .apply()
        rescanModels(updated)
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) saveRuntimeFolder(uri)
    }

    val handoffLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val granted = result.data?.data
        val wanted = handoffUri
        if (result.resultCode == Activity.RESULT_OK && granted != null &&
            ModelFolderShare.takeGrantedFolder(app, granted, needWrite = false)
        ) {
            saveRuntimeFolder(granted)
        } else if (wanted != null) {
            Toast.makeText(app, "Select that folder to allow access", Toast.LENGTH_LONG).show()
            folderPickerLauncher.launch(Uri.parse(ModelFolderShare.pickerInitialUri(wanted)))
        }
    }

    LaunchedEffect(Unit) {
        val remote = withContext(Dispatchers.IO) { ModelFolderShare.readRemoteFolder(app) }
        val persisted = buildList {
            addAll(prefs.getStringSet("configured_folder_uris", emptySet()).orEmpty())
            prefs.getString("selected_folder_uri", null)?.let { add(it) }
        }
        val dismissed = prefs.getString(ModelFolderShare.DISMISSED_REMOTE_FOLDER_KEY, null)
        folderOffer = ModelFolderShare.offer(persisted, remote, addAlongside = true, dismissedUri = dismissed)
    }

    fun useSharedFolder(offer: FolderOffer) {
        folderOffer = null
        prefs.edit().remove(ModelFolderShare.DISMISSED_REMOTE_FOLDER_KEY).apply()
        Toast.makeText(app, "Select: ${offer.label}", Toast.LENGTH_LONG).show()
        // Primary SAF folder grants must originate from the system document tree picker
        // so that the background :inference_worker process retains read access to files.
        folderPickerLauncher.launch(Uri.parse(ModelFolderShare.pickerInitialUri(offer.uri)))
    }

    fun dismissSharedFolder(offer: FolderOffer) {
        folderOffer = null
        prefs.edit().putString(ModelFolderShare.DISMISSED_REMOTE_FOLDER_KEY, offer.uri).apply()
    }

    val sharedOffer = folderOffer
    if (sharedOffer != null) {
        SharedFolderDialog(
            otherApp = ModelFolderShare.siblingName(app.packageName),
            label = sharedOffer.label,
            adding = sharedOffer.adding,
            onUse = { useSharedFolder(sharedOffer) },
            onDismiss = { dismissSharedFolder(sharedOffer) },
        )
    }

    val onRemoveFolder: (String) -> Unit = { folderUriStr ->
        val current = app.safModelLoader.getConfiguredFolderUris()
        // Drop every alias that shares the same display/canonical path.
        val updated = app.safModelLoader.removeFolderAliases(current, folderUriStr)
        configuredFolderUris = updated
        val singleFolder = prefs.getString("selected_folder_uri", null)
        val edit = prefs.edit().putStringSet("configured_folder_uris", updated.toHashSet())
        if (singleFolder != null && singleFolder !in updated) {
            edit.putString("selected_folder_uri", updated.firstOrNull())
        }
        edit.apply()
        rescanModels(updated)
    }

    val context = LocalContext.current
    val inspectorFullscreenHost = remember { InspectorFullscreenImageHostState() }

    CompositionLocalProvider(LocalInspectorFullscreenImageHost provides inspectorFullscreenHost) {
        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    ScrollAwareTopBar(
                        tabs = tabs.map { tab ->
                            ChromeTab(
                                title = tab.title,
                                icon = tab.icon,
                                badgeCount = when (tab) {
                                    HubTab.MODELS -> models.size
                                    HubTab.APPS -> allDisplayApps.size
                                    else -> null
                                },
                            )
                        },
                        selectedTabIndex = pagerState.currentPage,
                        state = chrome,
                        onTabSelected = { index ->
                            if (index == pagerState.currentPage) {
                                chrome.expand()
                            } else {
                                coroutineScope.launch { pagerState.animateScrollToPage(index) }
                            }
                        },
                        header = {
                            DashboardBrandHeader(
                                title = "BindX",
                                tagline = "On-Device Intelligence, Under Your Control",
                                iconRes = CommonR.drawable.ic_bindx_logo,
                            )
                        },
                    )
                },
            ) { innerPadding ->
                var dismissedNotificationBanner by remember { mutableStateOf(false) }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (!notificationsEnabled && !dismissedNotificationBanner) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF1F242B),
                            border = BorderStroke(1.dp, Color(0xFF3A4452)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.NotificationsOff,
                                    contentDescription = null,
                                    tint = Color(0xFFFFB74D),
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Notifications are off",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                    Text(
                                        text = "AI still works, but active-model status, Unload, and background access alerts are hidden.",
                                        fontSize = 11.sp,
                                        color = Color(0xFFB0BEC5),
                                    )
                                }
                                TextButton(onClick = onEnableNotifications) {
                                    Text(
                                        text = "Enable",
                                        color = Color(0xFF00E676),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp,
                                    )
                                }
                                IconButton(onClick = { dismissedNotificationBanner = true }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Dismiss",
                                        tint = Color(0xFF78909C),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .nestedScroll(chrome.connection),
                    ) { page ->
                    when (tabs[page]) {
                        HubTab.MODELS -> ModelsTabContent(
                            models = models,
                            isManagerInstalled = isManagerInstalled,
                            requestedModality = requestedModality,
                            onClearRequestedModality = onClearRequestedModality,
                            onDownloadModel = handleDownloadModel,
                            onOpenStarterGuide = { showStarterGuideDialog = true },
                            onRenameModel = { modelToRename = it },
                            onTuneModel = { modelToTune = it },
                            onDeleteModel = { modelToDelete = it },
                            configuredFolderUris = configuredFolderUris,
                            onAddFolder = { folderPickerLauncher.launch(null) },
                            onRescan = { rescanModels() },
                            onRemoveFolder = onRemoveFolder,
                            wishlistItems = gatedWishlistItems,
                            onOpenWishlist = {
                                wishlistFilterPackage = null
                                showWishlistDialog = true
                            },
                            onWishlistAppIconClick = { pkg ->
                                highlightedAppPackage = pkg
                                val appsIdx = tabs.indexOf(HubTab.APPS)
                                if (appsIdx >= 0) {
                                    coroutineScope.launch { pagerState.animateScrollToPage(appsIdx) }
                                }
                            },
                            onboardingHeader = if (!dismissedFirstRunGuide) {
                                {
                                    val pendingApp = apps.firstOrNull { it.isPendingApproval() }
                                    val hasUnmet = gatedWishlistItems.any {
                                        it.status != org.bindx.runtime.data.db.WishlistStatus.MET
                                    }
                                    FirstRunOnboardingBanner(
                                        hasFolder = configuredFolderUris.isNotEmpty(),
                                        pendingApp = pendingApp,
                                        pendingAppWishlist = wishlistItems.filter {
                                            it.packageName == pendingApp?.packageName
                                        },
                                        hasUnmetModels = hasUnmet,
                                        hasAnyModels = models.isNotEmpty(),
                                        isManagerInstalled = isManagerInstalled,
                                        onSelectFolder = { folderPickerLauncher.launch(null) },
                                        onApproveApp = { pending, selectedCsv, durationHours ->
                                            val expiresAt = when {
                                                durationHours == 0 -> System.currentTimeMillis() + (15 * 60 * 1000L)
                                                durationHours > 0 -> System.currentTimeMillis() + (durationHours * 60 * 60 * 1000L)
                                                else -> 0L
                                            }
                                            coroutineScope.launch(Dispatchers.IO) {
                                                val dao = app.database.authorizedAppDao()
                                                dao.deleteApp(pending.packageName, pending.certHash)
                                                dao.insertOrUpdate(
                                                    pending.copy(
                                                        certHash = org.bindx.runtime.security.AppAuthenticator.APPROVED_REFERRER_CERT_HASH,
                                                        allowedModalities = selectedCsv.ifBlank { pending.allowedModalities },
                                                        expiresAt = expiresAt,
                                                        isBlocked = false,
                                                    ),
                                                )
                                            }
                                        },
                                        onDeclineApp = { pending ->
                                            coroutineScope.launch(Dispatchers.IO) {
                                                app.database.authorizedAppDao().revokeApp(pending.packageName)
                                            }
                                        },
                                        onGetModelsInManager = {
                                            val unmet = gatedWishlistItems.filter {
                                                it.status != org.bindx.runtime.data.db.WishlistStatus.MET
                                            }
                                            if (!isManagerInstalled) {
                                                onInstallManager()
                                            } else if (unmet.isNotEmpty()) {
                                                val payload = org.bindx.runtime.service.RecipeWishlistManager.buildManagerFulfillPayload(unmet)
                                                val intent = android.content.Intent(org.bindx.client.BindXClient.ACTION_FULFILL_RECIPE).apply {
                                                    setPackage(org.bindx.client.BindXClient.BINDX_MANAGER_PACKAGE)
                                                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    putExtra(org.bindx.client.BindXClient.EXTRA_WISHLIST_PAYLOAD, payload)
                                                    putExtra(
                                                        org.bindx.client.BindXClient.EXTRA_CALLING_APP_NAME,
                                                        unmet.firstOrNull()?.callingAppName ?: "BindX",
                                                    )
                                                }
                                                runCatching { context.startActivity(intent) }
                                            } else {
                                                handleDownloadModel(null, null)
                                            }
                                        },
                                        onManualGuide = { rescanModels() },
                                        onDismiss = { dismissedFirstRunGuide = true },
                                    )
                                }
                            } else {
                                null
                            },
                        )

                        HubTab.APPS -> AppsTabContent(
                            apps = allDisplayApps,
                            onManageApp = {
                                highlightedAppPackage = null
                                selectedAppForPermissions = it
                            },
                            onRevokeApp = { target ->
                                coroutineScope.launch(Dispatchers.IO) {
                                    app.database.authorizedAppDao().revokeApp(target.packageName)
                                }
                            },
                            wishlistItemsByPackage = wishlistItems.groupBy { it.packageName },
                            onOpenAppWishlist = { target ->
                                highlightedAppPackage = null
                                wishlistFilterPackage = target.packageName
                                showWishlistDialog = true
                            },
                            highlightedPackage = highlightedAppPackage,
                            onApproveApp = { pending ->
                                coroutineScope.launch(Dispatchers.IO) {
                                    val dao = app.database.authorizedAppDao()
                                    dao.deleteApp(pending.packageName, pending.certHash)
                                    dao.insertOrUpdate(
                                        pending.copy(
                                            certHash = org.bindx.runtime.security.AppAuthenticator.APPROVED_REFERRER_CERT_HASH,
                                            isBlocked = false,
                                        ),
                                    )
                                }
                            },
                        )

                        HubTab.INSPECTOR -> InspectorTabContent(
                            auditLogs = auditLogs,
                            authorizedApps = apps,
                            auditEnabledPackages = auditEnabledPackages,
                            auditControlsReady = auditControlsReady,
                            onAuditEnabledChange = { packageName, enabled ->
                                auditEnabledPackages = if (enabled) {
                                    auditEnabledPackages + packageName
                                } else {
                                    auditEnabledPackages - packageName
                                }
                                coroutineScope.launch(Dispatchers.IO) {
                                    AuditCapture.setEnabled(app, packageName, enabled)
                                }
                            },
                            onAuditAllChange = { packageNames, enabled ->
                                auditEnabledPackages = if (enabled) {
                                    auditEnabledPackages + packageNames
                                } else {
                                    auditEnabledPackages - packageNames.toSet()
                                }
                                coroutineScope.launch(Dispatchers.IO) {
                                    AuditCapture.setAll(app, packageNames, enabled)
                                }
                            },
                        )

                        HubTab.SETTINGS -> SettingsTabContent(
                            textEnabled = textEnabled,
                            audioEnabled = audioEnabled,
                            visionEnabled = visionEnabled,
                            isSwitchesExpanded = showSettings,
                            onToggleSwitchesExpand = { showSettings = !showSettings },
                            onTextEnabledChange = {
                                textEnabled = it
                                app.lifecycleManager.isTextEnabled = it
                            },
                            onAudioEnabledChange = {
                                audioEnabled = it
                                app.lifecycleManager.isAudioEnabled = it
                            },
                            onVisionEnabledChange = {
                                visionEnabled = it
                                app.lifecycleManager.isVisionEnabled = it
                            },
                            modelCount = models.size,
                            configuredFolderCount = configuredFolderUris.size,
                            appCount = allDisplayApps.size,
                            auditRetentionDays = auditRetentionDays,
                            toolRetentionDays = toolRetentionDays,
                            keepUserVoice = keepUserVoice,
                            onAuditRetentionDaysChange = {
                                auditRetentionDays = it
                                AuditRetention.setRetentionDays(app, it)
                            },
                            onToolRetentionDaysChange = {
                                toolRetentionDays = it
                                AuditRetention.setToolRetentionDays(app, it)
                            },
                            onKeepUserVoiceChange = {
                                keepUserVoice = it
                                AuditRetention.setKeepUserVoice(app, it)
                            },
                            defaultConsentDurationHours = defaultConsentDurationHours,
                            onDefaultConsentDurationHoursChange = {
                                defaultConsentDurationHours = it
                                ConsentPrefs.setDefaultDurationHours(app, it)
                            },
                            gpuMarginMb = gpuMarginMb,
                            onGpuMarginMbChange = {
                                gpuMarginMb = it
                                LiteRtAccelAffordance.setMarginMb(app, it)
                            },
                            keepWarm = keepWarm,
                            onKeepWarmChange = {
                                keepWarm = it
                                org.bindx.runtime.engine.KeepWarm.write(app, it)
                            },
                            globalSystemPrompt = globalSystemPromptPolicy.prompt,
                            globalSystemPromptMode = globalSystemPromptPolicy.mode,
                            globalSystemPromptImportant = globalSystemPromptPolicy.important,
                            onGlobalSystemPromptChange = { nextPrompt ->
                                val next = globalSystemPromptPolicy.copy(prompt = nextPrompt)
                                globalSystemPromptPolicy = next
                                ModelTuningPrefs.saveGlobalSystemPromptPolicy(tuningPrefs, next)
                            },
                            onGlobalSystemPromptModeChange = { nextMode ->
                                val next = globalSystemPromptPolicy.copy(mode = nextMode)
                                globalSystemPromptPolicy = next
                                ModelTuningPrefs.saveGlobalSystemPromptPolicy(tuningPrefs, next)
                            },
                            onGlobalSystemPromptImportantChange = { nextImportant ->
                                val next = globalSystemPromptPolicy.copy(important = nextImportant)
                                globalSystemPromptPolicy = next
                                ModelTuningPrefs.saveGlobalSystemPromptPolicy(tuningPrefs, next)
                            },
                            globalVisionTokenBudget = globalVisionTokenBudget,
                            globalVisionMaxEdge = globalVisionMaxEdge,
                            onGlobalVisionTokenBudgetChange = { nextBudget ->
                                globalVisionTokenBudget = nextBudget
                                ModelTuningPrefs.saveGlobalVisionTokenBudget(tuningPrefs, nextBudget)
                            },
                            onGlobalVisionMaxEdgeChange = { nextEdge ->
                                globalVisionMaxEdge = nextEdge
                                ModelTuningPrefs.saveGlobalVisionMaxEdge(tuningPrefs, nextEdge)
                            },
                        )
                    }
                }
                }
            }

            if (modelToTune != null) {
                ModelTuningSheet(
                    app = app,
                    model = modelToTune!!,
                    focusControl = tuneFocus,
                    onDismiss = {
                        modelToTune = null
                        tuneFocus = null
                    },
                    onRename = { target ->
                        modelToRename = target
                    },
                    onDelete = { target ->
                        modelToDelete = target
                    },
                    onToggleEnabled = { target, isEnabled ->
                        if (modelToTune?.modelId == target.modelId) {
                            modelToTune = target.copy(isAvailable = isEnabled)
                        }
                        coroutineScope.launch(Dispatchers.IO) {
                            app.database.localModelDao().updateAvailability(target.modelId, isEnabled)
                            app.getSharedPreferences(SafModelLoader.PREFS_DISABLED_MODELS, Context.MODE_PRIVATE)
                                .edit()
                                .putBoolean(target.modelId, !isEnabled)
                                .apply()
                        }
                    },
                )
            }

            if (showWishlistDialog) {
                val scopedItems = if (wishlistFilterPackage == null) {
                    wishlistItems
                } else {
                    wishlistItems.filter { it.packageName == wishlistFilterPackage }
                }
                val title = if (wishlistFilterPackage == null) {
                    "Model Requirements"
                } else {
                    val appTitle = scopedItems.firstOrNull()?.callingAppName ?: wishlistFilterPackage.orEmpty()
                    "$appTitle - Model Requirements"
                }
                org.bindx.runtime.ui.models.RecipeWishlistDialog(
                    title = title,
                    items = scopedItems,
                    isManagerInstalled = isManagerInstalled,
                    onSaveToWishlist = { item, modelLabel ->
                        coroutineScope.launch(Dispatchers.IO) {
                            val dao = app.database.recipeWishlistDao()
                            if (item.packageName == org.bindx.runtime.service.RecipeWishlistManager.USER_WISHLIST_PACKAGE) {
                                dao.delete(item.packageName, item.groupId)
                            } else {
                                val userEntry = org.bindx.runtime.service.RecipeWishlistManager.buildUserWishlistEntity(
                                    source = item,
                                    modelLabel = modelLabel,
                                )
                                val existingUser = dao.getAll().any {
                                    it.packageName == userEntry.packageName && it.groupId == userEntry.groupId
                                }
                                if (existingUser) {
                                    dao.delete(userEntry.packageName, userEntry.groupId)
                                } else {
                                    dao.upsertAll(listOf(userEntry))
                                }
                            }
                        }
                    },
                    onDismissItem = { item, modelLabel ->
                        coroutineScope.launch(Dispatchers.IO) {
                            val dao = app.database.recipeWishlistDao()
                            if (item.packageName == org.bindx.runtime.service.RecipeWishlistManager.USER_WISHLIST_PACKAGE) {
                                dao.delete(item.packageName, item.groupId)
                            } else {
                                val remaining = org.bindx.runtime.service.RecipeWishlistManager.testedModelIdsOf(item)
                                    .filterNot { it.equals(modelLabel, ignoreCase = true) }
                                if (remaining.isNotEmpty() && modelLabel != "Any matching model") {
                                    dao.upsertAll(
                                        listOf(
                                            item.copy(
                                                testedModelIdsCsv = remaining.joinToString(","),
                                                updatedAtMs = System.currentTimeMillis(),
                                            ),
                                        ),
                                    )
                                } else {
                                    dao.updateStatus(
                                        item.packageName,
                                        item.groupId,
                                        org.bindx.runtime.data.db.WishlistStatus.DISMISSED,
                                    )
                                }
                            }
                        }
                    },
                    onSearchModelInManager = { item, modelLabel ->
                        showWishlistDialog = false
                        if (!isManagerInstalled) {
                            onInstallManager()
                        } else {
                            val cleanModel = if (modelLabel == "Any matching model") "" else modelLabel
                            val singleItem = item.copy(testedModelIdsCsv = cleanModel)
                            val payload = org.bindx.runtime.service.RecipeWishlistManager.buildManagerFulfillPayload(listOf(singleItem))
                            val intent = android.content.Intent(org.bindx.client.BindXClient.ACTION_FULFILL_RECIPE).apply {
                                setPackage(org.bindx.client.BindXClient.BINDX_MANAGER_PACKAGE)
                                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                putExtra(org.bindx.client.BindXClient.EXTRA_WISHLIST_PAYLOAD, payload)
                                putExtra("EXTRA_MODALITY", item.requiredModality)
                                if (cleanModel.isNotBlank()) {
                                    putExtra("EXTRA_SUGGESTED_MODEL", cleanModel)
                                }
                                putExtra(
                                    org.bindx.client.BindXClient.EXTRA_CALLING_APP_NAME,
                                    item.callingAppName,
                                )
                            }
                            runCatching { context.startActivity(intent) }
                        }
                    },
                    onOpenInManager = { selected ->
                        showWishlistDialog = false
                        if (!isManagerInstalled) {
                            onInstallManager()
                        } else {
                            val payload = org.bindx.runtime.service.RecipeWishlistManager.buildManagerFulfillPayload(selected)
                            val intent = android.content.Intent(org.bindx.client.BindXClient.ACTION_FULFILL_RECIPE).apply {
                                setPackage(org.bindx.client.BindXClient.BINDX_MANAGER_PACKAGE)
                                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                putExtra(org.bindx.client.BindXClient.EXTRA_WISHLIST_PAYLOAD, payload)
                                putExtra(
                                    org.bindx.client.BindXClient.EXTRA_CALLING_APP_NAME,
                                    selected.firstOrNull()?.callingAppName ?: "BindX",
                                )
                            }
                            runCatching { context.startActivity(intent) }
                        }
                    },
                    onDismissAll = { toDismiss ->
                        if (toDismiss.size >= scopedItems.size) {
                            showWishlistDialog = false
                        }
                        coroutineScope.launch(Dispatchers.IO) {
                            org.bindx.runtime.service.RecipeWishlistManager.dismissAll(
                                dao = app.database.recipeWishlistDao(),
                                items = toDismiss,
                            )
                        }
                    },
                    onClose = { showWishlistDialog = false },
                )
            }

            val inspectorFullscreenRequest = inspectorFullscreenHost.request
            if (inspectorFullscreenRequest != null) {
                InspectorFullscreenImageViewer(
                    bitmap = inspectorFullscreenRequest.bitmap,
                    alt = inspectorFullscreenRequest.alt,
                    specs = inspectorFullscreenRequest.specs,
                    onDismiss = { inspectorFullscreenHost.dismiss() },
                    onSave = {
                        saveInspectorBitmapToGallery(
                            context,
                            inspectorFullscreenRequest.bitmap,
                            inspectorFullscreenRequest.alt,
                        )
                    },
                    onCopy = {
                        copyInspectorBitmapToClipboard(context, inspectorFullscreenRequest.bitmap)
                    },
                )
            }
        } // Box
    } // CompositionLocalProvider
}
